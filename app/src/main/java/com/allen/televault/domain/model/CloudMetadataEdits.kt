package com.allen.televault.domain.model

object CloudMetadataEdits {
    fun requireSameContent(expected: CloudFile, actual: CloudFile) {
        require(expected.accountId == actual.accountId && expected.chatId == actual.chatId && expected.messageId == actual.messageId &&
            expected.id == actual.id && expected.sha256 != null && expected.sha256 == actual.sha256 && expected.size == actual.size &&
            expected.mimeType == actual.mimeType && expected.createdAt == actual.createdAt) { "Cloud file changed. Rebuild your index before changing this file." }
    }
    fun caption(current: CloudFile, name: String = current.name, folder: String = current.folder): String =
        FileMetadata(current.id, name.trim(), current.mimeType, current.size, current.createdAt, requireNotNull(current.sha256), folder).encode()
}
