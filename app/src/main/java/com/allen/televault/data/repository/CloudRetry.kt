package com.allen.televault.data.repository

import com.allen.televault.domain.model.CloudOperationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import java.io.IOException

/** Short bounded retries for idempotent cloud reads. Flood waits are surfaced to the caller. */
object CloudRetry {
    const val MAX_ATTEMPTS = 3

    suspend fun <T> run(
        maxAttempts: Int = MAX_ATTEMPTS,
        pause: suspend (Long) -> Unit = { delay(it) },
        operation: suspend () -> T,
    ): T {
        require(maxAttempts >= 1)
        var attempt = 0
        while (true) {
            try { return operation() }
            catch (timeout: TimeoutCancellationException) {
                attempt++
                if (attempt >= maxAttempts) throw IOException("The Telegram preview request timed out.", timeout)
                pause(250L * attempt)
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                attempt++
                val transient = error is IOException || (error as? CloudOperationException)?.transient == true
                if (!transient || error is CloudOperationException && error.rateLimited || attempt >= maxAttempts) throw error
                pause(250L * attempt)
            }
        }
    }
}
