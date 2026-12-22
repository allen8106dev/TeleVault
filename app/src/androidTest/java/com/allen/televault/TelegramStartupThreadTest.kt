package com.allen.televault

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import com.allen.televault.core.security.DatabaseKeyStore
import com.allen.televault.core.security.TelegramApiCredentialsStore
import com.allen.televault.domain.model.AuthStep
import com.allen.televault.telegram.client.TdJsonClient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class TelegramStartupThreadTest {
    @Test fun startingWithoutCredentialsReadsPreferencesOffMainAndReportsSetupRequired() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        assumeTrue(target.packageName.endsWith(".devicecheck"))
        val read = AtomicBoolean()
        val readOnMain = AtomicBoolean()
        val prefix = "startup-probe-${System.nanoTime()}-"
        val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                read.set(true)
                readOnMain.set(Looper.myLooper() == Looper.getMainLooper())
                return super.getSharedPreferences(prefix + name, Context.MODE_PRIVATE)
            }
        }
        try {
            val client = TdJsonClient(context, DatabaseKeyStore(context), TelegramApiCredentialsStore(context))
            instrumentation.runOnMainSync { client.start() }
            withTimeout(5_000) { client.auth.first { it.step == AuthStep.SETUP_REQUIRED } }
            assertTrue(read.get())
            assertFalse("Startup must not read credentials on the UI thread", readOnMain.get())
        } finally { target.deleteSharedPreferences(prefix + "telegram_api_credentials") }
    }
}
