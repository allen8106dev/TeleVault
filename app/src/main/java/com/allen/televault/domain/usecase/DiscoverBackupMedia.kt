package com.allen.televault.domain.usecase

import com.allen.televault.domain.model.BackupPolicy
import com.allen.televault.domain.model.DevicePhoto

/** A failed scan may add candidates, but never commits its incremental scan checkpoint. */
class DiscoverBackupMedia {
    suspend fun run(account: Long, chat: Long, videos: Boolean, albums: Set<String>,
        scan: suspend (suspend (List<DevicePhoto>) -> Unit) -> Unit,
        persist: suspend (String, DevicePhoto) -> Unit,
        checkpoint: suspend () -> Unit) {
        require(account != 0L && chat != 0L)
        scan { page ->
            page.filter { BackupPolicy.eligible(it, videos, albums) }.forEach {
                persist(BackupPolicy.identity(account, chat, it), it)
            }
        }
        checkpoint()
    }
}
