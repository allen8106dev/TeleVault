package com.allen.televault.data.people

internal object PeopleWorkPolicy {
    const val GROUPING_TAG = "people-local-grouping"
    const val LOCAL_POLICY_TAG = "people-local-policy-v1"

    fun shouldCancel(enabled: Boolean, scopeTag: String, scanPolicyTag: String, tags: Set<String>): Boolean {
        val policy = if (GROUPING_TAG in tags) LOCAL_POLICY_TAG else scanPolicyTag
        return !enabled || scopeTag !in tags || policy !in tags
    }
}
