package com.allen.televault.data.repository

import com.allen.televault.data.local.AppMetadataEntity
import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.data.local.ManagedFolderEntity
import com.allen.televault.data.local.VaultDao
import com.allen.televault.domain.model.CloudFile
import com.allen.televault.domain.model.CloudOperationException
import com.allen.televault.domain.model.Destination
import com.allen.televault.domain.repository.CloudStorageProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withPermit
import java.util.UUID

/** Cloud-backed logical folder metadata; uses the vault's gate for all Telegram writes. */
internal class CloudFolderRepository(
    private val provider: CloudStorageProvider,
    private val dao: VaultDao,
    private val destination: MutableStateFlow<Destination?>,
    private val operationGate: BoundedOperationGate,
    private val bootCount: () -> Int,
) {
    suspend fun create(rawName: String, parentId: String?) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val account = provider.currentAccountId()
        val chat = requireNotNull(destination.value) { "Choose storage before creating folders." }
        provider.verifyDestination(chat.id)
        val name = validFolderName(rawName)
        if (parentId != null) requireNotNull(dao.managedFolder(account, chat.id, parentId)) { "The parent folder is no longer available." }
        val parentPath = parentId?.let { folderPath(account, chat.id, it) }.orEmpty()
        require((if (parentPath.isBlank()) name else "$parentPath/$name").length <= 100) { "This folder would exceed the metadata path limit." }
        require(dao.siblingNamed(account, chat.id, parentId, name.lowercase()) == null) { "A folder with this name already exists here." }
        val now = System.currentTimeMillis()
        dao.insertFolder(ManagedFolderEntity(UUID.randomUUID().toString(), account, chat.id, parentId, name, name.lowercase(), now, now))
    }

    suspend fun rename(folderId: String, rawName: String) = operationGate.withPermit {
        val account = provider.currentAccountId()
        val chat = requireNotNull(destination.value) { "Choose storage before renaming folders." }
        provider.verifyDestination(chat.id)
        val folder = requireNotNull(dao.managedFolder(account, chat.id, folderId)) { "This folder is no longer available." }
        val name = validFolderName(rawName)
        require(dao.duplicateSibling(account, chat.id, folder.parentId, folder.id, name.lowercase()) == null) { "A folder with this name already exists here." }
        val journal = "folder_rename_${folder.id}"
        dao.metadata(AppMetadataEntity(journal, name))
        applyRename(account, chat.id, folder, name, journal)
    }

    suspend fun moveFile(file: CloudFileEntity, folderId: String?) = operationGate.withPermit {
        val account = provider.currentAccountId()
        val chat = requireNotNull(destination.value) { "Choose storage before moving files." }
        check(file.accountId == account && file.chatId == chat.id) { "Reconnect the account and destination that own this file." }
        provider.verifyDestination(chat.id)
        val targetFolder = folderId?.let { requireNotNull(dao.managedFolder(account, chat.id, it)) { "The destination folder is no longer available." } }
        val path = folderId?.let { folderPath(account, chat.id, it) }.orEmpty()
        val updated = updateCloudFolder(file, path)
        check(updated.id == file.id && updated.messageId == file.messageId && updated.sha256 == file.sha256 && updated.folder == path) {
            "Telegram did not confirm the folder metadata update. Rebuild your cloud index before retrying."
        }
        dao.assignFolder(file.key, targetFolder?.id, path)
    }

    suspend fun renameFile(file: CloudFileEntity, rawName: String) = operationGate.withPermit {
        val account = provider.currentAccountId()
        val chat = requireNotNull(destination.value) { "Choose storage before renaming files." }
        check(file.accountId == account && file.chatId == chat.id) { "The selected file belongs to another account or storage." }
        val name = rawName.trim()
        com.allen.televault.domain.model.CloudMetadataEdits.caption(file.model(), name)
        val updated = updateCloudFolder(file, file.folder, name)
        com.allen.televault.domain.model.CloudMetadataEdits.requireSameContent(file.model(), updated)
        check(updated.name == name) { "Rename could not be confirmed. Rebuild the cloud index." }
        dao.renameCloudFile(account, chat.id, file.key, file.id, name)
    }

    suspend fun ensureFolderPath(account: Long, chat: Long, path: String): String? {
        if (path.isBlank()) return null
        var parent: String? = null
        for (part in path.split('/')) {
            val name = validFolderName(part)
            val normalized = name.lowercase()
            var row = dao.siblingNamed(account, chat, parent, normalized)
            if (row == null) {
                val now = System.currentTimeMillis()
                row = ManagedFolderEntity(UUID.randomUUID().toString(), account, chat, parent, name, normalized, now, now)
                dao.insertFolder(row)
            }
            parent = row.id
        }
        return parent
    }

    suspend fun seedAssociations(account: Long, chat: Long) {
        for (file in dao.allFiles(account, chat)) {
            if (file.folder.isBlank() || file.folderId != null) continue
            val id = ensureFolderPath(account, chat, file.folder)
            dao.assignFolder(file.key, id, file.folder)
        }
    }

    suspend fun resumePendingRenames(account: Long, chat: Long) {
        val rows = dao.observeMetadataPrefix("folder_rename_").first()
        for (row in rows) {
            val id = row.key.removePrefix("folder_rename_")
            val folder = dao.managedFolder(account, chat, id) ?: continue
            applyRename(account, chat, folder, validFolderName(row.value), row.key)
        }
    }

    private suspend fun applyRename(account: Long, chat: Long, folder: ManagedFolderEntity, name: String, journal: String) {
        require(dao.duplicateSibling(account, chat, folder.parentId, folder.id, name.lowercase()) == null) { "A folder with this name already exists here." }
        dao.upsertFolder(folder.copy(name = name, normalizedName = name.lowercase(), modifiedAt = System.currentTimeMillis()))
        val all = dao.observeFolders(account, chat).first()
        val descendants = buildList {
            fun visit(parent: String) { add(parent); all.filter { it.parentId == parent }.forEach { visit(it.id) } }
            visit(folder.id)
        }
        try {
            for (id in descendants) {
                val target = folderPath(account, chat, id)
                for (file in dao.filesInFolder(account, chat, id)) {
                    val updated = updateCloudFolder(file, target)
                    dao.assignFolder(file.key, id, target)
                    check(updated.id == file.id && updated.messageId == file.messageId && updated.sha256 == file.sha256)
                }
            }
            dao.deleteMetadata(journal)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw IllegalStateException("Folder rename is incomplete. Its recovery marker is saved; rebuild the cloud index when Telegram is available to finish it safely.", error)
        }
    }

    private suspend fun folderPath(account: Long, chat: Long, id: String): String {
        val folder = requireNotNull(dao.managedFolder(account, chat, id)) { "This folder no longer exists." }
        val parts = mutableListOf(folder.name)
        var parent = folder.parentId
        var remaining = 32
        while (parent != null) {
            check(remaining-- > 0) { "Invalid circular folder structure." }
            val row = requireNotNull(dao.managedFolder(account, chat, parent)) { "The parent folder is missing." }
            parts.add(row.name)
            parent = row.parentId
        }
        return parts.asReversed().joinToString("/").also { require(it.length <= 100) { "Folder path exceeds the metadata limit." } }
    }

    private suspend fun updateCloudFolder(file: CloudFileEntity, path: String, rename: String? = null): CloudFile {
        val key = "cooldown_${file.accountId}"
        val raw = dao.metadata(key)?.value
        check(raw != "unknown") { "Telegram has an unknown active cooldown. Wait for the existing transfer status to clear before organizing files." }
        val deadline = BackupCooldown.deadline(raw)
        check(deadline == null || BackupCooldown.remainingMillis(deadline, System.currentTimeMillis(),
            android.os.SystemClock.elapsedRealtime(), bootCount()) == 0L) {
            "Telegram requested a cooldown. Wait for it to expire before organizing files."
        }
        try {
            return if (rename == null) provider.updateFolder(file.model(), path) else provider.rename(file.model(), rename)
        } catch (error: CloudOperationException) {
            if (error.rateLimited) {
                val value = error.retryAfterSeconds?.let {
                    BackupCooldown.extend(raw, it, System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime(), bootCount())
                } ?: "unknown"
                dao.metadata(AppMetadataEntity(key, value))
            }
            throw error
        }
    }

    private fun validFolderName(value: String): String = value.trim().also {
        require(it.isNotEmpty() && it.length <= 60 && it !in setOf(".", "..") && it.none { c -> c == '/' || c == '\\' || c.isISOControl() }) {
            "Use a folder name from 1 to 60 characters without slashes or control characters."
        }
    }
}
