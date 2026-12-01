package com.killywilly.listen

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.killywilly.listen.ui.ListEnApp
import com.killywilly.listen.ui.Routes
import com.killywilly.listen.ui.theme.ListEnTheme

/**
 * Single activity. Compose owns everything below this point.
 *
 * The activity is singleTop so tapping a download notification re-delivers the
 * intent through [onNewIntent] instead of stacking a second task.
 */
class MainActivity : ComponentActivity() {

    private var requestedTab by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestedTab = intent?.getStringExtra(EXTRA_TAB)

        setContent {
            ListEnTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color.Unspecified
                ) {
                    ListEnApp(
                        startDestination = requestedTab?.let(::routeForTab) ?: Routes.PLAYER
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedTab = intent.getStringExtra(EXTRA_TAB)
    }

    private fun routeForTab(tab: String): String = when (tab) {
        TAB_DOWNLOAD -> Routes.DOWNLOAD
        else -> Routes.PLAYER
    }

    companion object {
        const val EXTRA_TAB = "com.killywilly.listen.EXTRA_TAB"
        const val TAB_PLAYER = "player"
        const val TAB_DOWNLOAD = "download"
    }
}
