package com.allen.televault.data.repository

/** Bounds routine Room invalidations regardless of transfer speed. Byte completion is not success. */
internal class TransferProgressThrottle(private val intervalMillis: Long = 750L) {
    private var lastBytes: Long? = null
    private var lastTotal = 0L
    private var lastAt = 0L

    init { require(intervalMillis > 0) }

    @Synchronized
    fun shouldPersist(bytes: Long, total: Long, elapsedMillis: Long): Boolean {
        val first = lastBytes == null
        if (!first && bytes == lastBytes && total == lastTotal) return false
        val completion = total > 0 && bytes >= total && (lastTotal != total || requireNotNull(lastBytes) < total)
        if (!first && !completion && elapsedMillis - lastAt < intervalMillis) return false
        lastBytes = bytes
        lastTotal = total
        lastAt = elapsedMillis
        return true
    }
}
