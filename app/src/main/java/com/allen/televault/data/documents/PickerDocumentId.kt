package com.allen.televault.data.documents

/** Durable, scoped message references only; never paths, credentials, or transient Telegram file IDs. */
internal data class PickerDocumentId(val account: Long, val chat: Long, val kind: String, val message: Long = 0) {
    fun encode(): String = "tv1:$account:$chat:$kind:$message"

    companion object {
        fun parse(value: String): PickerDocumentId? {
            if (value.length > 128) return null
            val parts = value.split(':')
            if (parts.size != 5 || parts[0] != "tv1") return null
            val account = parts[1].toLongOrNull() ?: return null
            val chat = parts[2].toLongOrNull() ?: return null
            val message = parts[4].toLongOrNull() ?: return null
            val kind = parts[3]
            if (account <= 0 || chat == 0L || kind !in setOf("root", "photos", "files", "file")) return null
            if (kind == "file" && message <= 0 || kind != "file" && message != 0L) return null
            return PickerDocumentId(account, chat, kind, message).takeIf { it.encode() == value }
        }
    }
}
