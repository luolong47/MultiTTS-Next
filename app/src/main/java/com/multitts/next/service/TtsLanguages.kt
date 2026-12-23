package com.multitts.next.service

import android.speech.tts.TextToSpeech
import java.util.Locale

internal object TtsLanguages {
    private val isoLanguages = Locale.getISOLanguages().associateBy { Locale(it).isO3Language }
    private val isoCountries = Locale.getISOCountries().associateBy { Locale("", it).isO3Country }

    data class Language(val locale: Locale) {
        val language = locale.isO3Language
        val country = locale.isO3Country
        val variant = locale.variant

        fun asArray(): Array<String> = arrayOf(language, country, variant)

        fun voiceDataName(): String =
            listOf(language, country, variant).dropLastWhile { it.isEmpty() }.joinToString("-")
    }

    fun catalog(tags: List<String>): List<Language> = tags.mapNotNull { tag ->
        val parts = tag.replace('_', '-').split('-')
        val language = parts.first().lowercase(Locale.ROOT)
        val normalized = parts.mapIndexed { index, part ->
            when {
                index == 0 -> isoLanguages[language] ?: language
                index == 1 || index == 2 && parts[1].length == 4 ->
                    isoCountries[part.uppercase(Locale.ROOT)] ?: part
                else -> part
            }
        }
        val locale = Locale.forLanguageTag(normalized.joinToString("-"))
        if (locale.language.isEmpty()) return@mapNotNull null
        runCatching { Language(locale) }.getOrNull()
    }.distinctBy { it.asArray().toList() }

    fun availability(available: List<Language>, lang: String?, country: String?, variant: String?): Int {
        val languageCode = lang?.lowercase(Locale.ROOT).orEmpty()
        val countryCode = country?.uppercase(Locale.ROOT).orEmpty()
        val sameLanguage = available.filter {
            languageCode == it.locale.language || languageCode == it.language
        }
        if (sameLanguage.isEmpty()) return TextToSpeech.LANG_NOT_SUPPORTED
        if (countryCode.isEmpty()) return TextToSpeech.LANG_AVAILABLE
        val sameCountry = sameLanguage.filter {
            countryCode == it.locale.country || countryCode == it.country
        }
        if (sameCountry.isEmpty()) return TextToSpeech.LANG_AVAILABLE
        if (!variant.isNullOrEmpty() && sameCountry.any { it.variant.equals(variant, ignoreCase = true) }) {
            return TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
        }
        return TextToSpeech.LANG_COUNTRY_AVAILABLE
    }
}
