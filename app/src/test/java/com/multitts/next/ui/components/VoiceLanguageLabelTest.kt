package com.multitts.next.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceLanguageLabelTest {
    @Test
    fun labelsMandarinAndOtherLanguagesInChinese() {
        assertEquals("中文（普通话）", voiceLanguageLabel("zh-CN"))
        assertEquals("中文（普通话）", voiceLanguageLabel("zh_Hans"))
        assertEquals("中文", voiceLanguageLabel("zh-TW"))
        assertEquals("英语", voiceLanguageLabel("en-US"))
        assertEquals("日语", voiceLanguageLabel("ja-JP"))
    }

    @Test
    fun usesReadableFallbackForUnrecognizedTags() {
        assertEquals("语言未标注", voiceLanguageLabel(""))
        assertEquals("语言未标注", voiceLanguageLabel("xyz"))
    }
}
