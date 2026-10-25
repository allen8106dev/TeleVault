package com.allen.televault.telegram.mapping

import com.allen.televault.domain.model.CloudFile
import com.allen.televault.domain.model.FileMetadata
import org.json.JSONObject

object TelegramMessageMapper {
    fun decode(message: JSONObject, accountId: Long): CloudFile? = runCatching {
        require(accountId > 0 && message.getLong("chat_id") != 0L && message.getLong("id") > 0)
        require(message.optJSONObject("sending_state") == null)
        val content = message.getJSONObject("content")
        require(content.getString("@type") == "messageDocument")
        val metadata = requireNotNull(FileMetadata.decode(content.optJSONObject("caption")?.optString("text").orEmpty()))
        val file = content.getJSONObject("document").getJSONObject("document")
        require(file.getLong("size") == metadata.size)
        CloudFile(metadata.id, accountId, message.getLong("chat_id"), message.getLong("id"), file.getInt("id"),
            metadata.name, metadata.mime, metadata.size, metadata.createdAt, message.getLong("date") * 1000L,
            metadata.sha256, metadata.folder, file.optJSONObject("local")?.takeIf { it.optBoolean("is_downloading_completed") }
                ?.optString("path")?.takeIf { it.isNotBlank() })
    }.getOrNull()
}
