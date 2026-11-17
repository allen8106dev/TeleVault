package com.allen.televault

import com.allen.televault.data.people.PeopleWorkPolicy
import org.junit.Assert.*
import org.junit.Test

class PeopleWorkPolicyTest {
    @Test fun networkPreferencesCannotCancelLocalGroupingButScopeAndPauseCan() {
        val scope = "people-scope-7--100"
        val tags = setOf(scope, PeopleWorkPolicy.GROUPING_TAG, PeopleWorkPolicy.LOCAL_POLICY_TAG)
        assertFalse(PeopleWorkPolicy.shouldCancel(true, scope, "people-policy-true-true-true", tags))
        assertFalse(PeopleWorkPolicy.shouldCancel(true, scope, "people-policy-false-false-false", tags))
        assertTrue(PeopleWorkPolicy.shouldCancel(false, scope, "scan", tags))
        assertTrue(PeopleWorkPolicy.shouldCancel(true, "people-scope-8--100", "scan", tags))
    }
    @Test fun scanWorkersStillFollowNetworkPreferencesAndOldGroupingJobsAreReplaced() {
        val scope = "people-scope-7--100"
        val tags = setOf(scope, "people-policy-true-false-true")
        assertFalse(PeopleWorkPolicy.shouldCancel(true, scope, "people-policy-true-false-true", tags))
        assertTrue(PeopleWorkPolicy.shouldCancel(true, scope, "people-policy-false-false-true", tags))
        assertTrue(PeopleWorkPolicy.shouldCancel(true, scope, "scan", tags + PeopleWorkPolicy.GROUPING_TAG))
    }
}
