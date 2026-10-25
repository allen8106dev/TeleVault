package com.allen.televault.domain.model

import org.json.JSONObject
import java.util.UUID

/** Versioned captions make every document recoverable without the local database. */
data class FileMetadata(
    val id: String, val name: String, val mime: String, val size: Long,
    val createdAt: Long, val sha256: String, val folder: String = "", val version: Int = 1,
) {
    fun encode(): String {
        validate()
        return (PREFIX + JSONObject().put("v", version).put("id", id).put("name", name)
            .put("mime", mime).put("size", size).put("created", createdAt)
            .put("sha256", sha256).put("folder", folder).toString()).also { require(it.length <= 1024) { "File metadata exceeds Telegram's caption limit." } }
    }
    fun validate() {
        require(version == 1) { "Unsupported metadata version" }
        require(UUID.fromString(id).toString() == id) { "Invalid file identifier" }
        require(name !in setOf(".", "..")) { "Invalid filename" }
        require(name.isNotBlank() && name.length <= 180 && name.none { it == '/' || it == '\\' || it.isISOControl() }) { "Invalid filename" }
        require(mime.length in 3..128 && mime.contains('/') && mime.none(Char::isISOControl)) { "Invalid MIME type" }
        require(size in 1..MAX_FILE_SIZE && createdAt >= 0) { "Invalid file size or date" }
        require(sha256.matches(Regex("[a-f0-9]{64}"))) { "Invalid content hash" }
        require(folder.length <= 100 && folder.none(Char::isISOControl)) { "Invalid folder" }
    }
    companion object {
        const val PREFIX = "TeleVault/1\n"
        // Conservative default for regular Telegram accounts; never assume Premium limits.
        const val MAX_FILE_SIZE = 2_000_000_000L
        fun decode(caption: String): FileMetadata? = runCatching {
            require(caption.startsWith(PREFIX) && caption.length <= 1024)
            val json = JSONObject(caption.removePrefix(PREFIX))
            FileMetadata(json.getString("id"), json.getString("name"), json.getString("mime"),
                json.getLong("size"), json.getLong("created"), json.getString("sha256"),
                json.optString("folder"), json.getInt("v")).also { it.validate() }
        }.getOrNull()
    }
}
