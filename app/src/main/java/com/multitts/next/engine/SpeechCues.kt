package com.multitts.next.engine

internal object SpeechCues {
    val strongVerbs = listOf("冷声道", "沉声道", "低声道", "轻声道", "淡淡道", "开口道",
        "说道", "问道", "笑道", "怒道", "喝道", "叹道", "答道", "回道", "喊道", "叫道")
    val verbs = strongVerbs + listOf("说", "问", "答", "喊", "叫", "叹")
    const val sentenceEnds = "。？！?!…\r\n"
    private val monologue = listOf("心想", "暗想", "暗道", "暗忖", "心道", "思忖", "默念",
        "心下琢磨", "喃喃自语", "不禁想", "寻思", "心里想", "心中想")
    private val followingAttribution = Regex(
        "^[ \\t\\u3000，,]*[\\p{L}\\p{N}·_+\\-]{1,12}?(?:${verbs.joinToString("|")})" +
            "(?=$|[\\s，,。？！?!：:；;…])(?![ \\t\\u3000]*[：:][ \\t\\u3000]*[“「『\"])"
    )

    fun hasFollowingAttribution(text: String, start: Int): Boolean =
        followingAttribution.containsMatchIn(text.substring(start, minOf(text.length, start + 64)))

    fun beforeQuote(text: String, end: Int): String {
        val start = maxOf(0, end - 64)
        return text.substring(start, end).trimEnd { it in " \t\u3000：:，," }
            .substringAfterLast('\n')
    }

    fun isMonologue(cue: String): Boolean = monologue.any(cue::endsWith)
}
