package com.allen.televault.data.local

/** Lightweight URI selection operations shared by the gallery and JVM regression tests. */
object GallerySelection {
    enum class State { NONE, PARTIAL, ALL }

    fun state(selected: Set<String>, dataset: Collection<String>): State {
        val count = dataset.count(selected::contains)
        return when {
            count == 0 -> State.NONE
            count == dataset.size -> State.ALL
            else -> State.PARTIAL
        }
    }

    fun toggle(selected: Set<String>, key: String): Set<String> =
        if (key in selected) selected - key else selected + key

    fun shouldExitAfterDeselect(selectedCount: Int): Boolean = selectedCount <= 1

    /** Toggles only keys in the requested dataset, preserving every selection outside it. */
    fun toggleGroup(selected: Set<String>, group: Collection<String>): Set<String> {
        if (group.isEmpty()) return selected
        return if (state(selected, group) == State.ALL) selected - group.toSet() else selected + group
    }

    fun retainExisting(selected: Set<String>, dataset: Set<String>): Set<String> = selected intersect dataset
}
