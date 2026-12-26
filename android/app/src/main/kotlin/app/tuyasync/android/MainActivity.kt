package app.tuyasync.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.lifecycleScope
import app.tuyasync.android.ui.LocalFeedback
import app.tuyasync.android.ui.TuyaSyncTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: LightViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dark system bars always: TuyaSync is dark everywhere.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val view = LocalView.current
            val feedback = remember(view) { TouchFeedback(view) }
            CompositionLocalProvider(LocalFeedback provides feedback) {
                TuyaSyncTheme { AppRoot(viewModel) }
            }
        }
        if (savedInstanceState == null) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** Launcher shortcuts arrive here: do the one thing, then show the remote. */
    private fun handle(intent: Intent?) {
        if (intent?.action != Quick.ACTION) return
        val what = intent.getStringExtra(Quick.EXTRA) ?: return
        lifecycleScope.launch { Quick.run(application as TuyaSyncApp, what) }
    }

    // Hold the connection while the app is on screen.
    override fun onStart() {
        super.onStart()
        viewModel.onScreen()
    }

    override fun onStop() {
        viewModel.offScreen()
        super.onStop()
    }
}
