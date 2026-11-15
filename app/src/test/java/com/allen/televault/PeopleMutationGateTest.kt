package com.allen.televault

import com.allen.televault.data.people.PeopleMutationGate
import com.allen.televault.core.common.InteractiveWorkBudget
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PeopleMutationGateTest {
    @Test fun aUserEditFinishesWhileInferenceWaitsAndInvalidatesItsOldAssignment() = runBlocking {
        val gate = PeopleMutationGate()
        val inferenceStarted = CompletableDeferred<Unit>(); val finishInference = CompletableDeferred<Unit>()
        var person = "old"
        val analysis = async {
            val version = gate.version()
            inferenceStarted.complete(Unit)
            finishInference.await()
            gate.commit(version) { person = "stale assignment" }
        }
        inferenceStarted.await()
        withTimeout(2_000) { gate.withLock { person = "user correction" } }
        finishInference.complete(Unit)
        assertFalse(analysis.await())
        assertEquals("user correction", person)
        assertTrue(gate.commit(gate.version()) { person = "fresh assignment" })
        assertEquals("fresh assignment", person)
    }

    @Test fun backgroundWorkWaitsUntilAllScrollSurfacesAreIdle() = runBlocking {
        val budget = InteractiveWorkBudget()
        val photos = Any(); val panel = Any()
        budget.scrolling(photos, true); budget.scrolling(panel, true)
        val work = async { budget.awaitIdle(); true }
        yield(); assertFalse(work.isCompleted)
        budget.scrolling(photos, false)
        yield(); assertFalse(work.isCompleted)
        budget.scrolling(panel, false)
        assertTrue(withTimeout(2_000) { work.await() })
    }
}
