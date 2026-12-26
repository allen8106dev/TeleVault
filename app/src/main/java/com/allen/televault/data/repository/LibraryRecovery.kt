package com.allen.televault.data.repository

import androidx.room.withTransaction
import com.allen.televault.data.local.*
import com.allen.televault.data.people.FaceFeatureCipher
import com.allen.televault.data.people.PeoplePhotoSource
import com.allen.televault.data.preferences.VaultPreferences
import com.allen.televault.domain.model.DevicePhoto
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Base64
import java.security.MessageDigest
import java.io.*
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LibraryRecovery @Inject constructor(
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val media: DeviceMediaRepository,
    private val database: VaultDatabase, private val vault: VaultRepository,
    private val cipher: FaceFeatureCipher, private val preferences: VaultPreferences,
) {
    private val dao get() = database.dao()
    fun copies(account: Long, chat: Long) = dao.libraryCopies(account, chat)
    private fun stars(a: Long, c: Long) = "star_${a}_${c}:"
    private fun decisions(a: Long, c: Long) = "people_rejected_${a}_${c}_"
    private suspend fun checkScope(a: Long, c: Long) {
        check(a != 0L && c != 0L && vault.provider.currentAccountId() == a &&
            vault.destination.value?.id == c && preferences.destination(a) == c)
        check(dao.metadata("last_index_$a:$c") != null) { "Sync your library first." }
    }

    private data class Snapshot(
        val people: List<PersonEntity>, val faces: List<FaceSampleEntity>, val scans: Map<String, String>,
        val albums: List<Pair<AlbumEntity, List<AlbumItemEntity>>>, val stars: List<String>, val decisions: List<String>, val folders: List<String>,
    )

    private suspend fun capture(a: Long, c: Long): Snapshot = database.withTransaction {
        val prefix = decisions(a, c)
        val folders = dao.libraryFolders(a, c).associateBy { it.id }
        val paths = folders.values.map { folder ->
            val parts = mutableListOf(folder.name)
            var parent = folder.parentId
            while (parent != null) {
                check(parts.size <= 100)
                val row = folders.getValue(parent)
                parts.add(row.name)
                parent = row.parentId
            }
            parts.asReversed().joinToString("/")
        }
        val scans = dao.faceScans(a, c).associate { it.mediaKey to it.signature }.toMutableMap()
        val aliases = mutableMapOf<String, String>()
        // Only promote a device reference when the completed upload and scan describe the same version.
        for (record in dao.completedPeopleUploads(a, c)) {
            val t = record.transfer
            val remote = t.cloudKey ?: continue
            if (record.candidateSize != t.totalBytes || record.candidateModifiedAt == null ||
                record.candidateGeneration == null || remote in scans || t.sourceUri in aliases) continue
            val version = com.allen.televault.domain.people.FaceMath.VERSION
            if (scans[t.sourceUri] == "$version:device:${t.totalBytes}:${record.candidateModifiedAt}:${record.candidateGeneration}") {
                aliases[t.sourceUri] = remote
                scans[remote] = "$version:cloud:${t.sha256}:${t.totalBytes}"
            }
        }
        val samples = dao.libraryFaces(a, c).map { face ->
            aliases[face.mediaKey]?.let { face.copy(mediaKey = it) } ?: face
        }
        Snapshot(dao.libraryPeople(a, c), samples, scans,
            dao.libraryAlbums(a).mapNotNull { album ->
                val all = dao.albumItems(album.id)
                val scoped = all.filter { it.cloudKey?.startsWith("$a:$c:") ?: it.mediaKey.startsWith("content://media/") }
                if (all.isNotEmpty() && scoped.isEmpty()) null else album to scoped
            }, dao.libraryStars(stars(a, c)), dao.libraryDecisions(prefix).map { it.removePrefix(prefix) }, paths)
    }

    private suspend fun encode(data: Snapshot, local: Map<String, DevicePhoto>): ByteArray {
        val buffer = ByteArrayOutputStream()
        val out = DataOutputStream(buffer)
        fun limit() = require(buffer.size() < LibraryArchive.MAX_BYTES - 45) { "Library copy exceeds 24 MB." }
        with(out) {
            writeInt(data.people.size)
            for (person in data.people) { writeUTF(person.id); writeUTF(person.name); limit() }
            writeInt(data.faces.size)
            for (face in data.faces) {
                currentCoroutineContext().ensureActive()
                com.allen.televault.core.common.InteractiveWorkBudget.shared.awaitIdle()
                writeUTF(face.id); writeUTF(face.personId); writeUTF(face.mediaKey)
                writeUTF(data.scans.getValue(face.mediaKey))
                writeFloat(face.x); writeFloat(face.y); writeFloat(face.width); writeFloat(face.height)
                val values = cipher.decrypt(face.features)
                try { values.forEach(::writeFloat) } finally { values.fill(0f) }
                limit()
            }
            writeInt(data.albums.size)
            for ((album, items) in data.albums) {
                writeUTF(album.id); writeUTF(album.name); writeLong(album.createdAt)
                writeInt(items.size)
                for (item in items) {
                    val key = item.cloudKey ?: item.mediaKey
                    writeUTF(key); writeLong(item.addedAt); writeBoolean(item.mediaKey == album.coverMediaKey)
                    writeUTF(local[key]?.let { PeoplePhotoSource(it, null).signature }.orEmpty())
                    limit()
                }
                limit()
            }
            for (keys in listOf(data.stars, data.decisions, data.folders)) {
                writeInt(keys.size)
                for (key in keys) { writeUTF(key); limit() }
            }
        }
        return buffer.toByteArray()
    }

    private val lock = Mutex()
    private fun setting(a: Long, c: Long) = "library_daily_${a}_$c"
    fun automatic(a: Long, c: Long) = dao.observeMetadata(setting(a, c)).map { it != null }

    suspend fun disable(a: Long, c: Long) = withContext(Dispatchers.IO) {
        lock.withLock {
            dao.deleteMetadata(setting(a, c))
            LibraryCopyWorker.schedule(context, a, c, false)
        }
    }

    suspend fun save(a: Long, c: Long, password: CharArray, photos: List<DevicePhoto>, daily: Boolean) =
        withContext(Dispatchers.IO) {
            try {
                lock.withLock {
                    checkScope(a, c)
                    val material = LibraryArchive.derive(password)
                    try {
                        val key = setting(a, c)
                        val wrapped = if (daily) Base64.getEncoder().encodeToString(
                            cipher.encryptPreview(material, key)) else null
                        writeCopy(a, c, material, photos, wrapped, null)
                        if (daily) LibraryCopyWorker.schedule(context, a, c, true)
                        else {
                            dao.deleteMetadata(key)
                            LibraryCopyWorker.schedule(context, a, c, false)
                        }
                    } finally { material.fill(0) }
                }
            } finally { password.fill(0.toChar()) }
        }

    internal suspend fun daily(a: Long, c: Long) = withContext(Dispatchers.IO) {
        lock.withLock {
            val key = setting(a, c)
            val parts = dao.metadata(key)?.value?.split(':') ?: return@withLock
            check(parts.size == 3)
            // Never resubmit an unresolved send, even after a process restart.
            val last = dao.transfer(parts[1]) ?: return@withLock
            if (last.accountId != a || last.chatId != c || last.state != "COMPLETED") return@withLock
            if (preferences.destination(a) != c) return@withLock
            val auth = withTimeoutOrNull(45_000) {
                vault.provider.auth.first { it.step == com.allen.televault.domain.model.AuthStep.READY }
            } ?: return@withLock
            if (auth.accountId != a) return@withLock
            vault.preparePeopleDestination(a, c)
            checkScope(a, c)
            val material = cipher.decryptPreview(Base64.getDecoder().decode(parts[0]), key)
            try { writeCopy(a, c, material, media.photos(), parts[0], parts[2]) }
            finally { material.fill(0) }
        }
    }

    private suspend fun writeCopy(a: Long, c: Long, material: ByteArray, photos: List<DevicePhoto>,
        wrapped: String?, previous: String?) {
        val data = capture(a, c)
        check(data.faces.isNotEmpty() || data.albums.isNotEmpty() || data.stars.isNotEmpty() || data.folders.isNotEmpty()) {
            "No people, albums, folders or stars to back up yet."
        }
        val plain = encode(data, photos.associateBy { it.uri })
        try {
            val digest = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(plain))
            if (digest == previous) return
            val sealed = LibraryArchive.sealWithKey(plain, material, a, c)
            checkScope(a, c)
            vault.queueLibraryCopy(a, c, sealed) { transfer ->
                wrapped?.let { AppMetadataEntity(setting(a, c), "$it:$transfer:$digest") }
            }
        } finally { plain.fill(0) }
    }

    suspend fun restore(file: CloudFileEntity, password: CharArray, photos: List<DevicePhoto>) = withContext(Dispatchers.IO) {
        val a = file.accountId
        val c = file.chatId
        try {
            checkScope(a, c)
            require(file.mimeType == "application/vnd.televault.library" && file.size in 46L..LibraryArchive.MAX_BYTES.toLong())
            var encrypted: ByteArray? = null
            vault.pickerMedia(file) { encrypted = it.readBytes() }
            val plain = try { LibraryArchive.open(requireNotNull(encrypted), password, a, c) }
                catch (_: java.security.GeneralSecurityException) { error("Wrong passphrase or damaged library copy.") }
            try {
                val local = photos.associateBy { it.uri }
                val cloud = dao.allFiles(a, c).associateBy { it.key }
                val data = decode(plain, a, c, local, cloud)
                checkScope(a, c)
                applySnapshot(a, c, data)
            } finally { plain.fill(0) }
        } finally { password.fill(0.toChar()) }
    }

    private suspend fun decode(bytes: ByteArray, a: Long, c: Long, local: Map<String, DevicePhoto>,
        cloud: Map<String, CloudFileEntity>): Snapshot = with(DataInputStream(bytes.inputStream())) {
        fun count() = readInt().also { require(it in 0..200_000 && it <= available()) }
        fun id() = readUTF().also { require(UUID.fromString(it).toString() == it) }
        val people = List(count()) {
            PersonEntity(id(), a, c, readUTF().also { require(it.length <= 80 && it.none(Char::isISOControl)) })
        }
        val ids = people.mapTo(hashSetOf()) { it.id }
        require(ids.size == people.size)
        val scans = mutableMapOf<String, String>()
        val faces = List(count()) {
            currentCoroutineContext().ensureActive()
            val face = id()
            val person = id().also { require(it in ids) }
            val key = readUTF()
            val signature = readUTF()
            val current = cloud[key]?.let { PeoplePhotoSource(null, it).signature }
                ?: local[key]?.let { PeoplePhotoSource(it, null).signature }
            if (current != null) require(signature == current) { "A photo has changed. The library was left untouched." }
            require(key.startsWith("$a:$c:") || key.startsWith("content://media/"))
            require(scans.getOrPut(key) { signature } == signature)
            val box = FloatArray(4) { readFloat().also { require(it.isFinite()) } }
            require(box[2] > 0 && box[3] > 0)
            val vector = FloatArray(128) { readFloat().also { require(it.isFinite()) } }
            val protected = try { cipher.encrypt(vector) } finally { vector.fill(0f) }
            FaceSampleEntity(face, a, c, person, key, protected, box[0], box[1], box[2], box[3])
        }
        val albums = List(count()) {
            val album = id()
            val name = readUTF()
            val created = readLong()
            var cover: String? = null
            val items = List(count()) {
                val key = readUTF()
                val added = readLong()
                if (readBoolean()) cover = key
                val signature = readUTF()
                val remote = key.startsWith("$a:$c:")
                require(remote || key.startsWith("content://media/"))
                if (!remote && key in local && signature.isNotEmpty()) {
                    require(PeoplePhotoSource(local.getValue(key), null).signature == signature)
                }
                AlbumItemEntity(UUID.randomUUID().toString(), album, key,
                    if (remote) null else key, if (remote) key else null, added)
            }
            AlbumEntity(album, a, name, created, cover) to items
        }
        val starred = List(count()) { readUTF().also { require(it.startsWith("$a:$c:")) } }
        val rejected = List(count()) { readUTF() }.filter { pair ->
            val parts = pair.split(':')
            parts.size == 2 && parts.all { it in ids }
        }
        val folders = List(count()) { readUTF().also { require(it.length in 1..100) } }
        require(available() == 0)
        Snapshot(people, faces, scans, albums, starred, rejected, folders)
    }

    private suspend fun applySnapshot(a: Long, c: Long, data: Snapshot) = database.withTransaction {
        check(vault.provider.auth.value.accountId == a && vault.destination.value?.id == c)
        val existing = dao.libraryPeople(a, c).associateBy { it.id }
        val occupied = dao.libraryFaces(a, c).mapTo(hashSetOf()) { it.mediaKey }
        val missing = data.faces.filter { it.mediaKey !in occupied }
        val required = missing.mapTo(hashSetOf()) { it.personId }
        dao.insertPeople(data.people.filter { it.id in required && it.id !in existing })
        check(dao.libraryPeople(a, c).mapTo(hashSetOf()) { it.id }.containsAll(required))
        dao.insertFaces(missing)
        for ((key, signature) in data.scans) {
            if (key !in occupied) dao.insertFaceScan(FaceScanEntity(a, c, key, signature))
        }
        for (pair in data.decisions) dao.metadata(AppMetadataEntity(decisions(a, c) + pair, "1"))
        for ((album, items) in data.albums) {
            if (dao.album(a, album.id) == null) dao.insertAlbum(album)
            dao.insertAlbumItems(items)
        }
        for (path in data.folders) vault.restoreLibraryFolder(a, c, path)
        for (key in data.stars) dao.metadata(AppMetadataEntity(stars(a, c) + key, key))
        check(vault.provider.auth.value.accountId == a && vault.destination.value?.id == c)
        "Restored ${missing.size} faces. Merged ${data.albums.size} albums and ${data.stars.size} stars."
    }
}
