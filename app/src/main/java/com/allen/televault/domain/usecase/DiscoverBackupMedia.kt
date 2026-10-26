package com.allen.televault.domain.usecase

import com.allen.televault.domain.model.BackupPolicy
import com.allen.televault.domain.model.DevicePhoto

data class BackupDiscoveryStats(val scanned: Int, val eligible: Int, val added: Int)

/** A failed scan may add candidates, but never commits its incremental scan checkpoint. */
class DiscoverBackupMedia {
    suspend fun run(account: Long, chat: Long, videos: Boolean, albums: Set<String>,
        scan: suspend (suspend (List<DevicePhoto>) -> Unit) -> Unit,
        persist: suspend (String, DevicePhoto) -> Boolean,
        checkpoint: suspend () -> Unit): BackupDiscoveryStats {
        require(account != 0L && chat != 0L)
        var scanned = 0
        var eligible = 0
        var added = 0
        scan { page ->
            scanned += page.size
            page.filter { BackupPolicy.eligible(it, videos, albums) }.forEach {
                eligible++
                if (persist(BackupPolicy.identity(account, chat, it), it)) added++
            }
        }
        checkpoint()
        return BackupDiscoveryStats(scanned, eligible, added)
    }
}
