package com.allen.televault.data.documents

import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import androidx.room.InvalidationTracker
import com.allen.televault.R
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.data.local.VaultDao
import com.allen.televault.data.local.VaultDatabase
import com.allen.televault.data.preferences.VaultPreferences
import com.allen.televault.data.repository.VaultRepository
import com.allen.televault.domain.model.AuthStep
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileNotFoundException

@EntryPoint
@InstallIn(SingletonComponent::class)
interface DocumentsDependencies {
    fun repository(): VaultRepository
    fun database(): VaultDatabase
    fun preferences(): VaultPreferences
}

/** Read-only SAF source. The system picker owns selection and grants access to chosen documents. */
@OptIn(kotlinx.coroutines.FlowPreview::class)
class TeleVaultDocumentsProvider : DocumentsProvider() {
    // Providers are constructed before Application.onCreate/Hilt injection finishes.
    private val dependencies by lazy { EntryPointAccessors.fromApplication(requireNotNull(context), DocumentsDependencies::class.java) }
    private val repository get() = dependencies.repository()
    private val dao: VaultDao get() = dependencies.database().dao()
    private val authority get() = "${requireNotNull(context).packageName}.documents"
    private val changesUri get() = android.net.Uri.parse("content://$authority")
    private val watcher = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var observing = false
    private var observer: InvalidationTracker.Observer? = null
    private val thumbnailSlots = Semaphore(2)

    override fun onCreate() = true

    @Synchronized
    private fun observeChanges() {
        if (observing) return
        observing = true
        observer = object : InvalidationTracker.Observer("cloud_files", "binned_media") {
            override fun onInvalidated(tables: Set<String>) = notifyCatalog()
        }.also { dependencies.database().invalidationTracker.addObserver(it) }
        watcher.launch {
            combine(repository.provider.auth, dependencies.preferences().values) { auth, prefs -> auth to prefs }
                .debounce(300).collect {
                    requireNotNull(context).contentResolver.notifyChange(DocumentsContract.buildRootsUri(authority), null)
                    notifyCatalog()
                }
        }
    }

    private fun notifyCatalog() { context?.contentResolver?.notifyChange(changesUri, null) }

    override fun shutdown() {
        watcher.cancel()
        observer?.let { dependencies.database().invalidationTracker.removeObserver(it) }
        super.shutdown()
    }

    private suspend fun selected(waitForStartup: Boolean = true): PickerDocumentId? {
        val auth = if (waitForStartup) withTimeoutOrNull(5_000) {
            repository.provider.auth.first { it.step != AuthStep.STARTING }
        } ?: return null else repository.provider.auth.value
        if (auth.step != AuthStep.READY) return null
        val account = repository.provider.currentAccountId()
        val chat = dependencies.preferences().destination(account)
        return if (account > 0 && chat != 0L) PickerDocumentId(account, chat, "root") else null
    }

    private suspend fun checked(value: String): PickerDocumentId {
        val id = PickerDocumentId.parse(value) ?: throw FileNotFoundException("Invalid document.")
        val root = selected() ?: throw FileNotFoundException("Open TeleVault and connect your storage first.")
        if (id.account != root.account || id.chat != root.chat) throw FileNotFoundException("Storage changed. Select the file again.")
        return id
    }

    private suspend fun file(id: PickerDocumentId): CloudFileEntity {
        if (id.kind != "file") throw FileNotFoundException("Select a file.")
        val row = dao.file("${id.account}:${id.chat}:${id.message}")
        if (row == null || row.accountId != id.account || row.chatId != id.chat || row.messageId != id.message ||
            row.size < 0 || row.sha256?.matches(TRUSTED_HASH) != true ||
            dao.binnedMedia(id.account).any { it.chatId == id.chat &&
                (it.cloudKey == row.key || it.mediaKey == row.key || it.mediaKey == "cloud:${row.key}") }) {
            throw FileNotFoundException("This file is no longer available. Open TeleVault to refresh your files.")
        }
        return row
    }

    override fun queryRoots(projection: Array<out String>?): Cursor = io {
        val cursor = cursor(projection, ROOT_COLUMNS)
        selected(waitForStartup = false)?.let { root ->
            cursor.add(mapOf(Root.COLUMN_ROOT_ID to root.encode(), Root.COLUMN_DOCUMENT_ID to root.encode(),
                Root.COLUMN_TITLE to "TeleVault", Root.COLUMN_SUMMARY to "Photos and files",
                Root.COLUMN_MIME_TYPES to "*/*", Root.COLUMN_ICON to R.mipmap.ic_launcher,
                Root.COLUMN_FLAGS to (Root.FLAG_SUPPORTS_SEARCH or Root.FLAG_SUPPORTS_RECENTS)))
        }
        cursor
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = io {
        val id = checked(documentId)
        cursor(projection, DOCUMENT_COLUMNS).apply { addDocument(id, if (id.kind == "file") file(id) else null) }
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
        children(parentDocumentId, projection, null)

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, queryArgs: Bundle?): Cursor =
        children(parentDocumentId, projection, queryArgs)

    private fun children(parent: String, projection: Array<out String>?, args: Bundle?): Cursor = io {
        val id = checked(parent)
        cursor(projection, DOCUMENT_COLUMNS).apply {
            when (id.kind) {
                "root" -> { addDocument(id.copy(kind = "photos")); addDocument(id.copy(kind = "files")) }
                "photos", "files" -> {
                    val offset = (args?.getInt(android.content.ContentResolver.QUERY_ARG_OFFSET, 0) ?: 0).coerceAtLeast(0)
                    val limit = (args?.getInt(android.content.ContentResolver.QUERY_ARG_LIMIT, Int.MAX_VALUE) ?: Int.MAX_VALUE).coerceAtLeast(0)
                    addFiles(id, "", limit, offset)
                }
                else -> throw FileNotFoundException("This document is not a folder.")
            }
        }
    }

    override fun queryRecentDocuments(rootId: String, projection: Array<out String>?): Cursor = io {
        val id = checked(rootId)
        if (id.kind != "root") throw FileNotFoundException()
        cursor(projection, DOCUMENT_COLUMNS).apply { addFiles(id, "", 64, 0) }
    }

    override fun querySearchDocuments(rootId: String, query: String, projection: Array<out String>?): Cursor = io {
        val id = checked(rootId)
        if (id.kind != "root") throw FileNotFoundException()
        cursor(projection, DOCUMENT_COLUMNS).apply { addFiles(id, query.take(256), Int.MAX_VALUE, 0) }
    }

    private suspend fun MatrixCursor.addFiles(id: PickerDocumentId, query: String, limit: Int, offset: Int) {
        dao.pickerFiles(id.account, id.chat, id.kind == "photos", query, limit, offset).forEach { row ->
            currentCoroutineContext().ensureActive()
            if (row.sha256?.matches(TRUSTED_HASH) == true)
                addDocument(id.copy(kind = "file", message = row.messageId), row)
        }
    }

    private fun MatrixCursor.addDocument(id: PickerDocumentId, row: CloudFileEntity? = null) {
        val name = row?.name ?: when (id.kind) { "photos" -> "Photos and videos"; "files" -> "All files"; else -> "TeleVault" }
        add(mapOf(Document.COLUMN_DOCUMENT_ID to id.encode(), Document.COLUMN_DISPLAY_NAME to name,
            Document.COLUMN_MIME_TYPE to (row?.mimeType?.ifBlank { "application/octet-stream" } ?: Document.MIME_TYPE_DIR),
            Document.COLUMN_SIZE to row?.size, Document.COLUMN_LAST_MODIFIED to row?.createdAt,
            Document.COLUMN_FLAGS to if (row != null && (row.mimeType.startsWith("image/") || row.mimeType.startsWith("video/")))
                Document.FLAG_SUPPORTS_THUMBNAIL else 0))
    }

    override fun openDocumentThumbnail(documentId: String, sizeHint: Point, signal: CancellationSignal?): AssetFileDescriptor {
        var opened: AssetFileDescriptor? = null
        try {
            return io(signal) { thumbnailSlots.withPermit {
                val id = checked(documentId)
                val source = repository.pickerThumbnail(file(id)) ?: throw FileNotFoundException("No thumbnail available.")
                currentCoroutineContext().ensureActive()
                val bitmap = BitmapFactory.decodeFile(source.path) ?: throw FileNotFoundException("No thumbnail available.")
                val ratio = minOf(1f, (sizeHint.x.coerceIn(1, 512) * 2f) / bitmap.width,
                    (sizeHint.y.coerceIn(1, 512) * 2f) / bitmap.height)
                var scaled = bitmap
                var temp: File? = null
                try {
                    if (ratio < 1f) scaled = Bitmap.createScaledBitmap(bitmap,
                        (bitmap.width * ratio).toInt().coerceAtLeast(1), (bitmap.height * ratio).toInt().coerceAtLeast(1), true)
                    val output = File.createTempFile("tvpicker_thumb_", ".jpg", requireNotNull(context).cacheDir)
                    temp = output
                    output.outputStream().use { check(scaled.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                    file(checked(documentId))
                    currentCoroutineContext().ensureActive()
                    opened = AssetFileDescriptor(ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_ONLY), 0, output.length())
                    requireNotNull(opened)
                } finally {
                    if (scaled !== bitmap) scaled.recycle()
                    bitmap.recycle()
                    temp?.delete()
                }
            } }
        } catch (error: Exception) {
            opened?.close()
            if (error is OperationCanceledException || error is FileNotFoundException) throw error
            throw FileNotFoundException("No thumbnail available.")
        }
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("TeleVault files are read-only here.")
        var opened: ParcelFileDescriptor? = null
        try {
            return io(signal) {
                val id = checked(documentId)
                repository.pickerMedia(file(id)) { verified ->
                    opened = ParcelFileDescriptor.open(verified, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                checked(documentId)
                currentCoroutineContext().ensureActive()
                requireNotNull(opened)
            }
        } catch (error: Exception) {
            opened?.close()
            if (error is OperationCanceledException || error is FileNotFoundException) throw error
            throw FileNotFoundException("Unable to prepare this file. Open TeleVault, check your connection and available cache space, then try again.")
        }
    }

    private fun cursor(projection: Array<out String>?, defaults: Array<String>) =
        MatrixCursor(projection?.map { it }?.toTypedArray() ?: defaults).apply {
            setNotificationUri(requireNotNull(context).contentResolver, changesUri)
        }

    private fun MatrixCursor.add(values: Map<String, Any?>) { addRow(columnNames.map { values[it] }.toTypedArray()) }

    private fun <T> io(signal: CancellationSignal? = null, block: suspend () -> T): T {
        signal?.throwIfCanceled()
        try {
            return runBlocking(Dispatchers.IO) {
                observeChanges()
                val job = currentCoroutineContext().job
                signal?.setOnCancelListener { job.cancel() }
                block().also { ensureActive(); signal?.throwIfCanceled() }
            }
        } catch (_: CancellationException) {
            throw OperationCanceledException()
        } finally { signal?.setOnCancelListener(null) }
    }

    companion object {
        private val TRUSTED_HASH = Regex("[a-f0-9]{64}")
        private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES, Root.COLUMN_ICON)
        private val DOCUMENT_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
    }
}
