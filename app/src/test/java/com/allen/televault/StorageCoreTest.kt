package com.allen.televault

import com.allen.televault.domain.model.*
import com.allen.televault.domain.repository.CloudStorageProvider
import com.allen.televault.domain.usecase.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class StorageCoreTest {
    private fun metadata() = FileMetadata(UUID.randomUUID().toString(), "Family holiday.jpg", "image/jpeg", 42, 1720000000000, "ab".repeat(32), "Family")
    private fun cloud() = CloudFile(UUID.randomUUID().toString(), 7, -100, 123, 1, "Photo.jpg", "image/jpeg", 42, 1, 2, "ab".repeat(32))

    @Test fun metadataRoundTripPreservesRecoveryFields() { val original = metadata(); assertEquals(original, FileMetadata.decode(original.encode())) }
    @Test fun unknownMetadataVersionIsNotTreatedAsBackedUp() { assertNull(FileMetadata.decode(metadata().encode().replace("\"v\":1", "\"v\":2"))) }
    @Test fun unmarkedMessagesAreIgnored() { assertNull(FileMetadata.decode("A normal Telegram document")) }
    @Test fun corruptMetadataIsIgnored() { assertNull(FileMetadata.decode(FileMetadata.PREFIX + "{broken}")) }
    @Test fun invalidHashesAreRejected() { assertNull(FileMetadata.decode(metadata().encode().replace("ab".repeat(32), "bad"))) }
    @Test fun pathTraversalNamesAreRejected() { assertThrows(IllegalArgumentException::class.java) { metadata().copy(name = "../secret").encode() } }
    @Test fun filenamesCanContainUnicodeAndQuotes() { val original = metadata().copy(name = "हॉलिडे \"2026\".jpg"); assertEquals(original, FileMetadata.decode(original.encode())) }
    @Test fun oversizeFilesAreRejected() { assertThrows(IllegalArgumentException::class.java) { metadata().copy(size = FileMetadata.MAX_FILE_SIZE + 1).encode() } }
    @Test fun zeroByteFilesAreRejected() { assertThrows(IllegalArgumentException::class.java) { metadata().copy(size = 0).encode() } }
    @Test fun uploadCannotSkipVerification() { assertFalse(TransferRules.permits(TransferState.UPLOADING, TransferState.COMPLETED)) }
    @Test fun downloadCannotSkipVerification() { assertFalse(TransferRules.permits(TransferState.DOWNLOADING, TransferState.COMPLETED)) }
    @Test fun successfulUploadLifecycleIsValid() {
        listOf(TransferState.QUEUED, TransferState.PREPARING, TransferState.UPLOADING, TransferState.VERIFYING, TransferState.COMPLETED)
            .zipWithNext().forEach { (from, to) -> TransferRules.requireTransition(from, to) }
    }
    @Test fun completedTransfersCannotRestart() { TransferState.entries.forEach { assertFalse(TransferRules.permits(TransferState.COMPLETED, it)) } }
    @Test fun failedTransfersRequireRequeue() { assertTrue(TransferRules.permits(TransferState.FAILED, TransferState.QUEUED)); assertFalse(TransferRules.permits(TransferState.FAILED, TransferState.UPLOADING)) }
    @Test fun allActiveStatesCanCancel() { listOf(TransferState.QUEUED, TransferState.PREPARING, TransferState.UPLOADING, TransferState.DOWNLOADING, TransferState.VERIFYING).forEach { assertTrue(TransferRules.permits(it, TransferState.CANCELLED)) } }
    @Test fun readyAuthIsOnlyMappedFromActualReadyState() { assertEquals(AuthStep.READY, AuthorizationMapper.step("authorizationStateReady")); assertEquals(AuthStep.CODE, AuthorizationMapper.step("authorizationStateWaitCode")); assertEquals(AuthStep.UNSUPPORTED, AuthorizationMapper.step("newUnknownAuthorizationState")) }
    @Test fun allSupportedAuthStepsAreMapped() {
        mapOf("WaitPhoneNumber" to AuthStep.PHONE, "WaitPassword" to AuthStep.PASSWORD, "WaitEmailCode" to AuthStep.EMAIL_CODE, "WaitEmailAddress" to AuthStep.EMAIL, "Closed" to AuthStep.CLOSED).forEach { (suffix, step) -> assertEquals(step, AuthorizationMapper.step("authorizationState$suffix")) }
    }
    @Test fun cloudIndexIsRecoveredWithoutAnyPreviousLocalRows() = runBlocking {
        val record = cloud(); val provider = FakeProvider(listOf(listOf(record)))
        val store = FakeIndex(); RebuildCloudIndex(provider, store).run(7, -100)
        assertEquals(listOf(record), store.records); assertTrue(store.finished)
    }
    @Test fun partialCloudScanNeverPrunesExistingIndex() = runBlocking {
        val provider = FakeProvider(listOf(listOf(cloud())), fail = true)
        val store = FakeIndex()
        try { RebuildCloudIndex(provider, store).run(7, -100); fail("Expected a network failure") } catch (_: java.io.IOException) { }
        assertFalse(store.finished); assertEquals(1, store.records.size)
    }
    @Test fun foreignAccountRecordsCannotEnterIndex() = runBlocking {
        val store = FakeIndex(); val provider = FakeProvider(listOf(listOf(cloud().copy(accountId = 99))))
        try { RebuildCloudIndex(provider, store).run(7, -100); fail("Expected scope rejection") } catch (_: IllegalArgumentException) { }
        assertTrue(store.records.isEmpty()); assertFalse(store.finished)
    }
    @Test fun foreignDestinationRecordsCannotEnterIndex() = runBlocking {
        val store = FakeIndex(); val provider = FakeProvider(listOf(listOf(cloud().copy(chatId = -999))))
        try { RebuildCloudIndex(provider, store).run(7, -100); fail("Expected scope rejection") } catch (_: IllegalArgumentException) { }
        assertFalse(store.finished)
    }
    @Test fun emptyCompletedScanCanPruneStaleRows() = runBlocking {
        val store = FakeIndex(); RebuildCloudIndex(FakeProvider(emptyList()), store).run(7, -100); assertTrue(store.finished)
    }
    @Test fun cancelledScanCannotFinalizeIndex() = runBlocking {
        val store = FakeIndex(); val provider = FakeProvider(emptyList(), cancel = true)
        try { RebuildCloudIndex(provider, store).run(7, -100); fail("Expected cancellation") } catch (_: kotlinx.coroutines.CancellationException) { }
        assertFalse(store.finished)
    }
    @Test fun cachedHashAloneDoesNotCountAsBackup() = runBlocking {
        val candidate = cloud()
        assertNull(FindVerifiedDuplicate(FakeProvider(emptyList())).run(7, -100, candidate.sha256!!, candidate))
    }
    @Test fun duplicateRequiresDurableRemoteMessageMatch() = runBlocking {
        val candidate = cloud()
        assertEquals(candidate, FindVerifiedDuplicate(FakeProvider(listOf(listOf(candidate)))).run(7, -100, candidate.sha256!!, candidate))
    }
    @Test fun sameHashFromAnotherAccountCannotCountAsDuplicate() = runBlocking {
        val candidate = cloud().copy(accountId = 8)
        assertNull(FindVerifiedDuplicate(FakeProvider(listOf(listOf(candidate)))).run(7, -100, candidate.sha256!!, candidate))
    }
    @Test fun sameHashFromAnotherChannelCannotCountAsDuplicate() = runBlocking {
        val candidate = cloud().copy(chatId = -999)
        assertNull(FindVerifiedDuplicate(FakeProvider(listOf(listOf(candidate)))).run(7, -100, candidate.sha256!!, candidate))
    }
    @Test fun sameHashOnDifferentMessageIsNotCandidateConfirmation() = runBlocking {
        val candidate = cloud()
        assertNull(FindVerifiedDuplicate(FakeProvider(listOf(listOf(candidate.copy(messageId = 456))))).run(7, -100, candidate.sha256!!, candidate))
    }
    @Test fun duplicateScanFailureIsNotSuccessfulBackup() = runBlocking {
        val candidate = cloud()
        try { FindVerifiedDuplicate(FakeProvider(listOf(listOf(candidate)), fail = true)).run(7, -100, candidate.sha256!!, candidate); fail("Expected scan failure") } catch (_: java.io.IOException) { }
    }

    private class FakeIndex : CloudIndexStore {
        val records = mutableListOf<CloudFile>(); var finished = false
        override suspend fun writePage(files: List<CloudFile>, generation: String) { assertTrue(generation.isNotBlank()); records.addAll(files) }
        override suspend fun finish(accountId: Long, chatId: Long, generation: String) { finished = true }
    }
    private class FakeProvider(val pages: List<List<CloudFile>>, val fail: Boolean = false, val cancel: Boolean = false) : CloudStorageProvider {
        override val auth = MutableStateFlow(AuthState(AuthStep.READY, accountId = 7))
        override fun start() = error("Not used")
        override suspend fun submit(value: String) = error("Not used")
        override suspend fun logout() = error("Not used")
        override suspend fun cancelLogin() = error("Not used")
        override suspend fun currentAccountId() = 7L
        override suspend fun discoverDestinations(): List<Destination> = error("Not used")
        override suspend fun verifyDestination(chatId: Long): Destination = error("Not used")
        override suspend fun createDestination(): Destination = error("Not used")
        override suspend fun upload(chatId: Long, file: File, metadata: FileMetadata, onProgress: suspend (Long) -> Unit, onPending: suspend (Long) -> Unit): CloudFile = error("Not used")
        override suspend fun download(file: CloudFile, onProgress: suspend (Long) -> Unit): File = error("Not used")
        override suspend fun scan(chatId: Long, onPage: suspend (List<CloudFile>) -> Unit) {
            pages.forEach { onPage(it) }
            if (fail) throw java.io.IOException("Network unavailable")
            if (cancel) throw kotlinx.coroutines.CancellationException("Cancelled")
        }
        override suspend fun delete(file: CloudFile) = error("Not used")
    }
}
