package com.allen.televault.data.people

internal object PeopleWorkPolicy {
    const val GROUPING_TAG = "people-local-grouping"
    const val LOCAL_POLICY_TAG = "people-local-policy-v1"

    fun shouldCancel(enabled: Boolean, scopeTag: String, scanPolicyTag: String, tags: Set<String>): Boolean {
        return shouldCancel(enabled, enabled, scopeTag, scanPolicyTag, tags)
    }

    fun shouldCancel(groupingEnabled: Boolean, scansEnabled: Boolean, scopeTag: String,
        scanPolicyTag: String, tags: Set<String>): Boolean {
        return if (GROUPING_TAG in tags)
            !groupingEnabled || scopeTag !in tags || LOCAL_POLICY_TAG !in tags
        else !scansEnabled || scopeTag !in tags || scanPolicyTag !in tags
    }
}
