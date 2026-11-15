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
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.lang.reflect.Proxy
import java.util.UUID

/** Uses real Room transactions and Android Keystore; no network or installed personal vault mutations. */
class PeopleRepositoryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: VaultDatabase
    private lateinit var repository: PeopleRepository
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
        val vault = VaultRepository(context, provider, db.dao(), VaultPreferences(context), media)
        vault.destination.value = Destination(chat, "Test only")
        repository = PeopleRepository(context, db, media, FaceModelStore(context), cipher, vault, FacePreviewStore(context, cipher), FacePreviewRenderer(context))
    }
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
        seed("b", "visible-b", vector(.4f, .9165f))
        seed("other", "other-account", vector(1f, 0f), scope = 8)
        val visible = setOf("visible-a", "visible-b", "other-account")
        val candidate = requireNotNull(repository.review(account, chat, visible))
        assertEquals(setOf("a", "b"), setOf(candidate.first.personId, candidate.second.personId))
        assertNull(repository.review(account, chat, setOf("visible-a", "other-account")))
        repository.reject(account, chat, "a", "b")
        assertNull(repository.review(account, chat, visible))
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
        seed("b", "two", vector(.42f, .9075f))
        val review = requireNotNull(repository.review(account, chat, setOf("one", "two")))
        assertEquals(review.first.id, repository.review(account, chat, setOf("one", "two"))?.first?.id)
        repository.deferReview(account, chat, review)
        assertNull(repository.review(account, chat, setOf("one", "two")))
        assertTrue(db.dao().observeMetadataPrefix("people_rejected_7_-100_").first().isEmpty())
        assertEquals(2, db.dao().observePeople(account, chat).first().size)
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
