package com.allen.televault.data.people

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import androidx.core.net.toUri
import androidx.room.withTransaction
import com.allen.televault.data.local.*
import com.allen.televault.domain.model.CloudOperationException
import com.allen.televault.domain.people.FaceGroupPolicy
import com.allen.televault.domain.people.FaceGroupEvidence
import com.allen.televault.domain.people.PeoplePolicy
import com.allen.televault.domain.people.FaceMath
import com.allen.televault.domain.people.FaceBox
import com.allen.televault.data.repository.VaultRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class PeopleSnapshot(val account: Long = 0, val chat: Long = 0, val enabled: Boolean = false,
    val people: List<PersonEntity> = emptyList(), val faces: List<FaceSampleEntity> = emptyList(), val paused: Boolean = false, val includeCloud: Boolean = false)
data class PeopleReview(val first: FaceSampleEntity, val second: FaceSampleEntity)
data class PeopleProgress(val account: Long = 0, val chat: Long = 0, val running: Boolean = false,
    val stage: String = "", val done: Int = 0, val total: Int = 0, val skipped: Int = 0)

@Singleton
class PeopleRepository @Inject constructor(@param:ApplicationContext private val context: Context,
    private val database: VaultDatabase, private val media: DeviceMediaRepository,
    private val models: FaceModelStore, private val cipher: FaceFeatureCipher, private val vault: VaultRepository,
    private val previews: FacePreviewStore, private val previewRenderer: FacePreviewRenderer) {
    private val dao get() = database.dao()
    val progress = MutableStateFlow(PeopleProgress())
    private val gate = Mutex()
    private val previewWork = Semaphore(2)
    private fun setting(account: Long, chat: Long) = "people_enabled_${account}_$chat"

    private fun pausedKey(account: Long, chat: Long) = "people_paused_${account}_$chat"
    private fun cloudKey(account: Long, chat: Long) = "people_cloud_${account}_$chat"
    private fun rejectionPrefix(account: Long, chat: Long) = "people_rejected_${account}_${chat}_"
    private fun coverPrefix(account: Long, chat: Long) = "people_cover_checked_${account}_${chat}_"
    private fun retryPrefix(account: Long, chat: Long) = "people_retry_${account}_${chat}_"
    suspend fun active(account: Long, chat: Long): Boolean = withContext(Dispatchers.IO) {
        dao.metadata(setting(account, chat))?.value == "1" && dao.metadata(pausedKey(account, chat))?.value != "1"
    }
    suspend fun configure(account: Long, chat: Long, includeCloud: Boolean) = withContext(Dispatchers.IO) {
        require(account != 0L && vault.provider.auth.value.accountId == account && vault.destination.value?.id == chat)
        database.withTransaction {
            dao.metadata(AppMetadataEntity(cloudKey(account, chat), if (includeCloud) "1" else "0"))
            dao.metadata(AppMetadataEntity(pausedKey(account, chat), "0"))
            dao.metadata(AppMetadataEntity(setting(account, chat), "1"))
        }
    }
    suspend fun pause(account: Long, chat: Long, paused: Boolean) = withContext(Dispatchers.IO) {
        dao.metadata(AppMetadataEntity(pausedKey(account, chat), if (paused) "1" else "0"))
    }

    fun observe(account: Long, chat: Long): Flow<PeopleSnapshot> = combine(
        dao.observePeople(account, chat), dao.observeFaces(account, chat), dao.observeMetadataPrefix("people_").map { rows ->
            rows.filter { it.key in setOf(setting(account, chat), pausedKey(account, chat), cloudKey(account, chat)) }
        }.distinctUntilChanged()
    ) { people, faces, settings ->
        withContext(Dispatchers.IO) {
            previews.prioritize(account, chat, faces.groupBy { it.personId }.values.map { samples -> samples.maxBy { it.width * it.height } })
        }
        PeopleSnapshot(account, chat, settings.any { it.key == setting(account, chat) && it.value == "1" }, people, faces, settings.any { it.key == pausedKey(account, chat) && it.value == "1" }, settings.any { it.key == cloudKey(account, chat) && it.value == "1" })
    }

    suspend fun scan(account: Long, chat: Long, sources: List<PeoplePhotoSource>, stillCurrent: () -> Boolean, report: (PeopleProgress) -> Unit = { progress.value = it }) = gate.withLock {
      try {
        withContext(Dispatchers.IO) {
            require(account != 0L && chat != 0L && stillCurrent()) { "Connect Telegram and choose storage before setting up People." }
            if (!active(account, chat)) return@withContext false
            val existing = dao.observeFaces(account, chat).first()
            val scans = dao.faceScans(account, chat).associate { it.mediaKey to it.signature }
            val retryRows = dao.observeMetadataPrefix(retryPrefix(account, chat)).first()
            for (row in retryRows) if ((row.value.toLongOrNull() ?: 0L) <= System.currentTimeMillis()) dao.deleteMetadata(row.key)
            val retry = retryRows.associate { it.key to it.value }
            fun retryKey(source: PeoplePhotoSource) = retryPrefix(account, chat) + java.security.MessageDigest.getInstance("SHA-256")
                .digest((source.key + source.signature).toByteArray()).joinToString("") { "%02x".format(it) }
            fun coverKey(source: PeoplePhotoSource) = coverPrefix(account, chat) + java.security.MessageDigest.getInstance("SHA-256")
                .digest(source.key.toByteArray()).joinToString("") { "%02x".format(it) }
            val coverChecks = dao.observeMetadataPrefix(coverPrefix(account, chat)).first().associate { it.key to it.value }
            val missingGroupCovers = existing.groupBy { it.personId }.values.map { faces -> faces.maxBy { it.width * it.height } }
                .filterNot(previews::contains).map { it.mediaKey }.toSet()
            val existingByMedia = existing.groupBy { it.mediaKey }
            val candidates = sources.distinctBy { it.key }.filter { (scans[it.key] != it.signature || (it.key in missingGroupCovers && coverChecks[coverKey(it)] != it.signature)) &&
                (retry[retryKey(it)]?.toLongOrNull() ?: 0L) <= System.currentTimeMillis() }
                .sortedBy { PeoplePolicy.priority(scans[it.key], it.signature) }.take(80)
            if (candidates.isEmpty()) return@withContext false
            val indexed = existing.associate { it.id to (it to cipher.decrypt(it.features)) }.toMutableMap()
            val prototypes = indexed.values.groupBy { it.first.personId }.mapValues { (_, samples) -> samples.map { it.second } }.toMutableMap()
            report(PeopleProgress(account, chat, true, "Preparing recognition models"))
            val (detector, recognizer) = models.prepare { bytes, total ->
                report(PeopleProgress(account, chat, true, "Downloading verified models: ${bytes * 100 / total}%"))
            }
            currentCoroutineContext().ensureActive()
            check(stillCurrent() && active(account, chat))

            val existingCounts = existing.groupingBy { it.mediaKey }.eachCount().toMutableMap()
            var done = 0; var skipped = 0; var count = existing.size; var limited = false
            FaceEngine(detector, recognizer).use { engine ->
                for (source in candidates) {
                    currentCoroutineContext().ensureActive()
                    check(stillCurrent() && active(account, chat)) { "People analysis paused or storage changed." }
                    val replacing = (existingCounts[source.key] ?: 0) + (source.device?.uri?.takeIf { it != source.key }?.let { existingCounts[it] } ?: 0)
                    if (count - replacing >= 5000) { limited = true; skipped++; done++; continue }
                    report(PeopleProgress(account, chat, true, if (source.device != null) "Analyzing device photos" else "Verifying a backed-up photo for local analysis", done, candidates.size, skipped))
                    if (source.device == null) {
                        if (dao.metadata(cloudKey(account, chat))?.value != "1") return@withContext false
                        if (dao.orphanCandidates(account).isNotEmpty()) {
                            report(PeopleProgress(account, chat, stage = "Waiting for your queued transfers before cloud face analysis."))
                            return@withContext true
                        }
                        vault.requirePeopleCloudAccess(account, chat)
                    }
                    try {
                        val photo = source.device
                        if (scans[source.key] == source.signature) {
                            val covers = withSource(source, account, chat, stillCurrent) { uri ->
                                existingByMedia[source.key].orEmpty().filterNot(previews::contains).mapNotNull { face ->
                                    renderCover(uri, face)?.let { face to it }
                                }
                            }
                            for ((face, bytes) in covers) saveCover(face, bytes)
                            // One automatic upgrade per signature; cache eviction must not cause repeated original downloads.
                            dao.metadata(AppMetadataEntity(coverKey(source), source.signature))
                            done++; continue
                        }
                        val features = withSource(source, account, chat, stillCurrent) { uri -> analyze(engine, uri) }
                        currentCoroutineContext().ensureActive()
                        check(stillCurrent() && active(account, chat)) { "Storage changed or analysis paused." }
                        // Never mark a partly indexed photo as finished when the local limit is reached.
                        if (features.size > 5000 - count + replacing) { limited = true; skipped++; done++; continue }
                        val matching = prototypes.toMutableMap()
                        val used = mutableSetOf<String>()
                        val people = mutableListOf<PersonEntity>(); val faces = mutableListOf<FaceSampleEntity>()
                        for ((box, vector) in features.map { it.box to it.vector }) {
                            val id = PeoplePolicy.match(vector, matching, used) ?: UUID.randomUUID().toString()
                            used += id
                            people += PersonEntity(id, account, chat)
                            faces += FaceSampleEntity(UUID.randomUUID().toString(), account, chat, id, source.key,
                                cipher.encrypt(vector), box.x, box.y, box.width, box.height)
                            matching[id] = matching[id].orEmpty() + listOf(vector)
                        }
                        dao.commitFaceScan(FaceScanEntity(account, chat, source.key, source.signature), people.distinctBy { it.id }, faces, photo?.uri?.takeIf { it != source.key })
                        for ((face, result) in faces.zip(features)) {
                            currentCoroutineContext().ensureActive()
                            result.preview?.let { saveCover(face, it) }
                        }
                        count += faces.size - replacing
                        existingCounts[source.key] = faces.size
                        photo?.uri?.takeIf { it != source.key }?.let { existingCounts.remove(it) }
                        // Rebuild from committed rows so replaced/aliased faces cannot remain ghost exemplars.
                        indexed.entries.removeAll { (_, entry) -> entry.first.mediaKey == source.key ||
                            (photo != null && entry.first.mediaKey == photo.uri) }
                        for ((face, result) in faces.zip(features)) indexed[face.id] = face to result.vector
                        prototypes.clear()
                        prototypes.putAll(indexed.values.groupBy { it.first.personId }.mapValues { (_, samples) -> samples.map { it.second } })
                        dao.deleteMetadata(retryKey(source))
                        if (faces.isNotEmpty()) dao.metadata(AppMetadataEntity(coverKey(source), source.signature))
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: CloudOperationException) { if (error.rateLimited) throw error else { skipped++; dao.metadata(AppMetadataEntity(retryKey(source), (System.currentTimeMillis() + 6 * 60 * 60 * 1000L).toString())) } }
                    catch (_: Exception) { skipped++; dao.metadata(AppMetadataEntity(retryKey(source), (System.currentTimeMillis() + 6 * 60 * 60 * 1000L).toString())) } // Partial/unreadable photos never erase the prior index.
                    done++
                    yield()
                }
            }
            report(PeopleProgress(account, chat, false, if (limited) "The 5,000-face index limit was reached. Some photos were not indexed; finished groups are kept." else "Up to date for this batch. New photos are checked automatically; cloud originals use only temporary verified cache copies.", done, candidates.size, skipped))
            candidates.size == 80 && !limited
        }
      } finally {
        val last = progress.value
        if (last.account == account && last.chat == chat && last.running)
            progress.value = last.copy(running = false, stage = "Analysis paused. Finished photos are kept; automatic checks will resume when allowed.")
      }
    }

    private fun renderCover(uri: String, face: FaceSampleEntity): ByteArray? {
        previewRenderer.render(uri, face.x, face.y, face.width, face.height)?.let { return it }
        // Some supported photo formats cannot be region-decoded on older Android releases.
        val fallback = decode(uri)
        return try { previewRenderer.render(uri, face.x, face.y, face.width, face.height, fallback) }
        finally { fallback.recycle() }
    }

    private data class AnalyzedFace(val box: FaceBox, val vector: FloatArray, val preview: ByteArray?)

    private suspend fun <T : Any> withSource(source: PeoplePhotoSource, account: Long, chat: Long, stillCurrent: () -> Boolean, ready: suspend (String) -> T): T {
        check(stillCurrent())
        val photo = source.device
        val cloud = source.cloud
        if (photo != null) {
            check(media.current(photo.uri) == photo) { "Photo changed." }
            if (cloud != null) {
                check(cloud.accountId == account && cloud.chatId == chat)
                check(media.sha256Fresh(photo) == cloud.sha256) { "Device photo differs from its cloud original." }
            }
            val result = ready(photo.uri)
            check(media.current(photo.uri) == photo && stillCurrent()) { "Photo or storage changed." }
            return result
        }
        val file = requireNotNull(cloud)
        check(file.accountId == account && file.chatId == chat)
        var result: T? = null
        vault.viewMedia(file, progress = {}, verifying = {}) { verified ->
            currentCoroutineContext().ensureActive(); check(stillCurrent())
            result = ready(android.net.Uri.fromFile(verified).toString())
        }
        check(stillCurrent())
        return requireNotNull(result)
    }

    private suspend fun saveCover(face: FaceSampleEntity, bytes: ByteArray) {
        try { previews.save(face, bytes) { dao.faceSample(face.accountId, face.chatId, face.id) != null } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* A preview failure never invalidates recognition or backup records. */ }
    }

    /** Opening People only uses local originals or an already verified cache lease; never downloads originals. */
    fun cover(face: FaceSampleEntity, deviceUri: String?): Flow<ByteArray?> = flow {
        val current = dao.faceSample(face.accountId, face.chatId, face.id)
        if (current == null) { emit(null); return@flow }
        if (previews.read(current) == null) previewWork.withPermit {
          if (previews.read(current) == null) {
            try {
                val scan = dao.faceScan(current.accountId, current.chatId, current.mediaKey)
                val cloud = dao.file(current.mediaKey)?.takeIf { it.accountId == current.accountId && it.chatId == current.chatId }
                val device = deviceUri?.let { media.current(it) }
                if (device != null && (current.mediaKey == device.uri || cloud != null)) {
                    val source = PeoplePhotoSource(device, cloud)
                    if (source.signature == scan?.signature) {
                        val rendered = withSource(source, current.accountId, current.chatId, { true }) { uri ->
                            listOfNotNull(renderCover(uri, current))
                        }
                        rendered.firstOrNull()?.let { saveCover(current, it) }
                    }
                } else if (cloud != null && PeoplePhotoSource(null, cloud).signature == scan?.signature) {
                    vault.cachedPeopleMedia(cloud) { file ->
                        renderCover(android.net.Uri.fromFile(file).toString(), current)?.let { saveCover(current, it) }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Existing low-resolution preview remains available while offline. */ }
          }
        }
        emitAll(previews.revision.map { previews.read(current) }.distinctUntilChanged())
    }.flowOn(Dispatchers.IO)

    private suspend fun analyze(engine: FaceEngine, uri: String): List<AnalyzedFace> {
        val bitmap = decode(uri)
        return try {
            val width = bitmap.width; val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val found = withContext(Dispatchers.Default) { engine.features(pixels, width, height) }
            found.map { (box, vector) ->
                val side = maxOf(box.width, box.height) * 1.25f
                val crop = box.copy(x = (box.x + box.width / 2 - side / 2) / width,
                    y = (box.y + box.height / 2 - side / 2) / height, width = side / width, height = side / height)
                AnalyzedFace(crop, vector, previewRenderer.render(uri, crop.x, crop.y, crop.width, crop.height, bitmap))
            }
        } finally { bitmap.recycle() }
    }

    private fun decode(uri: String): android.graphics.Bitmap {
        val source = uri.toUri()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(source)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Image cannot be read." }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
        val image = context.contentResolver.openInputStream(source)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888 })
        } ?: error("Image cannot be read.")
        val orientation = runCatching { context.contentResolver.openInputStream(source)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } }.getOrNull()
        val matrix = Matrix().apply {
            when (orientation) {
                2 -> setScale(-1f, 1f)
                3 -> setRotate(180f)
                4 -> setScale(1f, -1f)
                5 -> { setRotate(90f); postScale(-1f, 1f) }
                6 -> setRotate(90f)
                7 -> { setRotate(-90f); postScale(-1f, 1f) }
                8 -> setRotate(-90f)
            }
        }
        return try { android.graphics.Bitmap.createBitmap(image, 0, 0, image.width, image.height, matrix, true).also { if (it !== image) image.recycle() } }
        catch (error: Exception) { image.recycle(); throw error }
    }

    private fun reviewKey(account: Long, chat: Long) = "people_last_review_${account}_$chat"
    private data class Reconciliation(val review: PeopleReview? = null, val more: Boolean = false)

    suspend fun review(account: Long, chat: Long, visible: Set<String>): PeopleReview? =
        reconcile(account, chat, visible, true) { vault.provider.auth.value.accountId == account && vault.destination.value?.id == chat }.review

    /** Runs even when no new images need inference, so old duplicate groups also improve automatically. */
    suspend fun consolidate(account: Long, chat: Long, current: () -> Boolean): Boolean =
        reconcile(account, chat, null, false, current).more

    private suspend fun reconcile(account: Long, chat: Long, visible: Set<String>?, offerReview: Boolean, current: () -> Boolean): Reconciliation =
      gate.withLock { withContext(Dispatchers.Default) {
        var merged = 0
        val decoded = mutableMapOf<String, FloatArray>()
        while (current()) {
            currentCoroutineContext().ensureActive()
            val all = withContext(Dispatchers.IO) { dao.observeFaces(account, chat).first() }
            val people = withContext(Dispatchers.IO) { dao.observePeople(account, chat).first().associateBy { it.id } }
            val rejected = withContext(Dispatchers.IO) { dao.observeMetadataPrefix(rejectionPrefix(account, chat)).first()
                .map { it.key.removePrefix(rejectionPrefix(account, chat)) }.toSet() }
            val grouped = all.groupBy { it.personId }
            val groups = grouped.entries.filter { (_, faces) -> visible == null || faces.any { it.mediaKey in visible } }
                .sortedWith(compareByDescending<Map.Entry<String, List<FaceSampleEntity>>> { people[it.key]?.name?.isNotBlank() == true }
                    .thenByDescending { it.value.size }.thenBy { it.key }).take(200)
            val samples = groups.associate { (id, faces) -> id to faces.filter { visible == null || it.mediaKey in visible }.sortedByDescending { it.width * it.height }.take(4) }
            val evidence = groups.map { (id, _) -> FaceGroupEvidence(id, people[id]?.name.orEmpty(), samples.getValue(id).map { decoded.getOrPut(it.id) { cipher.decrypt(it.features) } }) }
            val cooccurring = all.groupBy { it.mediaKey }.values.flatMap { faces -> faces.flatMap { a ->
                faces.filter { it.personId != a.personId }.map { b -> PeoplePolicy.pair(a.personId, b.personId) }
            } }.toSet()
            val job = currentCoroutineContext()
            val decision = FaceGroupPolicy.decide(evidence, rejected + cooccurring) { job.ensureActive() }
            val automatic = decision.merge
            if (automatic != null) {
                if (!current() || !active(account, chat)) return@withContext Reconciliation()
                val a = people.getValue(automatic.a); val b = people.getValue(automatic.b)
                val target = PeoplePolicy.order(listOf(a, b), { it.name }, { grouped[it.id].orEmpty().map { face -> face.mediaKey }.distinct().size }, { it.id }).first()
                val source = if (target.id == a.id) b else a
                withContext(Dispatchers.IO) { database.withTransaction { mergeStored(account, chat, source.id, target.id) } }
                merged++
                if (merged == 12) return@withContext Reconciliation(more = true)
                yield()
                continue
            }
            if (!offerReview || !current()) return@withContext Reconciliation()
            val candidate = decision.review ?: return@withContext Reconciliation()
            val first = samples.getValue(candidate.a)[candidate.firstSample]
            val second = samples.getValue(candidate.b)[candidate.secondSample]
            // Review cards must show photos the user can currently open.
            if (visible != null && (first.mediaKey !in visible || second.mediaKey !in visible)) return@withContext Reconciliation()
            val last = withContext(Dispatchers.IO) { dao.metadata(reviewKey(account, chat))?.value?.toLongOrNull() }
            val now = System.currentTimeMillis()
            if (last != null && now - last < FaceGroupPolicy.REVIEW_INTERVAL_MS) return@withContext Reconciliation()
            withContext(Dispatchers.IO) { dao.metadata(AppMetadataEntity(reviewKey(account, chat), now.toString())) }
            return@withContext Reconciliation(PeopleReview(first, second))
        }
        Reconciliation()
      } }

    suspend fun reject(account: Long, chat: Long, a: String, b: String) = gate.withLock { withContext(Dispatchers.IO) {
        val ids = dao.observePeople(account, chat).first().map { it.id }.toSet()
        require(a != b && a in ids && b in ids)
        dao.metadata(AppMetadataEntity(rejectionPrefix(account, chat) + PeoplePolicy.pair(a, b), "1"))
    } }

    suspend fun rename(account: Long, chat: Long, id: String, name: String) = gate.withLock { withContext(Dispatchers.IO) {
        require(name.trim().length <= 80 && name.none(Char::isISOControl)) { "Use a name up to 80 characters." }
        dao.namePerson(account, chat, id, name.trim())
    } }
    suspend fun separate(account: Long, chat: Long, face: String) = gate.withLock { withContext(Dispatchers.IO) {
        database.withTransaction {
            val original = requireNotNull(dao.faceSample(account, chat, face))
            val person = PersonEntity(UUID.randomUUID().toString(), account, chat)
            dao.insertPeople(listOf(person)); dao.reassignFace(account, chat, face, person.id); dao.deleteEmptyPeople(account, chat)
            dao.metadata(AppMetadataEntity(rejectionPrefix(account, chat) + PeoplePolicy.pair(original.personId, person.id), "1"))
        }
    } }
    suspend fun merge(account: Long, chat: Long, source: String, target: String) = gate.withLock { withContext(Dispatchers.IO) {
        database.withTransaction { mergeStored(account, chat, source, target) }
    } }

    private suspend fun mergeStored(account: Long, chat: Long, source: String, target: String) {
        val people = dao.observePeople(account, chat).first()
        val ids = people.map { it.id }.toSet()
        require(source != target && source in ids && target in ids)
        val prefix = rejectionPrefix(account, chat)
        for (row in dao.observeMetadataPrefix(prefix).first()) {
            val pair = row.key.removePrefix(prefix).split(":")
            if (source in pair && pair.size == 2) {
                dao.deleteMetadata(row.key)
                val other = pair.first { it != source }
                if (other != target) dao.metadata(AppMetadataEntity(prefix + PeoplePolicy.pair(other, target), "1"))
            }
        }
        if (people.first { it.id == target }.name.isBlank())
            dao.namePerson(account, chat, target, people.first { it.id == source }.name)
        dao.reassignPerson(account, chat, source, target)
        dao.deleteEmptyPeople(account, chat)
    }
    suspend fun forget(account: Long, chat: Long) = gate.withLock { withContext(Dispatchers.IO) {
        database.withTransaction { dao.forgetPeople(account, chat); dao.metadata(AppMetadataEntity(setting(account, chat), "0")); dao.deleteMetadata(reviewKey(account, chat));
            for (prefix in listOf(rejectionPrefix(account, chat), retryPrefix(account, chat), coverPrefix(account, chat)))
                dao.observeMetadataPrefix(prefix).first().forEach { dao.deleteMetadata(it.key) }
        }
        previews.forget(account, chat)
    } }
}
