package com.allen.televault.data.repository

import android.content.Context
import android.provider.MediaStore
import androidx.core.net.toUri
import com.allen.televault.data.local.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Room-backed album and Bin operations, kept separate from cloud file and transfer coordination. */
@Singleton
class CollectionsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dao: VaultDao,
) {
    fun albumsWithCount(account: Long): Flow<List<AlbumWithCount>> =
        if (account == 0L) flowOf(emptyList()) else dao.observeAlbumsWithCount(account).distinctUntilChanged().flowOn(Dispatchers.Default)

    fun albumItems(albumId: String): Flow<List<AlbumItemEntity>> =
        dao.observeAlbumItems(albumId).distinctUntilChanged().flowOn(Dispatchers.Default)

    suspend fun createAlbum(account: Long, rawName: String, initialItems: List<AlbumItemEntity> = emptyList()): String = withContext(Dispatchers.IO) {
        val name = rawName.trim().takeIf { it.isNotBlank() } ?: "Untitled Album"
        val albumId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val coverKey = initialItems.firstOrNull()?.mediaKey
        dao.insertAlbum(AlbumEntity(albumId, account, name, now, coverKey))
        if (initialItems.isNotEmpty()) {
            dao.insertAlbumItems(initialItems.map { it.copy(albumId = albumId) })
        }
        albumId
    }

    suspend fun renameAlbum(account: Long, albumId: String, rawName: String) = withContext(Dispatchers.IO) {
        val name = rawName.trim().takeIf { it.isNotBlank() } ?: "Untitled Album"
        dao.renameAlbum(account, albumId, name)
    }

    suspend fun deleteAlbum(account: Long, albumId: String) = withContext(Dispatchers.IO) {
        dao.deleteAlbum(account, albumId)
    }

    suspend fun addItemsToAlbum(account: Long, albumId: String, items: List<AlbumItemEntity>): AlbumMembershipResult = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext AlbumMembershipResult(0, 0)
        val inserted = dao.insertAlbumItems(items.map { it.copy(albumId = albumId) })
        val added = inserted.count { it != -1L }
        val album = dao.album(account, albumId)
        if (album != null && album.coverMediaKey == null) {
            dao.updateAlbumCover(account, albumId, items.first().mediaKey)
        }
        AlbumMembershipResult(added, items.size - added)
    }

    suspend fun removeItemsFromAlbum(account: Long, albumId: String, mediaKeys: List<String>) = withContext(Dispatchers.IO) {
        if (mediaKeys.isEmpty()) return@withContext
        dao.removeAlbumItems(albumId, mediaKeys)
        val album = dao.album(account, albumId)
        if (album != null && album.coverMediaKey in mediaKeys) {
            val remaining = dao.albumItems(albumId)
            dao.updateAlbumCover(account, albumId, remaining.firstOrNull()?.mediaKey)
        }
    }

    fun binnedMedia(account: Long): Flow<List<BinnedMediaEntity>> =
        if (account == 0L) flowOf(emptyList()) else dao.observeBinnedMedia(account).distinctUntilChanged().flowOn(Dispatchers.Default)

    suspend fun moveToBin(account: Long, chat: Long, items: List<BinnedMediaEntity>): BinMoveResult = withContext(Dispatchers.IO) {
        if (account == 0L || items.isEmpty()) return@withContext BinMoveResult(0, 0)
        val scoped = items.map { it.copy(accountId = account, chatId = chat) }.distinctBy { it.mediaKey }
        val inserted = dao.insertBinnedMedia(scoped)
        val moved = inserted.count { it != -1L }
        BinMoveResult(moved, scoped.size - moved)
    }

    suspend fun restoreFromBin(account: Long, mediaKeys: List<String>): BinRestoreResult = withContext(Dispatchers.IO) {
        if (account == 0L || mediaKeys.isEmpty()) return@withContext BinRestoreResult(0, 0, 0)
        val existing = dao.binnedMedia(account).filter { it.mediaKey in mediaKeys.toSet() }
        mediaKeys.chunked(400).forEach { dao.deleteBinnedMedia(account, it) }
        var missingLocal = 0
        var missingCloud = 0
        existing.forEach { item ->
            if (item.deviceUri != null) {
                val stillThere = runCatching {
                    context.contentResolver.query(item.deviceUri.toUri(), arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true
                }.getOrDefault(false)
                if (!stillThere) missingLocal++
            }
            if (item.cloudKey != null && dao.file(item.cloudKey) == null) missingCloud++
        }
        BinRestoreResult(existing.size, missingLocal, missingCloud)
    }

    suspend fun planPermanentDelete(
        account: Long,
        mediaKeys: List<String>,
    ): PermanentDeleteResult = withContext(Dispatchers.IO) {
        val wanted = mediaKeys.toSet()
        val items = dao.binnedMedia(account).filter { it.mediaKey in wanted }

        val albumCloudRefCounts = mutableMapOf<String, Int>()
        val binnedCloudRefCounts = mutableMapOf<Pair<String, String>, Int>()

        items.mapNotNull { it.cloudKey }
            .distinct()
            .forEach { cloudKey ->
                albumCloudRefCounts[cloudKey] =
                    dao.albumMediaKeysForCloud(cloudKey).count { it !in wanted }

                items.filter { it.cloudKey == cloudKey }.forEach { item ->
                    binnedCloudRefCounts[cloudKey to item.mediaKey] =
                        dao.binnedMediaKeysForCloud(account, cloudKey)
                            .count { it != item.mediaKey && it !in wanted }
                }
            }

        val plan = BinPolicy.planPermanentDelete(
            items = items,
            albumCloudRefCounts = albumCloudRefCounts,
            binnedCloudRefCounts = binnedCloudRefCounts,
        )

        val cloudFiles = plan.deleteCloudKeys.mapNotNull { dao.file(it) }

        PermanentDeleteResult(
            localUris = plan.deleteLocalUris,
            cloudFiles = cloudFiles,
            preservedCloud = plan.preserveCloudKeys.size,
            mediaKeys = plan.mediaKeys,
        )
    }

}
