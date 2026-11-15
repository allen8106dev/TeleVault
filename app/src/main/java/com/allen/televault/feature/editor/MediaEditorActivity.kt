package com.allen.televault.feature.editor

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allen.televault.data.media.EditSource
import com.allen.televault.ui.theme.TeleVaultTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MediaEditorActivity : ComponentActivity() {
    private val model: MediaEditorViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false
        }
        model.start(EditSource(intent.getStringExtra("source").orEmpty(), intent.getStringExtra("name") ?: "Media",
            intent.getBooleanExtra("video", false), intent.getStringExtra("cloud"), intent.getLongExtra("account", 0), intent.getLongExtra("chat", 0)))
        setContent {
            TeleVaultTheme(darkTheme = true) {
                val state = model.state.collectAsStateWithLifecycle().value
                MediaEditorScreen(state, model, onClose = ::finish, onSaved = {
                    Toast.makeText(this, "Edited copy saved", Toast.LENGTH_SHORT).show()
                    setResult(RESULT_OK); finish()
                })
            }
        }
    }
    companion object {
        fun intent(context: Context, source: EditSource): Intent = Intent(context, MediaEditorActivity::class.java)
            .putExtra("source", source.uri).putExtra("name", source.name).putExtra("video", source.video)
            .putExtra("cloud", source.cloudKey).putExtra("account", source.account).putExtra("chat", source.chat)
    }
}
