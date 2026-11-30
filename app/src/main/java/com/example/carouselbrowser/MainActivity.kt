package com.example.carouselbrowser

/*
 * MainActivity: the single activity. It creates the BrowserState once, applies the saved screen rotation and
 * the theme colours, draws the whole UI through App(), and forwards life-cycle events (stop, low memory,
 * destroy) to the state so tabs are saved and idle web views are released.
 */

import android.Manifest
import android.os.Bundle
import android.view.OrientationEventListener
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    private lateinit var state: BrowserState

    // permission to show the media notification (Android 13 and later), asked the first time a page plays media
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // the phone's sensor, for the browser's own rotation button
    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                @Suppress("DEPRECATION")
                val rotation = windowManager.defaultDisplay.rotation
                state.onDeviceOrientation(orientation, rotation)
            }
        }
    }

    private val oledScheme = darkColorScheme(
        background = Color.Black, surface = Color.Black,
        surfaceVariant = Color(0xFF141414), surfaceContainer = Color(0xFF101010),
        surfaceContainerHigh = Color(0xFF1A1A1A), surfaceContainerHighest = Color(0xFF222222),
        primary = Color(0xFFFFB3B3)
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // the bar behind the back/home/recents buttons is plain black like the rest of the app
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK))
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        state = BrowserState(this)
        if (!state.restore()) state.newTab()
        state.warmThumbs()
        state.askNotificationPermission = {
            if (android.os.Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            MaterialTheme(
                colorScheme = (if (state.oled) oledScheme else darkColorScheme()).copy(primary = state.accent)
            ) { App(state) }
        }
    }

    override fun onResume() {
        super.onResume()
        if (orientationListener.canDetectOrientation()) orientationListener.enable()
    }

    override fun onPause() {
        orientationListener.disable()
        super.onPause()
    }

    override fun onStop() {
        state.onStop()
        super.onStop()
    }

    @Suppress("DEPRECATION") // the level constants are deprecated, but they still arrive on every Android version
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // little memory left: unload the pages of tabs you are not looking at
        if (::state.isInitialized && level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) state.trimWebViews(2)
    }

    override fun onDestroy() {
        MediaHub.playback?.stop()
        state.tabs.forEach { it.webView?.destroy() }
        super.onDestroy()
    }
}
