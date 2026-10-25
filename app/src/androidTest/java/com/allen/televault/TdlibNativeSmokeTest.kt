package com.allen.televault

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.drinkless.tdlib.JsonClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the actual pinned JSONJava JNI entry points without Telegram credentials or login. */
@RunWith(AndroidJUnit4::class)
class TdlibNativeSmokeTest {
    @Test
    fun loadsJsonJavaAndReportsThePinnedVersionAndCommit() {
        JsonClient.execute(
            JSONObject().put("@type", "setLogStream")
                .put("log_stream", JSONObject().put("@type", "logStreamEmpty")).toString(),
        )
        JsonClient.execute(
            JSONObject().put("@type", "setLogVerbosityLevel").put("new_verbosity_level", 0).toString(),
        )

        fun option(name: String): String {
            val request = JSONObject().put("@type", "getOption").put("name", name).toString()
            return JSONObject(JsonClient.execute(request)).getString("value")
        }

        assertEquals(BuildConfig.TDLIB_VERSION, option("version"))
        assertEquals(BuildConfig.TDLIB_COMMIT, option("commit_hash"))

        val clientId = JsonClient.createClientId()
        assertTrue("JSONJava client ID should be positive", clientId > 0)
        try {
            JsonClient.send(clientId, JSONObject().put("@type", "close").toString())
        } finally {
            JsonClient.receive(1.0)
        }
    }
}
