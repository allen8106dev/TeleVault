package com.allen.televault.feature.files

import com.allen.televault.data.local.CloudFileEntity
import com.allen.televault.feature.home.resolvedMimeType

internal enum class FileKind(val label: String) {
    ALL("All types"), IMAGES("Images"), VIDEOS("Videos"), DOCUMENTS("Documents"), AUDIO("Audio");

    fun accepts(mime: String): Boolean = when (this) {
        ALL -> true
        IMAGES -> mime.startsWith("image/")
        VIDEOS -> mime.startsWith("video/")
        AUDIO -> mime.startsWith("audio/")
        DOCUMENTS -> !mime.startsWith("image/") && !mime.startsWith("video/") && !mime.startsWith("audio/")
    }
}

internal object FileBrowsing {
    fun visible(files: List<CloudFileEntity>, query: String, kind: FileKind, folderId: String?, path: String, sort: String, global: Boolean = false): List<CloudFileEntity> {
        val terms = query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
        return files.filter { file ->
            (kind == FileKind.ALL || kind.accepts(file.resolvedMimeType())) &&
                (if (terms.isEmpty() && !global) {
                    if (file.folderId != null) file.folderId == folderId else file.folder == path
                } else terms.all { "${file.name} ${file.folder}".contains(it, ignoreCase = true) })
        }.let { matching ->
            when (sort) {
                "Name" -> matching.sortedWith(compareBy<CloudFileEntity> { it.name.lowercase() }.thenBy { it.key })
                "Size" -> matching.sortedWith(compareByDescending<CloudFileEntity> { it.size }.thenBy { it.key })
                else -> matching.sortedWith(compareByDescending<CloudFileEntity> { it.uploadedAt }.thenBy { it.key })
            }
        }
    }
}
