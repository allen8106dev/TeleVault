package com.allen.televault.data.people

import com.allen.televault.data.local.FaceSampleEntity

/** Room reconstructs feature arrays on every query; array identity is not a visible change. */
internal fun sameFaceSamples(before: List<FaceSampleEntity>, after: List<FaceSampleEntity>): Boolean =
    before === after || before.size == after.size && before.indices.all { index ->
        val a = before[index]
        val b = after[index]
        a.id == b.id && a.accountId == b.accountId && a.chatId == b.chatId && a.personId == b.personId &&
            a.mediaKey == b.mediaKey && a.x == b.x && a.y == b.y && a.width == b.width && a.height == b.height &&
            a.features.contentEquals(b.features)
    }
