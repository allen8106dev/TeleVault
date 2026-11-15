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
import com.allen.televault.core.common.InteractiveWorkBudget
import java.util.concurrent.Executors

data class PeopleSnapshot(val account: Long = 0, val chat: Long = 0, val enabled: Boolean = false,
    val people: List<PersonEntity> = emptyList(), val faces: List<FaceSampleEntity> = emptyList(), val paused: Boolean = false,
    val includeCloud: Boolean = false, val pendingReview: String? = null)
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
    private val gate = PeopleMutationGate()
    private val analysisGate = Mutex()
    private val analysisDispatcher: ExecutorCoroutineDispatcher = Executors.newSingleThreadExecutor { task ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "People-analysis")
    }.asCoroutineDispatcher()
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
        dao.observePeople(account, chat), dao.observeFaces(account, chat), dao.observePeopleSettings(account, chat, includeReview = true).distinctUntilChanged()
    ) { people, faces, settings ->
        withContext(Dispatchers.IO) {
            previews.prioritize(account, chat, faces.groupBy { it.personId }.values.map { samples -> samples.maxBy { it.width * it.height } })
        }
        PeopleSnapshot(account, chat, settings.any { it.key == setting(account, chat) && it.value == "1" }, people, faces, settings.any { it.key == pausedKey(account, chat) && it.value == "1" }, settings.any { it.key == cloudKey(account, chat) && it.value == "1" }, settings.firstOrNull { it.key == reviewKey(account, chat) }?.value)
    }

    suspend fun scan(account: Long, chat: Long, sources: List<PeoplePhotoSource>, stillCurrent: () -> Boolean,
        report: (PeopleProgress) -> Unit = { progress.value = it }): Boolean = analysisGate.withLock {
      try {
        withContext(Dispatchers.IO) {
            require(account != 0L && chat != 0L && stillCurrent())
            if (!active(account, chat)) return@withContext false
            val scans = dao.faceScans(account, chat).associate { it.mediaKey to it.signature }
            val retry = dao.observeMetadataPrefix(retryPrefix(account, chat)).first().associate { it.key to (it.value.toLongOrNull() ?: 0L) }
            fun retryKey(source: PeoplePhotoSource) = retryPrefix(account, chat) + java.security.MessageDigest.getInstance("SHA-256")
                .digest((source.key + source.signature).toByteArray()).joinToString("") { "%02x".format(it) }
            // Checkpoints include zero-face images. Cover eviction never schedules recognition again.
            val batch = PeopleScanPlanner.next(sources, scans, { (retry[retryKey(it)] ?: 0L) <= System.currentTimeMillis() })
            val candidates = batch.sources
            if (candidates.isEmpty()) return@withContext false
            report(PeopleProgress(account, chat, true, "Preparing recognition models", total = batch.pending))
            val (detector, recognizer) = models.prepare { bytes, total ->
                report(PeopleProgress(account, chat, true, "Downloading verified models: ${bytes * 100 / total}%", total = batch.pending))
            }
            val decoded = mutableMapOf<String, FloatArray>()
            var done = 0; var skipped = 0
            withContext(analysisDispatcher) {
              FaceEngine(detector, recognizer).use { engine ->
                for (source in candidates) {
                    InteractiveWorkBudget.shared.awaitIdle()
                    currentCoroutineContext().ensureActive()
                    check(stillCurrent() && active(account, chat)) { "People analysis paused or storage changed." }
                    report(PeopleProgress(account, chat, true, "Finding people in new photos", done, batch.pending, skipped))
                    if (source.device == null) {
                        if (dao.metadata(cloudKey(account, chat))?.value != "1") return@withContext
                        if (dao.orphanCandidates(account).isNotEmpty()) return@withContext
                        vault.requirePeopleCloudAccess(account, chat)
                    }
                    try {
                        // Identical cloud bytes and a local-to-cloud promotion reuse encrypted features,
                        // including an empty scan. No image inference is repeated for those identities.
                        if (reuseCloudScan(account, chat, source, stillCurrent)) { done++; continue }
                        val features = withSource(source, account, chat, stillCurrent) { uri -> analyze(engine, uri) }
                        var saved: List<FaceSampleEntity>? = null
                        while (saved == null) {
                            InteractiveWorkBudget.shared.awaitIdle()
                            currentCoroutineContext().ensureActive()
                            val version = gate.version()
                            val live = dao.observeFaces(account, chat).first()
                            val liveIds = live.mapTo(hashSetOf()) { it.id }
                            decoded.keys.retainAll(liveIds)
                            val matching = live.groupBy { it.personId }.mapValues { (_, samples) ->
                                samples.map { decoded.getOrPut(it.id) { cipher.decrypt(it.features) } }
                            }.toMutableMap()
                            val used = mutableSetOf<String>()
                            val persons = mutableListOf<PersonEntity>()
                            val faces = features.map { result ->
                                val id = PeoplePolicy.match(result.vector, matching, used) ?: UUID.randomUUID().toString()
                                used += id
                                persons += PersonEntity(id, account, chat)
                                matching[id] = matching[id].orEmpty() + listOf(result.vector)
                                FaceSampleEntity(UUID.randomUUID().toString(), account, chat, id, source.key,
                                    cipher.encrypt(result.vector), result.box.x, result.box.y, result.box.width, result.box.height)
                            }
                            if (gate.commit(version) {
                                check(stillCurrent() && active(account, chat))
                                dao.commitFaceScan(FaceScanEntity(account, chat, source.key, source.signature), persons.distinctBy { it.id }, faces,
                                    source.device?.uri?.takeIf { it != source.key })
                            }) saved = faces else yield()
                        }
                        for ((face, result) in saved.zip(features)) result.preview?.let { saveCover(face, it) }
                        dao.deleteMetadata(retryKey(source))
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: CloudOperationException) {
                        if (!stillCurrent() || !active(account, chat)) throw CancellationException("People analysis scope changed.")
                        if (error.rateLimited) throw error
                        skipped++; dao.metadata(AppMetadataEntity(retryKey(source), (System.currentTimeMillis() + 6 * 60 * 60 * 1000L).toString()))
                    } catch (_: Exception) {
                        if (!stillCurrent() || !active(account, chat)) throw CancellationException("People analysis scope changed.")
                        skipped++; dao.metadata(AppMetadataEntity(retryKey(source), (System.currentTimeMillis() + 6 * 60 * 60 * 1000L).toString()))
                    }
                    done++
                    yield()
                }
              }
            }
            report(PeopleProgress(account, chat, false, "Finished this batch. New photos are checked automatically.", done, batch.pending, skipped))
            batch.continueAfter(done)
        }
      } finally {
        val last = progress.value
        if (last.account == account && last.chat == chat && last.running)
            progress.value = last.copy(running = false, stage = "Finished photos are kept. Automatic analysis will continue when allowed.")
      }
    }

    /** Called only with exact completed-upload/source-version evidence from the scheduler. */
    suspend fun promoteDeviceScan(account: Long, chat: Long, source: PeoplePhotoSource): Unit = gate.withLock {
        withContext(Dispatchers.IO) {
            val device = source.device ?: return@withContext
            val cloud = source.cloud ?: return@withContext
            if (cloud.accountId != account || cloud.chatId != chat) return@withContext
            if (vault.provider.auth.value.accountId != account || vault.destination.value?.id != chat) return@withContext
            database.withTransaction {
                if (!active(account, chat) || dao.faceScan(account, chat, source.key) != null) return@withTransaction
                val old = dao.faceScan(account, chat, device.uri) ?: return@withTransaction
                if (old.signature != PeoplePhotoSource(device, null).signature) return@withTransaction
                val faces = dao.observeFaces(account, chat).first().filter { it.mediaKey == device.uri }
                val people = dao.observePeople(account, chat).first().filter { person -> faces.any { it.personId == person.id } }
                dao.deletePhotoFaces(account, chat, device.uri)
                dao.commitFaceScan(FaceScanEntity(account, chat, source.key, source.signature), people,
                    faces.map { it.copy(mediaKey = source.key) }, device.uri)
            }
        }
    }

    private suspend fun reuseCloudScan(account: Long, chat: Long, source: PeoplePhotoSource, current: () -> Boolean): Boolean {
        if (source.cloud == null) return false
        if (dao.faceScanWithSignature(account, chat, source.signature) == null) return false
        return gate.withLock { withContext(Dispatchers.IO) {
            if (!current() || !active(account, chat)) return@withContext false
            val prior = dao.faceScanWithSignature(account, chat, source.signature) ?: return@withContext false
            if (prior.mediaKey == source.key) return@withContext true
            database.withTransaction {
                val faces = dao.observeFaces(account, chat).first().filter { it.mediaKey == prior.mediaKey }
                val people = dao.observePeople(account, chat).first().filter { person -> faces.any { it.personId == person.id } }
                dao.commitFaceScan(FaceScanEntity(account, chat, source.key, source.signature), people,
                    faces.map { it.copy(id = UUID.randomUUID().toString(), mediaKey = source.key) }, source.device?.uri?.takeIf { it != source.key })
            }
            true
        } }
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
        // A face ID's crop is immutable. Stop watching unrelated cover writes once it exists.
        emit(previews.revision.map { previews.read(current) }.first { it != null })
    }.flowOn(Dispatchers.IO)

    private suspend fun analyze(engine: FaceEngine, uri: String): List<AnalyzedFace> {
        val bitmap = decode(uri)
        return try {
            val width = bitmap.width; val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            InteractiveWorkBudget.shared.awaitIdle()
            val found = withContext(analysisDispatcher) { engine.features(pixels, width, height) }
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

    private fun reviewKey(account: Long, chat: Long) = "people_review_pending_${account}_$chat"
    private fun cursorKey(account: Long, chat: Long) = "people_group_cursor_${account}_$chat"
    private fun aliasPrefix(account: Long, chat: Long) = "people_alias_${account}_${chat}_"
    private fun deferredPrefix(account: Long, chat: Long) = "people_deferred_${account}_${chat}_"

    suspend fun review(account: Long, chat: Long, visible: Set<String>): PeopleReview? = withContext(Dispatchers.IO) {
        suspend fun pending(): PeopleReview? {
            val ids = dao.metadata(reviewKey(account, chat))?.value?.split(":") ?: return null
            if (ids.size != 2) return null
            val first = dao.faceSample(account, chat, ids[0]) ?: return null
            val second = dao.faceSample(account, chat, ids[1]) ?: return null
            if (first.personId == second.personId || first.mediaKey !in visible || second.mediaKey !in visible ||
                dao.metadata(rejectionPrefix(account, chat) + PeoplePolicy.pair(first.personId, second.personId)) != null ||
                (dao.metadata(deferredPrefix(account, chat) + PeoplePolicy.pair(first.personId, second.personId))?.value?.toLongOrNull() ?: 0L) > System.currentTimeMillis()) return null
            return PeopleReview(first, second)
        }
        pending()?.let { return@withContext it }
        // This is a read-only comparison of stored features, never inference or a cloud download.
        reconcile(account, chat, visible, offerReview = true) {
            vault.provider.auth.value.accountId == account && vault.destination.value?.id == chat
        }
        pending()
    }

    /** Independent of new-photo inference; a durable cursor covers every group, not a fixed prefix. */
    suspend fun consolidate(account: Long, chat: Long, current: () -> Boolean): Boolean = analysisGate.withLock {
        reconcile(account, chat, null, offerReview = false, current)
    }

    private suspend fun reconcile(account: Long, chat: Long, visible: Set<String>?, offerReview: Boolean, current: () -> Boolean): Boolean =
      withContext(analysisDispatcher) {
        InteractiveWorkBudget.shared.awaitIdle()
        if (!current() || (!offerReview && !active(account, chat))) return@withContext false
        val version = gate.version()
        val hidden = dao.binnedMedia(account).flatMap { listOfNotNull(it.mediaKey, it.deviceUri, it.cloudKey) }.toSet()
        val all = dao.observeFaces(account, chat).first().filter { it.mediaKey !in hidden }
        val people = dao.observePeople(account, chat).first().associateBy { it.id }
        val rejected = dao.observeMetadataPrefix(rejectionPrefix(account, chat)).first()
            .map { it.key.removePrefix(rejectionPrefix(account, chat)) }.toSet()
        val grouped = all.groupBy { it.personId }.filterKeys { it in people }
        val ids = grouped.keys.sorted()
        if (ids.isEmpty()) return@withContext false
        val cursor = if (offerReview) "" else dao.metadata(cursorKey(account, chat))?.value.orEmpty()
        val anchors = PeoplePolicy.groupWindow(if (visible == null) ids else ids.filter { id -> grouped.getValue(id).any { it.mediaKey in visible } }, cursor)
        val samples = mutableMapOf<String, List<FaceSampleEntity>>()
        val evidence = grouped.map { (id, faces) ->
            InteractiveWorkBudget.shared.awaitIdle()
            currentCoroutineContext().ensureActive()
            val available = if (visible != null && faces.any { it.mediaKey in visible }) faces.filter { it.mediaKey in visible } else faces
            val ordered = available.sortedWith(compareByDescending<FaceSampleEntity> { it.width * it.height }.thenBy { it.id })
            val vectors = ordered.map { cipher.decrypt(it.features) }
            val chosen = PeoplePolicy.diverseSamples(vectors)
            samples[id] = chosen.map { ordered[it] }
            FaceGroupEvidence(id, people.getValue(id).name, chosen.map { vectors[it] })
        }
        val cooccurring = all.groupBy { it.mediaKey }.values.flatMap { faces -> faces.flatMap { a ->
            faces.filter { it.personId != a.personId }.map { b -> PeoplePolicy.pair(a.personId, b.personId) }
        } }.toSet()
        val job = currentCoroutineContext()
        val deferred = dao.observeMetadataPrefix(deferredPrefix(account, chat)).first()
            .filter { (it.value.toLongOrNull() ?: 0L) > System.currentTimeMillis() }
            .mapTo(hashSetOf()) { it.key.removePrefix(deferredPrefix(account, chat)) }
        val decision = FaceGroupPolicy.decide(evidence, rejected + cooccurring, anchors.toSet(), deferred) { job.ensureActive() }
        InteractiveWorkBudget.shared.awaitIdle()
        if (!current()) return@withContext false
        val automatic = decision.merge
        if (automatic != null && !offerReview) {
            val a = people.getValue(automatic.a); val b = people.getValue(automatic.b)
            val target = PeoplePolicy.order(listOf(a, b), { it.name }, { grouped[it.id].orEmpty().map { face -> face.mediaKey }.distinct().size }, { it.id }).first()
            val source = if (target.id == a.id) b else a
            gate.commit(version) {
                check(current() && active(account, chat))
                database.withTransaction { mergeStored(account, chat, source.id, target.id) }
            }
            return@withContext true
        }
        val candidate = decision.review
        if (offerReview && candidate == null) return@withContext false
        val first = candidate?.let { samples.getValue(it.a)[it.firstSample] }
        val second = candidate?.let { samples.getValue(it.b)[it.secondSample] }
        val more = anchors.lastOrNull() != ids.lastOrNull()
        val committed = gate.check(version) {
            if (!current() || (!offerReview && !active(account, chat))) return@check
            database.withTransaction {
                if (!offerReview) dao.metadata(AppMetadataEntity(cursorKey(account, chat), if (more) anchors.last() else ""))
                if (first != null && second != null && (visible == null || (first.mediaKey in visible && second.mediaKey in visible))) {
                    val old = dao.metadata(reviewKey(account, chat))?.value?.split(":").orEmpty()
                    val a = old.getOrNull(0)?.let { dao.faceSample(account, chat, it) }
                    val b = old.getOrNull(1)?.let { dao.faceSample(account, chat, it) }
                    val oldPair = if (a != null && b != null) PeoplePolicy.pair(a.personId, b.personId) else null
                    if (a == null || b == null || a.personId == b.personId || oldPair in rejected || oldPair in cooccurring || oldPair in deferred ||
                        (visible != null && (a.mediaKey !in visible || b.mediaKey !in visible)))
                        dao.metadata(AppMetadataEntity(reviewKey(account, chat), "${first.id}:${second.id}"))
                }
            }
        }
        !committed || (!offerReview && more)
      }

    suspend fun answerReview(account: Long, chat: Long, review: PeopleReview, same: Boolean) = gate.withLock {
        withContext(Dispatchers.IO) { database.withTransaction {
            val first = dao.faceSample(account, chat, review.first.id)
            val second = dao.faceSample(account, chat, review.second.id)
            if (first != null && second != null && first.personId != second.personId) {
                if (same) mergeStored(account, chat, second.personId, first.personId)
                else dao.metadata(AppMetadataEntity(rejectionPrefix(account, chat) + PeoplePolicy.pair(first.personId, second.personId), "1"))
            }
            if (dao.metadata(reviewKey(account, chat))?.value == "${review.first.id}:${review.second.id}") dao.deleteMetadata(reviewKey(account, chat))
        } }
    }

    suspend fun deferReview(account: Long, chat: Long, review: PeopleReview) = gate.withLock {
        withContext(Dispatchers.IO) { database.withTransaction {
            val a = dao.faceSample(account, chat, review.first.id); val b = dao.faceSample(account, chat, review.second.id)
            if (a != null && b != null && a.personId != b.personId)
                dao.metadata(AppMetadataEntity(deferredPrefix(account, chat) + PeoplePolicy.pair(a.personId, b.personId),
                    (System.currentTimeMillis() + FaceGroupPolicy.REVIEW_INTERVAL_MS).toString()))
            dao.deleteMetadata(reviewKey(account, chat))
        } }
    }

    suspend fun reject(account: Long, chat: Long, a: String, b: String) = gate.withLock { withContext(Dispatchers.IO) {
        val ids = dao.observePeople(account, chat).first().map { it.id }.toSet()
        require(a != b && a in ids && b in ids)
        dao.metadata(AppMetadataEntity(rejectionPrefix(account, chat) + PeoplePolicy.pair(a, b), "1"))
    } }

    suspend fun rename(account: Long, chat: Long, id: String, name: String) = gate.withLock { withContext(Dispatchers.IO) {
        require(name.trim().length <= 80 && name.none(Char::isISOControl)) { "Use a name up to 80 characters." }
        dao.namePerson(account, chat, resolvePerson(account, chat, id), name.trim())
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
        database.withTransaction {
            val from = resolvePerson(account, chat, source); val to = resolvePerson(account, chat, target)
            if (from != to) mergeStored(account, chat, from, to)
        }
    } }

    private suspend fun resolvePerson(account: Long, chat: Long, id: String): String {
        var current = id
        val visited = mutableSetOf<String>()
        while (visited.add(current)) {
            current = dao.metadata(aliasPrefix(account, chat) + current)?.value ?: break
        }
        require(dao.observePeople(account, chat).first().any { it.id == current }) { "This group changed. Reopen People and try again." }
        return current
    }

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
        dao.metadata(AppMetadataEntity(aliasPrefix(account, chat) + source, target))
        dao.deleteEmptyPeople(account, chat)
    }
    suspend fun forget(account: Long, chat: Long) = gate.withLock { withContext(Dispatchers.IO) {
        database.withTransaction { dao.forgetPeople(account, chat); dao.metadata(AppMetadataEntity(setting(account, chat), "0")); dao.deleteMetadata(reviewKey(account, chat));
            dao.deleteMetadata(cursorKey(account, chat)); dao.deleteMetadata("people_last_review_${account}_$chat")
            for (prefix in listOf(rejectionPrefix(account, chat), retryPrefix(account, chat), coverPrefix(account, chat), aliasPrefix(account, chat), deferredPrefix(account, chat)))
                dao.observeMetadataPrefix(prefix).first().forEach { dao.deleteMetadata(it.key) }
        }
        previews.forget(account, chat)
    } }
}
