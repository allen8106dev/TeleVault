package com.allen.televault.core.navigation

import androidx.compose.runtime.saveable.Saver

/** Keeps malformed or legacy nullable saved text from reaching String-based Compose fields. */
internal fun restoredNonNullText(value: Any?): String = value as? String ?: ""

internal val NonNullStringStateSaver: Saver<String, Any> = Saver(
    save = { value -> value },
    restore = { saved -> restoredNonNullText(saved) },
)
