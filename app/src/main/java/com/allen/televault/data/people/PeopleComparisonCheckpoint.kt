package com.allen.televault.data.people

import org.json.JSONArray
import org.json.JSONObject

/** IDs and counters only; encrypted face features remain in their existing Room rows. */
internal data class PeopleComparisonCheckpoint(
    val cursor: String = "", val checked: Set<String> = emptySet(), val pass: Int = 1,
    val merged: Int = 0, val passMerged: Boolean = false, val complete: Boolean = false,
    val signature: String = "",
) {
    fun resume(signature: String): PeopleComparisonCheckpoint = when {
        !complete -> if (this.signature.isNotEmpty() && this.signature != signature) copy(passMerged = true) else this
        this.signature == signature && !passMerged -> this
        else -> copy(cursor = "", checked = emptySet(), pass = pass + 1, passMerged = false, complete = false)
    }

    fun record(eligible: List<String>, processed: List<String>, next: String, merges: Int, end: Boolean, signature: String) =
        copy(cursor = next, checked = (checked + processed).intersect(eligible.toSet()),
            merged = merged + merges, passMerged = passMerged || merges > 0, complete = end, signature = signature)

    fun encode(): String = JSONObject().put("version", 1).put("cursor", cursor).put("checked", JSONArray(checked.sorted()))
        .put("pass", pass).put("merged", merged).put("passMerged", passMerged).put("complete", complete)
        .put("signature", signature).toString()

    companion object {
        fun parse(raw: String?): PeopleComparisonCheckpoint = try {
            val json = JSONObject(requireNotNull(raw))
            require(json.getInt("version") == 1)
            val ids = json.getJSONArray("checked")
            PeopleComparisonCheckpoint(json.getString("cursor"), (0 until ids.length()).map { ids.getString(it) }.toSet(),
                json.getInt("pass").also { require(it > 0) }, json.getInt("merged").also { require(it >= 0) },
                json.getBoolean("passMerged"), json.getBoolean("complete"), json.getString("signature"))
        } catch (_: Exception) { PeopleComparisonCheckpoint() }
    }
}
