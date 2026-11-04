package com.allen.televault

import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.allen.televault.feature.home.VaultViewModel
import com.allen.televault.core.navigation.TeleVaultApp
import com.allen.televault.ui.theme.TeleVaultTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val viewModel: VaultViewModel by viewModels()
    private val appUpdateManager: AppUpdateManager by lazy { AppUpdateManagerFactory.create(this) }
    private var availableUpdate: AppUpdateInfo? = null
    private var showUpdatePrompt by mutableStateOf(false)
    private var updateReadyToInstall by mutableStateOf(false)
    private val updatePreferences by lazy { getSharedPreferences("play_update_reminders", MODE_PRIVATE) }
    private val updateFlowLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != RESULT_OK) deferUpdateReminder()
        availableUpdate = null
        showUpdatePrompt = false
    }
    private val installStateListener = InstallStateUpdatedListener { state ->
        if (state.installStatus() == InstallStatus.DOWNLOADED) {
            updatePreferences.edit().putLong("last_prompt_at", System.currentTimeMillis()).apply()
            updateReadyToInstall = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        appUpdateManager.registerListener(installStateListener)
        setContent {
            val prefs by viewModel.prefs.collectAsStateWithLifecycle()
            val dark = when (prefs?.theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            TeleVaultTheme(darkTheme = dark) {
                if (prefs == null) Surface { CircularProgressIndicator() }
                else TeleVaultApp(viewModel, prefs!!)
                if (showUpdatePrompt) AlertDialog(
                    onDismissRequest = ::deferUpdateReminder,
                    title = { Text("TeleVault update available") },
                    text = { Text("A newer version is available on Google Play. Update now, or keep using this version. We’ll remind you again tomorrow if the update is still available.") },
                    confirmButton = { TextButton(onClick = ::startPlayUpdate) { Text("Update") } },
                    dismissButton = { TextButton(onClick = ::deferUpdateReminder) { Text("Keep using this version") } },
                )
                if (updateReadyToInstall) AlertDialog(
                    onDismissRequest = { updateReadyToInstall = false },
                    title = { Text("Update downloaded") },
                    text = { Text("Restart TeleVault to finish installing the update.") },
                    confirmButton = { TextButton(onClick = { appUpdateManager.completeUpdate(); updateReadyToInstall = false }) { Text("Restart and update") } },
                    dismissButton = { TextButton(onClick = { updateReadyToInstall = false }) { Text("Later") } },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        appUpdateManager.appUpdateInfo
            .addOnSuccessListener { info ->
                val versionCode = info.availableVersionCode()
                if (info.installStatus() == InstallStatus.DOWNLOADED) {
                    if (shouldRemindFor(versionCode)) {
                        markPrompted(versionCode)
                        updateReadyToInstall = true
                    }
                } else {
                    val updateAvailableOnPlay = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
                    val updateFlowAllowed = info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) ||
                        info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)
                    if (updateAvailableOnPlay && updateFlowAllowed && shouldRemindFor(versionCode)) {
                        markPrompted(versionCode)
                        availableUpdate = info
                        showUpdatePrompt = true
                    }
                }
            }
    }

    override fun onDestroy() {
        appUpdateManager.unregisterListener(installStateListener)
        super.onDestroy()
    }

    private fun shouldRemindFor(versionCode: Int): Boolean {
        val lastPromptVersion = updatePreferences.getInt("last_prompt_version", 0)
        val lastPromptAt = updatePreferences.getLong("last_prompt_at", 0L)
        return versionCode > lastPromptVersion || System.currentTimeMillis() - lastPromptAt >= REMINDER_INTERVAL_MS
    }

    private fun markPrompted(versionCode: Int) {
        updatePreferences.edit()
            .putInt("last_prompt_version", versionCode)
            .putLong("last_prompt_at", System.currentTimeMillis())
            .apply()
    }

    private fun deferUpdateReminder() {
        availableUpdate?.let { info ->
            markPrompted(info.availableVersionCode())
        }
        showUpdatePrompt = false
        availableUpdate = null
    }

    private fun startPlayUpdate() {
        val info = availableUpdate ?: return
        deferUpdateReminder()
        val updateType = when {
            info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> AppUpdateType.FLEXIBLE
            info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) -> AppUpdateType.IMMEDIATE
            else -> {
                Toast.makeText(this, "Google Play cannot start this update right now.", Toast.LENGTH_LONG).show()
                return
            }
        }
        runCatching {
            appUpdateManager.startUpdateFlowForResult(
                info,
                updateFlowLauncher,
                AppUpdateOptions.newBuilder(updateType).build(),
            )
        }.onFailure {
            Toast.makeText(this, "Could not start the Play Store update. Try again later.", Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        const val REMINDER_INTERVAL_MS = 24L * 60L * 60L * 1000L
    }
}
