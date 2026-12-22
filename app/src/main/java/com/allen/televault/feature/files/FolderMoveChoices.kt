package com.allen.televault.feature.files

import com.allen.televault.data.local.ManagedFolderEntity

internal data class FolderMoveChoice(val id: String, val path: String)

/** Builds the folder lookup once and keeps the existing depth limit for damaged/cyclic trees. */
internal fun folderMoveChoices(folders: List<ManagedFolderEntity>): List<FolderMoveChoice> {
    val byId = folders.associateBy { it.id }
    return folders.map { FolderMoveChoice(it.id, managedFolderPath(byId, it.id)) }
        .sortedBy { it.path }
}

internal fun managedFolderPath(byId: Map<String, ManagedFolderEntity>, id: String): String {
    val parts = mutableListOf<String>()
    var node = byId[id]
    var remaining = 32
    while (node != null && remaining-- > 0) {
        parts.add(node.name)
        node = node.parentId?.let(byId::get)
    }
    return parts.asReversed().joinToString("/")
}
