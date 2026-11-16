package com.allen.televault.data.people

import com.allen.televault.data.local.AppMetadataEntity
import com.allen.televault.data.local.VaultDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** Fixed, indexed keys; retries/aliases for a large library must not fan out into UI settings. */
internal fun VaultDao.observePeopleSettings(account: Long, chat: Long, includeReview: Boolean = false): Flow<List<AppMetadataEntity>> {
    val keys = mutableListOf("people_enabled_${account}_$chat", "people_paused_${account}_$chat", "people_cloud_${account}_$chat")
    if (includeReview) keys += listOf("people_review_pending_${account}_$chat", "people_review_resume_${account}_$chat")
    return combine(keys.map { observeMetadata(it) }) { rows -> rows.filterNotNull() }
}
