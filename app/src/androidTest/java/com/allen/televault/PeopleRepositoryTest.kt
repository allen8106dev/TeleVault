package com.allen.televault

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.allen.televault.data.local.*
import com.allen.televault.data.people.*
import com.allen.televault.data.preferences.VaultPreferences
import com.allen.televault.data.repository.VaultRepository
import com.allen.televault.domain.model.*
import com.allen.televault.domain.people.*
import com.allen.televault.domain.repository.CloudStorageProvider
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Uses real Room transactions and Android Keystore; no network or installed personal vault mutations. */
class PeopleRepositoryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: VaultDatabase
    private lateinit var repository: PeopleRepository
    private lateinit var vault: VaultRepository
    private val cipher = FaceFeatureCipher()
    private val account = 7L
    private val chat = -100L
    private fun vector(x: Float, y: Float) = FaceMath.normalized(FloatArray(128).apply { this[0] = x; this[1] = y })
    @Before fun setup() {
        assumeTrue(context.packageName.endsWith(".devicecheck"))
        db = Room.inMemoryDatabaseBuilder(context, VaultDatabase::class.java).build()
        val auth = MutableStateFlow(AuthState(AuthStep.READY, accountId = account))
        val provider = Proxy.newProxyInstance(CloudStorageProvider::class.java.classLoader, arrayOf(CloudStorageProvider::class.java)) { _, method, _ ->
            when (method.name) { "getAuth" -> auth; else -> error("Unexpected network call: ${method.name}") }
        } as CloudStorageProvider
        val media = DeviceMediaRepository(context)
        vault = VaultRepository(context, provider, db.dao(), VaultPreferences(context), media)
        vault.destination.value = Destination(chat, "Test only")
        repository = newRepository()
    }
    private fun newRepository() = PeopleRepository(context, db, DeviceMediaRepository(context), FaceModelStore(context), cipher,
        vault, FacePreviewStore(context, cipher), FacePreviewRenderer(context))
    @After fun close() { if (::db.isInitialized) db.close() }
    private suspend fun seed(id: String, media: String, vector: FloatArray, name: String = "", scope: Long = account): FaceSampleEntity {
        val face = FaceSampleEntity(UUID.randomUUID().toString(), scope, chat, id, media, cipher.encrypt(vector), 0f, 0f, .5f, .5f)
        db.dao().commitFaceScan(FaceScanEntity(scope, chat, media, "signature"), listOf(PersonEntity(id, scope, chat, name)), listOf(face))
        return face
    }
    @Test fun mergePreservesEveryLearnedAppearanceAndTheExistingName() = runBlocking {
        repeat(25) { seed("front", "front-$it", vector(1f, 0f), "Alice") }
        seed("side", "side-photo", vector(0f, 1f))
        repository.merge(account, chat, "front", "side")
        val people = db.dao().observePeople(account, chat).first()
        assertEquals("Alice", people.single().name)
        val learned = db.dao().observeFaces(account, chat).first()
        assertEquals(26, learned.size)
        assertTrue(learned.all { it.personId == "side" })
        val prototypes = learned.groupBy { it.personId }.mapValues { (_, faces) -> faces.map { cipher.decrypt(it.features) } }
        assertEquals("side", PeoplePolicy.match(vector(0f, 1f), prototypes, emptySet()))
        assertEquals("side", PeoplePolicy.match(vector(1f, 0f), prototypes, emptySet()))
        Unit
    }
    @Test fun noAnswerPersistsAndFollowsMergedIdentities() = runBlocking {
        seed("a", "photo-a", vector(1f, 0f))
        seed("b", "photo-b", vector(1f, .1f))
        seed("c", "photo-c", vector(1f, .2f))
        repository.reject(account, chat, "a", "c")
        repository.reject(account, chat, "b", "c")
        repository.merge(account, chat, "a", "b")
        assertNull(repository.review(account, chat, setOf("photo-a", "photo-b", "photo-c")))
        assertEquals(listOf("people_rejected_7_-100_b:c"), db.dao().observeMetadataPrefix("people_rejected_7_-100_").first().map { it.key })
        Unit
    }
    @Test fun uncertainReviewUsesOnlyVisibleScopedFacesAndRemembersNo() = runBlocking {
        seed("a", "visible-a", vector(1f, 0f))
        seed("b", "visible-b", vector(.52f, .8542f))
        seed("other", "other-account", vector(1f, 0f), scope = 8)
        val visible = setOf("visible-a", "visible-b", "other-account")
        val candidate = requireNotNull(repository.review(account, chat, visible))
        assertEquals(setOf("a", "b"), setOf(candidate.first.personId, candidate.second.personId))
        assertNull(repository.review(account, chat, setOf("visible-a", "other-account")))
        repository.reject(account, chat, "a", "b")
        assertNull(repository.review(account, chat, visible))
        Unit
    }
    @Test fun weakOldQuestionsAreRemovedWithoutLearningDifferent() = runBlocking {
        val a = seed("a", "one", plane(0))
        val b = seed("b", "two", plane(0, .42f, .9075f))
        db.dao().metadata(AppMetadataEntity("people_review_pending_7_-100", "${a.id}:${b.id}"))
        db.dao().metadata(AppMetadataEntity("people_review_pending_8_-100", "other-account"))
        assertNull(repository.review(account, chat, setOf("one", "two")))
        assertNull(db.dao().metadata("people_review_pending_7_-100"))
        assertEquals("other-account", db.dao().metadata("people_review_pending_8_-100")?.value)
        assertEquals(2, db.dao().observePeople(account, chat).first().size)
        assertTrue(db.dao().observeMetadataPrefix("people_rejected_7_-100_").first().isEmpty())
        Unit
    }

    @Test fun separatePhotoPoseOverlapMergesWhilePreservingNamesAndHardExclusions() = runBlocking {
        repository.configure(account, chat, false)
        fun feature(axis: Int, strength: Float, noise: Int) = FaceMath.normalized(FloatArray(128).apply {
            this[axis] = strength; this[noise] = kotlin.math.sqrt(1f - strength * strength)
        })
        seed("a", "a-front", plane(0), "Alice")
        seed("a", "a-side", plane(1), "Alice")
        seed("b", "b-front", feature(0, .84f, 2))
        seed("b", "b-side", feature(1, .71f, 3))
        seed("c", "c-front", feature(0, .73f, 4), "Bob")
        seed("c", "c-side", feature(1, .73f, 5), "Bob")
        // A saved Different answer must still win over the new corroboration path.
        repository.reject(account, chat, "a", "b")
        repository.consolidate(account, chat) { true }
        assertEquals(3, db.dao().observePeople(account, chat).first().size)
        db.dao().deleteMetadata("people_rejected_7_-100_a:b")
        repeat(4) { repository.consolidate(account, chat) { true } }
        val people = db.dao().observePeople(account, chat).first()
        assertEquals(setOf("Alice", "Bob"), people.map { it.name }.toSet())
        assertEquals(2, people.size)
        val faces = db.dao().observeFaces(account, chat).first()
        assertEquals(6, faces.size)
        assertEquals(4, faces.count { it.personId == people.single { it.name == "Alice" }.id })
        Unit
    }

    @Test fun existingClearDuplicatesConsolidateWithoutNeedingNewPhotosOrReview() = runBlocking {
        repository.configure(account, chat, false)
        seed("named", "one", vector(1f, 0f), "Alice")
        seed("duplicate", "two", vector(.99f, .01f))
        repeat(4) { repository.consolidate(account, chat) { true } }
        assertEquals("Alice", db.dao().observePeople(account, chat).first().single().name)
        assertEquals(2, db.dao().observeFaces(account, chat).first().size)
        assertNull(repository.review(account, chat, setOf("one", "two")))
        Unit
    }
    @Test fun pauseAndPreviousNoPreventAutomaticConsolidation() = runBlocking {
        repository.configure(account, chat, false)
        seed("a", "one", vector(1f, 0f))
        seed("b", "two", vector(.99f, .01f))
        repository.pause(account, chat, true)
        repository.consolidate(account, chat) { true }
        assertEquals(2, db.dao().observePeople(account, chat).first().size)
        repository.pause(account, chat, false)
        repository.reject(account, chat, "a", "b")
        repository.consolidate(account, chat) { true }
        assertEquals(2, db.dao().observePeople(account, chat).first().size)
        Unit
    }
    @Test fun anUnansweredReviewSurvivesRefreshAndCanBeDeferredWithoutLearningANegative() = runBlocking {
        seed("a", "one", vector(1f, 0f))
        seed("b", "two", vector(.52f, .8542f))
        val review = requireNotNull(repository.review(account, chat, setOf("one", "two")))
        assertEquals(review.first.id, repository.review(account, chat, setOf("one", "two"))?.first?.id)
        repository.deferReview(account, chat, review)
        assertNull(repository.review(account, chat, setOf("one", "two")))
        assertTrue(db.dao().observeMetadataPrefix("people_rejected_7_-100_").first().isEmpty())
        assertEquals(2, db.dao().observePeople(account, chat).first().size)
        Unit
    }

    private fun plane(axis: Int, x: Float = 1f, y: Float = 0f) = FaceMath.normalized(FloatArray(128).apply {
        this[axis] = x; this[axis + 1] = y
    })

    @Test fun savedGroupsMergeAndOfferQuestionsWhileAScanIsWaitingForModels() = runBlocking {
        repository.configure(account, chat, false)
        seed("clear-a", "clear-one", plane(0), "Alice")
        seed("clear-b", "clear-two", plane(0, .99f, .01f))
        seed("uncertain-a", "question-one", plane(2), "Question A")
        seed("uncertain-b", "question-two", plane(2, .52f, .8542f), "Question B")
        val preparing = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val scan = launch(Dispatchers.IO) {
            repository.scan(account, chat,
                listOf(PeoplePhotoSource(DevicePhoto("content://test/new-photo", "new.jpg", "image/jpeg", 1L), null)),
                stillCurrent = { true }, report = {
                    if (it.stage == "Preparing recognition models") {
                        preparing.complete(Unit)
                        check(release.await(20, TimeUnit.SECONDS))
                        // Stop before model preparation; this regression requires no model/network access.
                        throw CancellationException("Test scan released")
                    }
                })
        }
        try {
            withTimeout(10_000) {
                preparing.await()
                val question = requireNotNull(repository.review(account, chat,
                    setOf("clear-one", "clear-two", "question-one", "question-two")))
                assertEquals(setOf("uncertain-a", "uncertain-b"),
                    setOf(question.first.personId, question.second.personId))
                assertTrue(scan.isActive)
                val people = db.dao().observePeople(account, chat).first()
                assertEquals(3, people.size)
                assertEquals("Alice", people.single { it.id == "clear-a" }.name)
            }
        } finally {
            release.countDown()
            scan.cancelAndJoin()
        }
        Unit
    }

    @Test fun openingPeopleMergesClearDuplicatesEvenWithAnUnansweredQuestion() = runBlocking {
        repository.configure(account, chat, false)
        seed("uncertain-a", "question-a", plane(0), "Question A")
        seed("uncertain-b", "question-b", plane(0, .52f, .8542f), "Question B")
        val question = requireNotNull(repository.review(account, chat, setOf("question-a", "question-b")))
        seed("clear-a", "clear-one", plane(2), "Alice")
        seed("clear-b", "clear-two", plane(2, .99f, .01f))
        val visible = setOf("question-a", "question-b", "clear-one", "clear-two")
        val next = requireNotNull(repository.review(account, chat, visible))
        assertEquals(question.first.id, next.first.id)
        assertEquals(question.second.id, next.second.id)
        assertEquals(3, db.dao().observePeople(account, chat).first().size)
        assertEquals(2, db.dao().observeFaces(account, chat).first().count { it.personId == "clear-a" })
        Unit
    }

    @Test fun anOldPeakPhotoQuestionIsReplacedWithTheActuallyUncertainSamples() = runBlocking {
        repository.configure(account, chat, false)
        val firstPeak = seed("a", "same-a", plane(0))
        val secondPeak = seed("b", "same-b", plane(0))
        val firstUncertain = seed("a", "pose-a", plane(2))
        val secondUncertain = seed("b", "pose-b", plane(2, .42f, .9075f))
        db.dao().metadata(AppMetadataEntity("people_review_pending_7_-100", "${firstPeak.id}:${secondPeak.id}"))
        val offered = mutableListOf<PeopleReview>()
        val question = requireNotNull(repository.review(account, chat,
            setOf("same-a", "same-b", "pose-a", "pose-b"), onCandidate = { it?.let(offered::add) }))
        assertEquals(setOf(firstUncertain.id, secondUncertain.id), setOf(question.first.id, question.second.id))
        assertTrue(offered.isNotEmpty())
        assertTrue(offered.all { setOf(it.first.id, it.second.id) == setOf(firstUncertain.id, secondUncertain.id) })
        assertEquals(2, db.dao().observePeople(account, chat).first().size)
        repository.answerReview(account, chat, question, same = false)
        assertNull(repository.review(account, chat, setOf("same-a", "same-b", "pose-a", "pose-b")))
        Unit
    }

    @Test fun answersContinueThroughEveryQuestionAndRememberTheResults() = runBlocking {
        for (i in 0..2) {
            seed("pair-$i-a", "photo-$i-a", plane(i * 2))
            seed("pair-$i-b", "photo-$i-b", plane(i * 2, .52f, .8542f))
        }
        val visible = db.dao().observeFaces(account, chat).first().map { it.mediaKey }.toSet()
        val answered = mutableSetOf<String>()
        repeat(3) { index ->
            val question = requireNotNull(repository.review(account, chat, visible))
            assertTrue(answered.add(PeoplePolicy.pair(question.first.personId, question.second.personId)))
            repository.answerReview(account, chat, question, same = index == 0)
        }
        assertNull(repository.review(account, chat, visible))
        assertEquals(5, db.dao().observePeople(account, chat).first().size)
        assertEquals(2, db.dao().observeMetadataPrefix("people_rejected_7_-100_").first().size)
        Unit
    }

    @Test fun questionsReachBeyondThirtyTwoGroupsAndVisibleSubsetsTerminate() = runBlocking {
        repeat(40) { seed("early-%02d".format(it), "filler-$it", plane(it + 4)) }
        seed("z-a", "last-a", plane(0))
        seed("z-b", "last-b", plane(0, .52f, .8542f))
        seed("zz-hidden", "hidden", plane(80))
        val visible = db.dao().observeFaces(account, chat).first().map { it.mediaKey }.toSet() - "hidden"
        val question = kotlinx.coroutines.withTimeout(30_000) { requireNotNull(repository.review(account, chat, visible)) }
        assertEquals(setOf("z-a", "z-b"), setOf(question.first.personId, question.second.personId))
        val subset = kotlinx.coroutines.withTimeout(30_000) { repository.review(account, chat, setOf("last-a", "last-b")) }
        assertNotNull(subset)
        Unit
    }

    @Test fun skipDefersOnlyThatPairAcrossRecreationWithoutLearningAnAnswer() = runBlocking {
        repository.configure(account, chat, false)
        seed("a", "one", plane(0), "Question A")
        seed("b", "two", plane(0, .52f, .8542f), "Question B")
        seed("c", "three", plane(2), "Question C")
        seed("d", "four", plane(2, .52f, .8542f), "Question D")
        val visible = setOf("one", "two", "three", "four")
        val first = requireNotNull(repository.review(account, chat, visible))
        val pair = PeoplePolicy.pair(first.first.personId, first.second.personId)
        val before = System.currentTimeMillis()
        repository.skipReview(account, chat, first)
        val key = "people_deferred_7_-100_$pair"
        assertTrue(requireNotNull(db.dao().metadata(key)).value.toLong() >= before + FaceGroupPolicy.REVIEW_INTERVAL_MS)
        assertNull(db.dao().metadata("people_review_resume_7_-100"))
        assertNull(db.dao().metadata("people_review_pending_7_-100"))
        assertNull(db.dao().metadata("people_deferred_8_-100_$pair"))
        repository = newRepository()
        val next = requireNotNull(repository.review(account, chat, visible))
        assertNotEquals(pair, PeoplePolicy.pair(next.first.personId, next.second.personId))
        // A stale Skip must neither clear nor defer the newer question.
        repository.skipReview(account, chat, first)
        assertEquals("${next.first.id}:${next.second.id}", db.dao().metadata("people_review_pending_7_-100")?.value)
        repository.skipReview(account, chat, next)
        assertNull(repository.review(account, chat, visible))
        assertEquals(4, db.dao().observePeople(account, chat).first().size)
        assertEquals(4, db.dao().observeFaces(account, chat).first().size)
        assertTrue(db.dao().observeMetadataPrefix("people_rejected_7_-100_").first().isEmpty())
        db.dao().metadata(AppMetadataEntity(key, (System.currentTimeMillis() - 1).toString()))
        val returned = requireNotNull(repository.review(account, chat, visible))
        assertEquals(pair, PeoplePolicy.pair(returned.first.personId, returned.second.personId))
        Unit
    }

    @Test fun maybeLaterPausesTheWholeQueueButNotClearMergesAndExpiryRestoresQuestions() = runBlocking {
        repository.configure(account, chat, false)
        seed("a", "one", plane(0), "Question A")
        seed("b", "two", plane(0, .52f, .8542f), "Question B")
        seed("c", "three", plane(2), "Question C")
        seed("d", "four", plane(2, .52f, .8542f), "Question D")
        val first = requireNotNull(repository.review(account, chat, setOf("one", "two", "three", "four")))
        val before = System.currentTimeMillis()
        repository.deferReview(account, chat, first)
        val stored = requireNotNull(db.dao().metadata("people_review_resume_7_-100")).value.toLong()
        assertTrue(stored >= before + FaceGroupPolicy.REVIEW_INTERVAL_MS)
        assertTrue(repository.observe(account, chat).first().reviewResumeAt > before)
        seed("clear-a", "clear-one", plane(4))
        seed("clear-b", "clear-two", plane(4, .99f, .01f))
        val visible = db.dao().observeFaces(account, chat).first().map { it.mediaKey }.toSet()
        assertNull(repository.review(account, chat, visible))
        assertEquals(5, db.dao().observePeople(account, chat).first().size)
        assertTrue(db.dao().observeMetadataPrefix("people_rejected_7_-100_").first().isEmpty())
        assertNull(db.dao().metadata("people_review_resume_8_-100"))
        db.dao().metadata(AppMetadataEntity("people_review_resume_7_-100", (System.currentTimeMillis() - 1).toString()))
        assertNotNull(repository.review(account, chat, visible))
        repository.deferReview(account, chat, requireNotNull(repository.review(account, chat, visible)))
        repository.resumeReview(account, chat)
        assertNotNull(repository.review(account, chat, visible))
        Unit
    }

    @Test fun foregroundReviewHonorsTheAutomaticGroupingPause() = runBlocking {
        repository.configure(account, chat, false)
        seed("a", "one", plane(0))
        seed("b", "two", plane(0, .99f, .01f))
        repository.pause(account, chat, true)
        assertNotNull(repository.review(account, chat, setOf("one", "two")))
        assertEquals(2, db.dao().observePeople(account, chat).first().size)
        repository.pause(account, chat, false)
        assertNull(repository.review(account, chat, setOf("one", "two")))
        assertEquals(1, db.dao().observePeople(account, chat).first().size)
        Unit
    }

    @Test fun readyQuestionsCanBeAnsweredAfterIndependentPairsMergeTogether() = runBlocking {
        repository.configure(account, chat, false)
        seed("clear-a", "clear-a-photo", plane(0), "Alice")
        seed("clear-b", "clear-b-photo", plane(0, .99f, .01f))
        seed("clear-c", "clear-c-photo", plane(2))
        seed("clear-d", "clear-d-photo", plane(2, .99f, .01f))
        seed("question-a", "question-a-photo", plane(4), "Question A")
        seed("question-b", "question-b-photo", plane(4, .52f, .8542f), "Question B")
        val visible = db.dao().observeFaces(account, chat).first().map { it.mediaKey }.toSet()
        var offered: PeopleReview? = null
        var committedMerges = 0
        try {
            repository.review(account, chat, visible, onCandidate = { candidate ->
                if (candidate != null) {
                    offered = candidate
                    throw kotlinx.coroutines.CancellationException("User answers the ready question")
                }
            }, report = { committedMerges = it.mergedGroups })
            fail("A question should be published before the complete pass returns")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        assertNotNull(offered)
        assertEquals(2, committedMerges)
        assertEquals(4, db.dao().observePeople(account, chat).first().size)
        repository.answerReview(account, chat, requireNotNull(offered), same = false)
        assertNull(repository.review(account, chat, visible))
        assertEquals(4, db.dao().observePeople(account, chat).first().size)
        assertEquals(1, db.dao().observeMetadataPrefix("people_rejected_7_-100_").first().size)
        Unit
    }

    @Test fun questionsArePublishedBeforeLaterGroupWindowsComplete() = runBlocking {
        seed("a", "first-a", plane(0))
        seed("b", "first-b", plane(0, .52f, .8542f))
        repeat(40) { seed("z-%02d".format(it), "filler-$it", plane(it + 4)) }
        val visible = db.dao().observeFaces(account, chat).first().map { it.mediaKey }.toSet()
        var reports = 0
        var question: PeopleReview? = null
        try {
            repository.review(account, chat, visible, onCandidate = { candidate ->
                if (candidate != null) {
                    question = candidate
                    assertEquals(1, reports) // Just the first completed comparison window.
                    throw kotlinx.coroutines.CancellationException("Display the first ready question")
                }
            }, report = { if (it.checkedGroups > 0) reports++ })
            fail("The UI should receive the first question before all windows finish")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        assertNotNull(question)
        repository.answerReview(account, chat, requireNotNull(question), same = false)
        assertNull(repository.review(account, chat, visible))
        Unit
    }

    @Test fun aZeroFaceCheckpointPreventsOpeningTheImageOrPreparingModelsAgain() = runBlocking {
        repository.configure(account, chat, false)
        val photo = DevicePhoto("content://test/not-opened", "empty.jpg", "image/jpeg", 1, 100, 2)
        val source = PeoplePhotoSource(photo, null)
        db.dao().commitFaceScan(FaceScanEntity(account, chat, source.key, source.signature), emptyList(), emptyList())
        var reported = false
        assertFalse(repository.scan(account, chat, listOf(source), { true }) { reported = true })
        assertFalse(reported)
        assertEquals(source.signature, db.dao().faceScan(account, chat, source.key)?.signature)
        val stats = repository.scanStats(account, chat).first()
        assertEquals(1, stats.completed)
        assertEquals(1, stats.total)
        assertEquals(100, stats.percent)
        assertEquals(0, repository.scanStats(8, chat).first().total)
        Unit
    }

    @Test fun backgroundComparisonCommitsIndependentMergesAndPublishesProgress() = runBlocking {
        repository.configure(account, chat, false)
        seed("a", "a-photo", plane(0), "Alice")
        seed("b", "b-photo", plane(0, .999f, .001f))
        seed("c", "c-photo", plane(4), "Bob")
        seed("d", "d-photo", plane(4, .999f, .001f))
        repository.consolidate(account, chat) { true }
        assertEquals(2, db.dao().observePeople(account, chat).first().size)
        assertEquals(4, db.dao().observeFaces(account, chat).first().size)
        val progress = repository.matchProgress.value
        assertEquals(account, progress.account)
        assertEquals(chat, progress.chat)
        assertEquals(2, progress.mergedGroups)
        assertEquals(progress.indexGroups, progress.preparedGroups)
        assertEquals(progress.windowGroups, progress.scoredGroups)
        assertEquals(setOf("Alice", "Bob"), db.dao().observePeople(account, chat).first().map { it.name }.toSet())
        Unit
    }

    @Test fun comparisonProgressCountsCommittedWindowsAndReachesTheActualTotal() = runBlocking {
        repository.configure(account, chat, false)
        repeat(40) { seed("person-%02d".format(it), "photo-$it", plane(it * 2), "Person $it") }
        val visible = db.dao().observeFaces(account, chat).first().mapTo(hashSetOf()) { it.mediaKey }
        val reports = mutableListOf<PeopleMatchProgress>()
        assertNull(repository.review(account, chat, visible, report = { reports += it }))
        val measured = reports.filter { !it.waitingForAnalysis && it.totalGroups > 0 }
        assertEquals(0, measured.first().checkedGroups)
        assertTrue(measured.any { it.checkedGroups == 32 && it.totalGroups == 40 })
        assertEquals(40, measured.last().checkedGroups)
        assertEquals(40, measured.last().totalGroups)
        assertTrue(measured.all { it.checkedGroups in 0..it.totalGroups && it.pass == 1 })
        Unit
    }

    @Test fun cancelledReviewResumesItsCommittedWindowAfterRepositoryRecreation() = runBlocking {
        repository.configure(account, chat, false)
        repeat(40) { seed("person-%02d".format(it), "photo-$it", plane(it), "Person $it") }
        val visible = db.dao().observeFaces(account, chat).first().mapTo(hashSetOf()) { it.mediaKey }
        try {
            repository.review(account, chat, visible, report = {
                if (it.checkedGroups == 32) throw CancellationException("Connection or page interrupted")
            })
            fail("Expected interruption after the first committed window")
        } catch (_: CancellationException) { }
        repository = newRepository()
        val reports = mutableListOf<PeopleMatchProgress>()
        repository.review(account, chat, visible, report = { reports += it })
        assertEquals(32, reports.first { !it.waitingForAnalysis && it.totalGroups > 0 }.checkedGroups)
        assertEquals(40, reports.last().checkedGroups)
        assertEquals(1, reports.last().pass)
        assertNull(db.dao().metadata("people_comparison_8_-100_true"))
        Unit
    }

    @Test fun backgroundCheckpointSurvivesRecreationAndCompletedIndexIsNotRebuilt() = runBlocking {
        repository.configure(account, chat, false)
        repeat(40) { seed("person-%02d".format(it), "photo-$it", plane(it), "Person $it") }
        assertTrue(repository.consolidate(account, chat) { true })
        assertEquals(32, repository.matchProgress.value.checkedGroups)
        repository = newRepository()
        assertFalse(repository.consolidate(account, chat) { true })
        assertEquals(40, repository.matchProgress.value.checkedGroups)
        repository = newRepository()
        assertFalse(repository.consolidate(account, chat) { true })
        assertEquals(40, repository.matchProgress.value.checkedGroups)
        assertEquals(0, repository.matchProgress.value.indexGroups)
        assertEquals(1, repository.matchProgress.value.pass)
        repository.forget(account, chat)
        assertNull(db.dao().metadata("people_comparison_7_-100_false"))
        Unit
    }

    @Test fun newFacesBehindTheCursorAreRevisitedRatherThanMarkedFinishedWithoutComparison() = runBlocking {
        repository.configure(account, chat, false)
        repeat(40) { seed("person-%02d".format(it), "photo-$it", plane(it), "Person $it") }
        assertTrue(repository.consolidate(account, chat) { true })
        seed("a-new", "new-photo", plane(0))
        withTimeout(20_000) { while (repository.consolidate(account, chat) { true }) yield() }
        assertEquals(40, db.dao().observePeople(account, chat).first().size)
        assertEquals(41, db.dao().observeFaces(account, chat).first().size)
        assertEquals(1, repository.matchProgress.value.pass)
        assertEquals(1, repository.matchProgress.value.mergedGroups)
        repository = newRepository()
        assertFalse(repository.consolidate(account, chat) { true })
        assertEquals(1, repository.matchProgress.value.mergedGroups)
        Unit
    }

    @Test fun addingAnUnrelatedPhotoOnlyComparesAndPreparesItsOwnGroup() = runBlocking {
        repository.configure(account, chat, false)
        repeat(40) { seed("person-%02d".format(it), "photo-$it", plane(it), "Person $it") }
        withTimeout(20_000) { while (repository.consolidate(account, chat) { true }) yield() }
        seed("new", "new-photo", plane(80))
        assertFalse(repository.consolidate(account, chat) { true })
        val progress = repository.matchProgress.value
        assertEquals(1, progress.windowGroups)
        assertEquals(1, progress.indexGroups)
        assertEquals(1, progress.preparedGroups)
        assertEquals(41, progress.checkedGroups)
        assertEquals(41, db.dao().observePeople(account, chat).first().size)
        Unit
    }

    @Test fun removingACompetingFaceRevisitsNeighborsAndEnablesTheRemainingMerge() = runBlocking {
        repository.configure(account, chat, false)
        seed("a", "center", plane(0))
        seed("b", "left", plane(0, .6f, .8f))
        seed("c", "right", plane(0, .6f, -.8f))
        seed("unrelated", "other", plane(80), "Other")
        withTimeout(20_000) { while (repository.consolidate(account, chat) { true }) yield() }
        assertEquals(4, db.dao().observePeople(account, chat).first().size)
        db.dao().deletePhotoFaces(account, chat, "right")
        withTimeout(20_000) { while (repository.consolidate(account, chat) { true }) yield() }
        val faces = db.dao().observeFaces(account, chat).first()
        assertEquals(3, faces.size)
        assertEquals(1, faces.filter { it.mediaKey in setOf("center", "left") }.map { it.personId }.distinct().size)
        assertEquals(1, repository.matchProgress.value.mergedGroups)
        Unit
    }

    @Test fun consistentPoseDuplicatesMergeWithoutRequiringSameAnswersForEveryGroup() = runBlocking {
        repository.configure(account, chat, false)
        (1..3).forEach { index -> seed("pose-$index", "photo-$index", FaceMath.normalized(FloatArray(128).apply {
            this[0] = .8f; this[index] = .6f
        }), if (index == 1) "Alice" else "") }
        withTimeout(20_000) { while (repository.consolidate(account, chat) { true }) yield() }
        assertEquals("Alice", db.dao().observePeople(account, chat).first().single().name)
        assertEquals(3, db.dao().observeFaces(account, chat).first().size)
        assertEquals(2, repository.matchProgress.value.mergedGroups)
        Unit
    }

    @Test fun backgroundGroupingCanContinueBetweenForegroundWindows() = runBlocking {
        repository.configure(account, chat, false)
        repeat(40) { seed("person-%02d".format(it), "photo-$it", plane(it * 2), "Person $it") }
        val visible = db.dao().observeFaces(account, chat).first().mapTo(hashSetOf()) { it.mediaKey }
        val windowFinished = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val foreground = launch(Dispatchers.IO) {
            repository.review(account, chat, visible, report = {
                if (it.checkedGroups == 32) { windowFinished.complete(Unit); release.await() }
            })
        }
        try {
            withTimeout(10_000) {
                windowFinished.await()
                assertTrue(repository.consolidate(account, chat) { true })
                assertFalse(repository.consolidate(account, chat) { true })
                assertEquals(40, repository.matchProgress.value.checkedGroups)
            }
        } finally { release.complete(Unit); foreground.cancelAndJoin() }
        assertEquals(40, db.dao().observePeople(account, chat).first().size)
        Unit
    }

    @Test fun fragmentedIdentityLargerThan32GroupsConvergesWithoutLosingSamplesOrNames() = runBlocking {
        repository.configure(account, chat, false)
        repeat(48) { seed("duplicate-%02d".format(it), "photo-$it", vector(1f, .001f * it), if (it == 0) "Alice" else "") }
        withTimeout(20_000) { while (repository.consolidate(account, chat) { true }) yield() }
        assertEquals("Alice", db.dao().observePeople(account, chat).first().single().name)
        assertEquals(48, db.dao().observeFaces(account, chat).first().size)
        Unit
    }

    @Test fun localToCloudPromotionKeepsFaceIdsNamesAndFeaturesWithoutInference() = runBlocking {
        repository.configure(account, chat, false)
        val photo = DevicePhoto("content://test/already-scanned", "photo.jpg", "image/jpeg", 1, 100, 2)
        val face = seed("named", photo.uri, vector(1f, 0f), "Alice")
        db.dao().insertFaceScan(FaceScanEntity(account, chat, photo.uri, PeoplePhotoSource(photo, null).signature))
        val cloud = CloudFileEntity("7:-100:9", "id", account, chat, 9, 3, photo.name, photo.mimeType, photo.size, 1, 2, "a".repeat(64))
        val source = PeoplePhotoSource(photo, cloud)
        repository.promoteDeviceScan(account, chat, source)
        val after = db.dao().observeFaces(account, chat).first().single()
        assertEquals(face.id, after.id)
        assertArrayEquals(face.features, after.features)
        assertEquals(cloud.key, after.mediaKey)
        assertEquals("Alice", db.dao().observePeople(account, chat).first().single().name)
        assertNull(db.dao().faceScan(account, chat, photo.uri))
        assertEquals(source.signature, db.dao().faceScan(account, chat, cloud.key)?.signature)
        Unit
    }

    @Test fun aRenameFromAnOpenGroupFollowsItsBackgroundMergeAlias() = runBlocking {
        seed("old", "one", vector(1f, 0f))
        seed("kept", "two", vector(.99f, .01f))
        repository.merge(account, chat, "old", "kept")
        repository.rename(account, chat, "old", "Alice")
        assertEquals("Alice", db.dao().observePeople(account, chat).first().single().name)
        Unit
    }

    @Test fun consolidationEventuallyReachesGroupsBeyondTheOldPrefix() = runBlocking {
        repository.configure(account, chat, false)
        repeat(205) { i ->
            val random = kotlin.random.Random(i)
            seed("person-%04d".format(i), "photo-$i", FaceMath.normalized(FloatArray(128) { random.nextFloat() * 2 - 1 }), "Person $i")
        }
        seed("z-a", "last-a", vector(1f, 0f), "Alice")
        seed("z-b", "last-b", vector(.99f, .01f), "Alice")
        repeat(12) { repository.consolidate(account, chat) { true } }
        assertEquals(206, db.dao().observePeople(account, chat).first().size)
        assertEquals(2, db.dao().observeFaces(account, chat).first().count { it.personId in setOf("z-a", "z-b") })
        Unit
    }
    @Test fun cooccurringPeopleAreNeverSuggestedAsDuplicates() = runBlocking {
        val a = seed("a", "first", vector(1f, 0f))
        val b = seed("b", "second", vector(1f, .1f))
        db.dao().insertFaces(listOf(a.copy(id = UUID.randomUUID().toString(), mediaKey = "together"), b.copy(id = UUID.randomUUID().toString(), mediaKey = "together")))
        assertNull(repository.review(account, chat, setOf("first", "second", "together")))
        Unit
    }
    @Test fun consentPauseAndForgetStayScopedAndDisabledScanDoesNothing() = runBlocking {
        seed("a", "photo-a", vector(1f, 0f))
        seed("other", "other-account", vector(1f, 0f), scope = 8)
        var reported = false
        assertFalse(repository.scan(account, chat, emptyList(), { true }) { reported = true })
        assertFalse(reported)
        repository.configure(account, chat, true)
        assertTrue(repository.active(account, chat))
        assertTrue(repository.observe(account, chat).first().includeCloud)
        repository.pause(account, chat, true)
        assertFalse(repository.active(account, chat))
        repository.forget(account, chat)
        assertFalse(repository.observe(account, chat).first().enabled)
        assertTrue(db.dao().observeFaces(account, chat).first().isEmpty())
        assertEquals(1, db.dao().observeFaces(8, chat).first().size)
        Unit
    }
}
