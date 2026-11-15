package com.allen.televault.data.people

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Expensive inference runs outside this gate. A user edit invalidates prepared assignments. */
internal class PeopleMutationGate {
    private val mutex = Mutex()
    private val revision = AtomicLong()
    fun version(): Long = revision.get()
    suspend fun <T> withLock(block: suspend () -> T): T = mutex.withLock {
        try { block() } finally { revision.incrementAndGet() }
    }
    suspend fun commit(expected: Long, block: suspend () -> Unit): Boolean = mutex.withLock {
        if (revision.get() != expected) return@withLock false
        block()
        revision.incrementAndGet()
        true
    }
    suspend fun check(expected: Long, block: suspend () -> Unit): Boolean = mutex.withLock {
        if (revision.get() != expected) return@withLock false
        block()
        true
    }
}
