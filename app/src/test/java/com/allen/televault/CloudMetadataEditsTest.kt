package com.allen.televault

import com.allen.televault.domain.model.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class CloudMetadataEditsTest {
    private val original = CloudFile(UUID.randomUUID().toString(),7,-100,123,1,"Old.jpg","image/jpeg",42,100,200,"ab".repeat(32),"Trips")
    @Test fun renameSurvivesCaptionRecoveryWithoutChangingContentOrFolder() {
        val renamed = requireNotNull(FileMetadata.decode(CloudMetadataEdits.caption(original," New.jpg ")))
        assertEquals("New.jpg",renamed.name); assertEquals(original.id,renamed.id)
        assertEquals(original.sha256,renamed.sha256); assertEquals(original.folder,renamed.folder)
        assertEquals(original.size,renamed.size); assertEquals(original.mimeType,renamed.mime)
        assertEquals(original.createdAt,renamed.createdAt)
    }
    @Test fun immutableIdentityRejectsScopeAndContentChanges() {
        listOf(original.copy(accountId=8),original.copy(chatId=-200),original.copy(messageId=124),original.copy(id=UUID.randomUUID().toString()),
            original.copy(sha256="cd".repeat(32)),original.copy(size=43),original.copy(mimeType="image/png"),original.copy(createdAt=101)).forEach {
            assertThrows(IllegalArgumentException::class.java) { CloudMetadataEdits.requireSameContent(original,it) }
        }
        CloudMetadataEdits.requireSameContent(original,original.copy(telegramFileId=99,name="New.jpg",folder="Other"))
    }
    @Test fun invalidNamesNeverProduceAReplacementCaption() {
        listOf("", "..", "../file.jpg", "folder\\file.jpg", "a\n.jpg", "a".repeat(181)).forEach {
            assertThrows(IllegalArgumentException::class.java) { CloudMetadataEdits.caption(original,it) }
        }
    }
}
