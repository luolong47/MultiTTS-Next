package com.multitts.next.service

import com.multitts.next.model.EngineKey
import com.multitts.next.model.AppSettings
import android.speech.tts.TextToSpeech
import com.multitts.next.engine.TtsRuntimeHub
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.Speaker
import org.junit.Assert.assertEquals
import org.junit.Test

class TtsLanguagesTest {
    @Test
    fun reportsOnlyInstalledAndEnabledDriverLocales() {
        val zh = Speaker("z", "z", "中文", group = "xfpeiyin", groupName = "讯飞", packId = "zh", locale = "zh-CN")
        val en = zh.copy(id = "e", packId = "en", locale = "en-US")
        val ja = zh.copy(id = "j", group = "unavailable", locale = "ja-JP")
        val xf = EngineInfo("xfpeiyin", "讯飞", EngineKind.ONLINE_PROTOCOL, 2)
        val unsupported = xf.copy(code = ja.group)
        val snapshot = TtsRuntimeHub.RuntimeSnapshot(listOf(zh, en, ja), listOf(xf, unsupported),
            emptyList(), AppSettings(narratorSpeakerId = "z", dialogueSplitEnabled = false), packEngines = mapOf(
                EngineKey("en", "xfpeiyin") to xf.copy(enabled = false)
            ))
        assertEquals(listOf("zh-CN"), TtsRuntimeHub.availableLocaleTags(snapshot))
        assertEquals(emptyList<String>(), TtsRuntimeHub.availableLocaleTags(snapshot.copy(speakers = emptyList())))
    }

    @Test
    fun matchesIsoTwoAndThreeLetterCodesAndLocaleGranularity() {
        val zh = TtsLanguages.catalog(listOf("zh-CN", "zho_CHN", "zh-Hans-CN", "invalid", ""))
        assertEquals(listOf("zho-CHN"), zh.map { it.voiceDataName() })
        assertEquals(TextToSpeech.LANG_COUNTRY_AVAILABLE, TtsLanguages.availability(zh, "zho", "CHN", ""))
        assertEquals(TextToSpeech.LANG_COUNTRY_AVAILABLE, TtsLanguages.availability(zh, "zh", "CN", ""))
        assertEquals(TextToSpeech.LANG_AVAILABLE, TtsLanguages.availability(zh, "zho", "TWN", ""))
        assertEquals(TextToSpeech.LANG_NOT_SUPPORTED, TtsLanguages.availability(zh, "jpn", "JPN", ""))
        assertEquals(TextToSpeech.LANG_NOT_SUPPORTED, TtsLanguages.availability(emptyList(), "zho", "CHN", ""))
    }
}
