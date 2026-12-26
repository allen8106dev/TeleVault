package com.allen.televault

import com.allen.televault.core.common.InteractiveWorkBudget
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InteractiveWorkBudgetTest {
    @Test fun transientPreviewCanBeCancelledBeforeMediaStoreWorkStarts() = runBlocking {
        val budget = InteractiveWorkBudget()
        val owner = Any()
        budget.scrolling(owner, true)
        var started = false
        val transient = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            budget.beforePreviewDecode()
            started = true
        }
        transient.cancel()
        transient.join()
        assertFalse(started)
        // A long slow scroll must still populate tiles that stay visible.
        withTimeout(1000) { budget.beforePreviewDecode() }
        budget.scrolling(owner, false)
        val settled = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            budget.beforePreviewDecode()
        }
        assertTrue(settled.isCompleted)
    }

    @Test fun workWaitsUntilBothScrollingAndPageMotionFinish() = runBlocking {
        val budget = InteractiveWorkBudget()
        val scroll = Any()
        val page = Any()
        budget.scrolling(scroll, true)
        budget.scrolling(page, true)
        val work = async { budget.awaitIdle() }
        yield()
        assertFalse(work.isCompleted)
        budget.scrolling(page, false)
        yield()
        assertFalse(work.isCompleted)
        budget.scrolling(scroll, false)
        yield()
        withTimeout(1000) { work.await() }
        assertTrue(work.isCompleted)
    }

    @Test fun repeatedCleanupDoesNotReleaseAnotherInteraction() = runBlocking {
        val budget = InteractiveWorkBudget()
        val disposed = Any()
        val active = Any()
        budget.scrolling(disposed, true)
        budget.scrolling(active, true)
        budget.scrolling(disposed, false)
        budget.scrolling(disposed, false)
        val work = async { budget.awaitIdle() }
        yield()
        assertFalse(work.isCompleted)
        work.cancel()
        budget.scrolling(active, false)
        budget.awaitIdle()
    }
}
