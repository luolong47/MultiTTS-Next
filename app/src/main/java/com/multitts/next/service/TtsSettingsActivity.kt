package com.multitts.next.service

import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.multitts.next.R
import com.multitts.next.engine.TtsRuntimeHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TtsSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent.action) {
            TextToSpeech.Engine.ACTION_CHECK_TTS_DATA -> {
                lifecycleScope.launch {
                    val languages = withContext(Dispatchers.IO) {
                        runCatching {
                            val runtime = TtsRuntimeHub.resolveRuntimeSnapshot()
                            TtsLanguages.catalog(TtsRuntimeHub.availableLocaleTags(runtime))
                                .map { it.voiceDataName() }
                        }.getOrDefault(emptyList())
                    }
                    setResult(
                        if (languages.isNotEmpty()) TextToSpeech.Engine.CHECK_VOICE_DATA_PASS
                        else TextToSpeech.Engine.CHECK_VOICE_DATA_FAIL,
                        Intent().putStringArrayListExtra(
                            TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES,
                            ArrayList(languages)
                        ).putStringArrayListExtra(
                            TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES,
                            arrayListOf()
                        )
                    )
                    finish()
                }
                return
            }
            TextToSpeech.Engine.ACTION_GET_SAMPLE_TEXT -> {
                val language = intent.getStringExtra("language")
                val sample = when (language) {
                    "en", "eng" -> R.string.tts_sample_en
                    else -> R.string.tts_sample_zh
                }
                setResult(
                    TextToSpeech.LANG_AVAILABLE,
                    Intent().putExtra(TextToSpeech.Engine.EXTRA_SAMPLE_TEXT, getString(sample))
                )
            }
        }
        finish()
    }
}
