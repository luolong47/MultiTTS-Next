package com.multitts.next

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.doOnPreDraw
import com.multitts.next.ui.MultiTtsApp
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class SystemTtsEntry { CONFIGURE, INSTALL }

class MainActivity : ComponentActivity() {
    private val ttsEntry = MutableStateFlow<SystemTtsEntry?>(null)
    private var startupWindowReleased by mutableStateOf(Build.VERSION.SDK_INT < Build.VERSION_CODES.S)

    override fun onCreate(savedInstanceState: Bundle?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setTheme(R.style.Theme_MultiTtsNext_StartupContent)
        }
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val decor = window.decorView
            val releaseStartupWindow = Runnable { startupWindowReleased = true }
            splashScreen.setOnExitAnimationListener {
                it.remove()
                decor.removeCallbacks(releaseStartupWindow)
                releaseStartupWindow.run()
            }
            // Some launches have no system splash view and receive no exit callback.
            decor.doOnPreDraw {
                if (!startupWindowReleased) decor.postDelayed(releaseStartupWindow, 450L)
            }
        }
        if (savedInstanceState == null) handleTtsIntent(intent)
        else ttsEntry.value = savedInstanceState.getString(PENDING_TTS_ENTRY)?.let(SystemTtsEntry::valueOf)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        } else {
            enableEdgeToEdge()
        }
        setContent {
            MultiTtsApp(
                ttsEntry = ttsEntry,
                onTtsEntryHandled = { ttsEntry.value = null },
                animateStartup = savedInstanceState == null,
                startupWindowReleased = startupWindowReleased
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTtsIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(PENDING_TTS_ENTRY, ttsEntry.value?.name)
    }

    private fun handleTtsIntent(intent: Intent) {
        ttsEntry.value = when (intent.action) {
            TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA -> SystemTtsEntry.INSTALL
            "android.speech.tts.engine.CONFIGURE_ENGINE" -> SystemTtsEntry.CONFIGURE
            else -> return
        }
    }

    private companion object {
        const val PENDING_TTS_ENTRY = "pendingTtsEntry"
    }
}
