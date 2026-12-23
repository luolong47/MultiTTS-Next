package com.multitts.next.ui.components

import java.util.Locale

internal fun voiceLanguageLabel(tag: String): String {
    val locale = Locale.forLanguageTag(tag.trim().replace('_', '-'))
    if (locale.language.isEmpty()) return "语言未标注"
    if (locale.language == "cmn" ||
        locale.language == "zh" && (locale.country == "CN" || locale.script == "Hans")
    ) return "中文（普通话）"
    val name = locale.getDisplayLanguage(Locale.SIMPLIFIED_CHINESE)
    return name.takeUnless { it == locale.language || it.isBlank() } ?: "语言未标注"
}
