package com.allen.televault

import com.allen.televault.domain.model.FileMetadata
import com.allen.televault.telegram.mapping.TelegramMessageMapper
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class TelegramMessageMapperTest {
    private fun message(): JSONObject {
        val metadata = FileMetadata(UUID.randomUUID().toString(), "Original.jpg", "image/jpeg", 42, 123, "ab".repeat(32))
        return JSONObject().put("id", 1048576).put("chat_id", -100).put("date", 1000)
            .put("sending_state", JSONObject.NULL).put("content", JSONObject().put("@type", "messageDocument")
                .put("caption", JSONObject().put("text", metadata.encode()))
                .put("document", JSONObject().put("document", JSONObject().put("id", 9).put("size", 42))))
    }
    @Test fun confirmedDocumentRetainsDurableReferences() {
        val file = TelegramMessageMapper.decode(message(), 7)!!
        assertEquals(-100L, file.chatId); assertEquals(1048576L, file.messageId); assertEquals(7L, file.accountId)
        assertEquals("Original.jpg", file.name); assertEquals(1_000_000L, file.uploadedAt)
    }
    @Test fun pendingUploadNeverBecomesCloudFile() { assertNull(TelegramMessageMapper.decode(message().put("sending_state", JSONObject().put("@type", "messageSendingStatePending")), 7)) }
    @Test fun temporaryMessageIdNeverBecomesDurableFile() { assertNull(TelegramMessageMapper.decode(message().put("id", -1), 7)) }
    @Test fun invalidMetadataDoesNotCrashRecovery() {
        val message = message(); message.getJSONObject("content").getJSONObject("caption").put("text", "Broken caption")
        assertNull(TelegramMessageMapper.decode(message, 7))
    }
    @Test fun sizeMismatchCannotBeConfirmed() {
        val message = message(); message.getJSONObject("content").getJSONObject("document").getJSONObject("document").put("size", 41)
        assertNull(TelegramMessageMapper.decode(message, 7))
    }
    @Test fun normalChatMessageIsNotAStoredFile() { assertNull(TelegramMessageMapper.decode(JSONObject().put("id", 1).put("chat_id", -100).put("content", JSONObject().put("@type", "messageText")), 7)) }
    @Test fun malformedResponseIsIgnoredSafely() { assertNull(TelegramMessageMapper.decode(JSONObject(), 7)) }
    @Test fun missingAccountCannotProduceCloudFile() { assertNull(TelegramMessageMapper.decode(message(), 0)) }
}
