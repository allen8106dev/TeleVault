package com.allen.televault.telegram.storage

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import com.allen.televault.domain.model.*
import com.allen.televault.domain.repository.CloudStorageProvider
import com.allen.televault.telegram.client.TdJsonClient
import com.allen.televault.telegram.client.TelegramException
import com.allen.televault.telegram.client.td
import com.allen.televault.telegram.mapping.TelegramMessageMapper
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TelegramStorageProvider @Inject constructor(private val client: TdJsonClient) : CloudStorageProvider {
    override val auth = client.auth
    override val accountInfo = client.accountInfo
    override fun start() = client.start()
    override suspend fun submit(value: String) = client.submit(value)
    override suspend fun logout() { client.request(td("logOut")) }
    override suspend fun cancelLogin() { client.request(td("close")) }
    override suspend fun currentAccountId(): Long {
        check(auth.value.step == AuthStep.READY && auth.value.accountId != 0L) { "Connect your Telegram account first." }
        return auth.value.accountId
    }

    override suspend fun optimizeLocalFileCache(chatId: Long, maxBytes: Long, ttlSeconds: Int, immunityDelaySeconds: Int): Long {
        currentAccountId()
        require(maxBytes >= 0L && ttlSeconds >= 0 && immunityDelaySeconds >= 0)
        verifyDestination(chatId)
        val response = client.request(td(
            "optimizeStorage",
            "size" to maxBytes,
            "ttl" to ttlSeconds,
            "count" to -1,
            "immunity_delay" to immunityDelaySeconds,
            // TeleVault sends every selected file as a Telegram document. Restrict cleanup to
            // that one channel; TDLib's database, session, and all other chats remain untouched.
            "file_types" to JSONArray().put(td("fileTypeDocument")),
            "chat_ids" to JSONArray().put(chatId),
            "exclude_chat_ids" to JSONArray(),
            "return_deleted_file_statistics" to true,
            "chat_limit" to 0,
        ))
        return response.optLong("size", 0L).coerceAtLeast(0L)
    }

    override suspend fun discoverDestinations(): List<Destination> = searchDestinations("TeleVault")

    override suspend fun searchDestinations(name: String): List<Destination> {
        require(name.isNotBlank() && name.length <= 100)
        currentAccountId()
        val ids = LoadedChatDiscovery.find(
            loadPage = { list ->
                try {
                    val chatList = when (list) {
                        "chatListMain" -> td("chatListMain")
                        "chatListArchive" -> td("chatListArchive")
                        else -> error("Unsupported Telegram chat list")
                    }
                    client.request(td("loadChats", "chat_list" to chatList, "limit" to 100))
                    true
                } catch (error: TelegramException) {
                    if (error.code == 404) false else throw error
                }
            },
            searchLoadedChats = {
                // Unlike searchChatsOnServer, this only searches chats now known after the
                // main/archive lists have been loaded. TDLib returns matching chat IDs,
                // avoiding assumptions about update ordering or list membership.
                val chats = client.request(td("searchChats", "query" to name, "type_filter" to null, "limit" to 100))
                    .getJSONArray("chat_ids")
                buildList { for (index in 0 until chats.length()) add(chats.getLong(index)) }
            },
        )
        return buildList {
            for (id in ids) {
                try { add(verifyDestination(id)) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: IllegalArgumentException) { /* Similar names are not sufficient to select a destination. */ }
            }
        }
    }

    override suspend fun verifyDestination(chatId: Long): Destination {
        currentAccountId()
        val chat = client.request(td("getChat", "chat_id" to chatId))
        val type = chat.getJSONObject("type")
        require(type.optString("@type") == "chatTypeSupergroup" && type.optBoolean("is_channel")) { "Choose a private channel owned only by you." }
        val groupId = type.getLong("supergroup_id")
        val group = client.request(td("getSupergroup", "supergroup_id" to groupId))
        val full = client.request(td("getSupergroupFullInfo", "supergroup_id" to groupId))
        require(group.getJSONObject("status").getString("@type") == "chatMemberStatusCreator") { "You must own this channel." }
        require((group.optJSONObject("usernames")?.optJSONArray("active_usernames")?.length() ?: 0) == 0) { "Public channels cannot be used for personal files." }
        require(full.optInt("member_count") == 1 && full.optLong("linked_chat_id") == 0L && full.optLong("direct_messages_chat_id") == 0L) { "Storage must have only you as a member and no linked discussions." }
        require(chat.optInt("message_auto_delete_time") == 0) { "Turn off auto-delete in this channel before using it for storage." }
        return Destination(chatId, chat.getString("title"))
    }

    override suspend fun createDestination(): Destination = createNamedDestination("TeleVault")

    override suspend fun createNamedDestination(title: String): Destination {
        require(title.length in 1..100 && title.none(Char::isISOControl))
        currentAccountId()
        val chat = client.request(td("createNewSupergroupChat", "title" to title, "is_forum" to false,
            "is_channel" to true, "description" to "Personal TeleVault storage. Keep this channel private and do not add members. Files use versioned TeleVault metadata captions.",
            "message_auto_delete_time" to 0, "for_import" to false))
        return verifyDestination(chat.getLong("id"))
    }

    private fun document(message: JSONObject): JSONObject? = message.optJSONObject("content")
        ?.takeIf { it.optString("@type") == "messageDocument" }

    private suspend fun map(message: JSONObject): CloudFile? {
        return TelegramMessageMapper.decode(message, currentAccountId())
    }

    override suspend fun resolvePendingUpload(chatId: Long, messageId: Long): CloudFile? {
        verifyDestination(chatId)
        val message = try {
            client.request(td("getMessage", "chat_id" to chatId, "message_id" to messageId))
        } catch (error: TelegramException) {
            if (error.code == 404) return null
            throw error
        }
        map(message)?.let { return it }
        if (message.optJSONObject("sending_state") != null) return null
        error("Telegram has a message at the interrupted upload reference, but its TeleVault metadata cannot be verified. Review it in Telegram before retrying.")
    }

    override suspend fun upload(chatId: Long, file: File, metadata: FileMetadata, onProgress: suspend (Long) -> Unit, onPending: suspend (Long) -> Unit): CloudFile {
        verifyDestination(chatId)
        metadata.validate()
        require(file.isFile && file.length() == metadata.size) { "The selected file changed before upload. Select it again." }
        val thumbnail = createUploadThumbnail(file, metadata.mime)
        val thumbInput = thumbnail?.let { (preview, width, height) ->
            td("inputThumbnail", "thumbnail" to td("inputFileLocal", "path" to preview.path), "width" to width, "height" to height)
        }
        val input = td("inputMessageDocument", "document" to td("inputDocument", "document" to td("inputFileLocal", "path" to file.path),
            "thumbnail" to thumbInput, "disable_content_type_detection" to true),
            "caption" to td("formattedText", "text" to metadata.encode(), "entities" to JSONArray()))
        client.outgoingStorageChats.add(chatId)
        val pending = try { client.request(td("sendMessage", "chat_id" to chatId, "input_message_content" to input)) }
        catch (error: Exception) { client.outgoingStorageChats.remove(chatId); thumbnail?.first?.delete(); throw error }
        val pendingId = pending.getLong("id")
        val key = "$chatId:$pendingId"
        val documentFile = document(pending)?.getJSONObject("document")?.getJSONObject("document")
        val fileId = documentFile?.getInt("id")
        fileId?.let { client.trackedFiles.add(it) }
        try {
            onPending(pendingId)
            val confirmed = withTimeout(8 * 60_000L) {
                if (pending.optJSONObject("sending_state") == null) return@withTimeout pending
                while (true) {
                    client.sendErrors.remove(key)?.let { throw it }
                    client.sentMessages.remove(key)?.let { return@withTimeout it }
                    if (fileId != null) {
                        val update = client.files[fileId] ?: documentFile
                        onProgress(update?.optJSONObject("remote")?.optLong("uploaded_size") ?: 0L)
                    }
                    delay(350)
                }
                @Suppress("UNREACHABLE_CODE") pending
            }
            // Durable chat/message reference is checked after TDLib acknowledges server acceptance.
            val remote = client.request(td("getMessage", "chat_id" to chatId, "message_id" to confirmed.getLong("id")))
            return requireNotNull(map(remote)) { "Telegram accepted the message but file metadata could not be verified. Sync your library before retrying." }
                .also { require(it.id == metadata.id && it.sha256 == metadata.sha256) { "Cloud metadata verification failed." } }
        } catch (cancelled: CancellationException) {
            // Android can cancel a worker without user intent. Never delete a cloud message
            // in response; the durable transfer intent is reconciled before any resend.
            throw cancelled
        } finally {
            client.outgoingStorageChats.remove(chatId)
            client.sentMessages.remove(key)
            client.sendErrors.remove(key)
            fileId?.let { client.files.remove(it); client.trackedFiles.remove(it) }
            thumbnail?.first?.delete()
        }
    }

    private fun createUploadThumbnail(file: File, mimeType: String): Triple<File, Int, Int>? = runCatching {
        if (!mimeType.startsWith("image/") && !mimeType.startsWith("video/")) return null
        val source = if (mimeType.startsWith("image/")) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 640) sample *= 2
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        } else {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.path)
                if (android.os.Build.VERSION.SDK_INT >= 27) retriever.getScaledFrameAtTime(0,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 640)
                else retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
            finally { retriever.release() }
        } ?: return null
        val factor = (maxOf(source.width, source.height) / 320f).coerceAtLeast(1f)
        val preview = if (factor > 1f) Bitmap.createScaledBitmap(source,
            (source.width / factor).toInt().coerceAtLeast(1), (source.height / factor).toInt().coerceAtLeast(1), true) else source
        val width = preview.width
        val height = preview.height
        val output = File(file.parentFile, ".${UUID.randomUUID()}.thumb.jpg")
        val written = output.outputStream().use { preview.compress(Bitmap.CompressFormat.JPEG, 78, it) }
        if (preview !== source) preview.recycle()
        source.recycle()
        if (!written || !output.isFile || output.length() !in 1..CLOUD_THUMBNAIL_LIMIT.toLong()) {
            output.delete()
            return null
        }
        Triple(output, width, height)
    }.getOrNull()

    override suspend fun download(file: CloudFile, onProgress: suspend (Long) -> Unit): File {
        require(currentAccountId() == file.accountId) { "Reconnect the account that owns this media." }
        verifyDestination(file.chatId)
        val message = client.request(td("getMessage", "chat_id" to file.chatId, "message_id" to file.messageId))
        val current = requireNotNull(map(message)) { "The stored document no longer has valid TeleVault metadata." }
        require(current.id == file.id && current.sha256 == file.sha256) { "Cloud document metadata changed. Sync your library." }
        val fileId = current.telegramFileId
        client.trackedFiles.add(fileId)
        var complete = false
        try {
            var result = client.request(td("downloadFile", "file_id" to fileId, "priority" to 16, "offset" to 0, "limit" to 0, "synchronous" to false))
            return withTimeout(8 * 60_000L) {
                var ticks = 0
                while (true) {
                    val local = result.getJSONObject("local")
                    onProgress(local.optLong("downloaded_size"))
                    if (local.optBoolean("is_downloading_completed")) {
                        val downloaded = File(local.getString("path"))
                        require(downloaded.isFile && downloaded.length() == file.size) { "Downloaded file size does not match the cloud record." }
                        complete = true
                        return@withTimeout downloaded
                    }
                    if (!local.optBoolean("is_downloading_active") && ticks > 8) error("Download stopped. Check your connection and retry.")
                    delay(350)
                    result = if (++ticks % 8 == 0) client.request(td("getFile", "file_id" to fileId)) else client.files[fileId] ?: result
                }
                @Suppress("UNREACHABLE_CODE") File("")
            }
        } finally {
            client.files.remove(fileId)
            client.trackedFiles.remove(fileId)
            if (!complete) withContext(NonCancellable) { runCatching { client.request(td("cancelDownloadFile", "file_id" to fileId, "only_if_pending" to false)) } }
        }
    }

    override suspend fun updateFolder(file: CloudFile, folder: String): CloudFile = editMetadata(file, folder = folder)
    override suspend fun rename(file: CloudFile, name: String): CloudFile = editMetadata(file, name = name.trim())

    private suspend fun editMetadata(file: CloudFile, folder: String? = null, name: String? = null): CloudFile {
        require(currentAccountId() == file.accountId) { "Reconnect the account that owns this file." }
        verifyDestination(file.chatId)
        val current = client.request(td("getMessage", "chat_id" to file.chatId, "message_id" to file.messageId))
        val metadata = TelegramMessageMapper.decode(current, file.accountId)?.also {
            CloudMetadataEdits.requireSameContent(file, it)
        } ?: error("This file no longer has valid TeleVault metadata.")
        val targetName = name ?: metadata.name
        val targetFolder = folder ?: metadata.folder
        val replacement = CloudMetadataEdits.caption(metadata, targetName, targetFolder)
        val result = client.request(td("editMessageCaption", "chat_id" to file.chatId, "message_id" to file.messageId,
            "reply_markup" to null, "caption" to td("formattedText", "text" to replacement, "entities" to org.json.JSONArray()),
            "show_caption_above_media" to false))
        val updated = TelegramMessageMapper.decode(result, file.accountId)
            ?: error("Telegram changed the caption, but the updated metadata could not be verified. Sync your library.")
        CloudMetadataEdits.requireSameContent(metadata, updated)
        require(updated.name == targetName && updated.folder == targetFolder) {
            "Telegram returned different file metadata. Sync your library before organizing this file."
        }
        return updated.copy(localPath = file.localPath, folderId = file.folderId)
    }

    override suspend fun downloadThumbnail(file: CloudFile): ByteArray? {
        require(currentAccountId() == file.accountId) { "Reconnect the account that owns this media." }
        verifyDestination(file.chatId)
        val message = client.request(td("getMessage", "chat_id" to file.chatId, "message_id" to file.messageId))
        val current = requireNotNull(map(message)) { "The stored document no longer has valid TeleVault metadata." }
        require(current.id == file.id && current.sha256 == file.sha256) { "Cloud document metadata changed. Sync your library." }
        val doc = document(message)?.optJSONObject("document") ?: return null
        val tiny = doc.optJSONObject("thumbnail")?.optJSONObject("file")
        val thumbId = tiny?.optInt("id", 0) ?: 0
        val thumbSize = tiny?.optLong("size", 0) ?: 0
        if (thumbId <= 0 || thumbSize !in 1..MAX_THUMBNAIL_BYTES.toLong()) {
            val encoded = doc.optJSONObject("minithumbnail")?.optString("data").orEmpty()
            return runCatching { Base64.getDecoder().decode(encoded).takeIf { it.isNotEmpty() && it.size <= MAX_THUMBNAIL_BYTES } }.getOrNull()
        }
        client.trackedFiles.add(thumbId)
        var complete = false
        try {
            var result = client.request(td("downloadFile", "file_id" to thumbId, "priority" to 8, "offset" to 0, "limit" to MAX_THUMBNAIL_BYTES, "synchronous" to false))
            return withTimeout(15_000L) {
                while (true) {
                    val local = result.optJSONObject("local") ?: JSONObject()
                    if (local.optBoolean("is_downloading_completed")) {
                        val path = local.optString("path")
                        val downloaded = File(path)
                        if (!downloaded.isFile || downloaded.length() !in 1..MAX_THUMBNAIL_BYTES.toLong()) return@withTimeout null
                        complete = true
                        return@withTimeout withContext(Dispatchers.IO) { downloaded.readBytes() }
                    }
                    if (!local.optBoolean("is_downloading_active") && local.optLong("downloaded_size") == 0L) return@withTimeout null
                    delay(250)
                    result = client.files[thumbId] ?: client.request(td("getFile", "file_id" to thumbId))
                }
                @Suppress("UNREACHABLE_CODE") null
            }
        } finally {
            client.files.remove(thumbId)
            client.trackedFiles.remove(thumbId)
            if (!complete) withContext(NonCancellable) { runCatching { client.request(td("cancelDownloadFile", "file_id" to thumbId, "only_if_pending" to false)) } }
        }
    }

    override suspend fun scan(chatId: Long, onPage: suspend (List<CloudFile>) -> Unit) {
        verifyDestination(chatId)
        var cursor = 0L
        val visited = mutableSetOf<Long>()
        while (true) {
            currentCoroutineContext().ensureActive()
            val response = client.request(td("getChatHistory", "chat_id" to chatId, "from_message_id" to cursor, "offset" to 0, "limit" to 100, "only_local" to false))
            val messages = response.getJSONArray("messages")
            if (messages.length() == 0) break
            // History is inclusive of from_message_id. A final page may contain only that cursor.
            if (cursor != 0L && messages.length() == 1 && messages.getJSONObject(0).getLong("id") == cursor) break
            val page = mutableListOf<CloudFile>()
            var next = cursor
            for (index in 0 until messages.length()) {
                val message = messages.getJSONObject(index)
                val messageId = message.getLong("id")
                next = messageId
                if (visited.add(messageId)) map(message)?.let { page.add(it) }
            }
            onPage(page)
            check(next != cursor) { "Telegram history did not advance. Your existing index has been preserved." }
            cursor = next
        }
    }

    override suspend fun delete(file: CloudFile) {
        require(currentAccountId() == file.accountId)
        verifyDestination(file.chatId)
        val existing = client.request(td("getMessage", "chat_id" to file.chatId, "message_id" to file.messageId))
        CloudMetadataEdits.requireSameContent(file, requireNotNull(map(existing)) { "The cloud record changed. Sync your library before deleting." })
        client.request(td("deleteMessages", "chat_id" to file.chatId, "message_ids" to JSONArray().put(file.messageId), "revoke" to true))
    }

    override suspend fun resolve(file: CloudFile): CloudFile? {
        require(currentAccountId() == file.accountId)
        verifyDestination(file.chatId)
        return try { map(client.request(td("getMessage", "chat_id" to file.chatId, "message_id" to file.messageId))) }
        catch (e: TelegramException) { if (e.resourceMissing) null else throw e }
    }

    companion object { const val MAX_THUMBNAIL_BYTES = 2 * 1024 * 1024; private const val CLOUD_THUMBNAIL_LIMIT = 256 * 1024 }
}
