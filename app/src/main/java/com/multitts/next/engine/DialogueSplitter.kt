package com.multitts.next.engine

internal object DialogueSplitter {
    private val pairs = mapOf('“' to '”', '「' to '」', '『' to '』', '"' to '"', '‘' to '’')
    private val dialogueBoundaries = "：:。？！?!，,、；;…—"

    data class Segment(val text: String, val dialogue: Boolean, val openQuote: Char? = null, val continuation: Boolean = false)

    fun split(text: String, filterMonologueAndEmphasis: Boolean = false): List<Pair<String, Boolean>> =
        segments(text, filterMonologueAndEmphasis).filterNot { it.continuation && it.text.isBlank() }
            .map { it.text to it.dialogue }

    fun segments(text: String, filter: Boolean, continuingQuote: Char? = null): List<Segment> {
        val segments = mutableListOf<Segment>()
        fun emit(value: String, dialogue: Boolean, open: Char? = null, continuation: Boolean = false) {
            if (value.isNotBlank()) segments.add(Segment(value, dialogue, open, continuation))
        }

        var narrationStart = 0
        var lineStart = 0
        var index = 0
        if (continuingQuote != null) {
            val close = text.indexOf(continuingQuote)
            val opening = text.indexOfFirst { it in pairs }
            val closesBeforeNewDialogue = close >= 0 &&
                (opening < 0 || close < opening || (close == opening && !startsStraightDialogue(text, close)))
            val plainContinuation = close < 0 && opening < 0 && text.trim().let { it.codePointCount(0, it.length) <= 80 }
            if (closesBeforeNewDialogue || plainContinuation) {
                val content = if (close < 0) text else text.substring(0, close)
                if (close >= 0 && content.isBlank()) segments.add(Segment("", true, continuation = true))
                else emit(content, true, continuingQuote.takeIf { close < 0 }, continuation = true)
                if (close < 0) return segments
                index = close + 1
                narrationStart = index
            }
        }
        while (index < text.length) {
            val char = text[index]
            if (char == '\n') lineStart = index + 1
            val expected = pairs[char].takeUnless { char == '‘' }
            val previous = if (expected != null) previousOnLine(text, index) else null
            val explicitDialogue = previous == null || previous in dialogueBoundaries ||
                (expected != null && segments.lastOrNull()?.dialogue == true &&
                    (narrationStart until index).all { text[it].isWhitespace() })
            val trailingStraightQuote = char == '"' && !explicitDialogue && endsLine(text, index)
            if (expected != null && !trailingStraightQuote) {
                val cue = if (filter) SpeechCues.beforeQuote(text, index) else ""
                val spokenBefore = filter && SpeechCues.verbs.any(cue::endsWith)
                val quote = readQuote(text, index, expected, explicitDialogue || spokenBefore)
                val spoken = spokenBefore || (filter && quote.closed && SpeechCues.hasFollowingAttribution(text, quote.end))
                val marked = filter && quote.content.indexOf("<<").let { it >= 0 && quote.content.indexOf(">>", it + 2) >= 0 }
                val content = quote.content.trim()
                val shortEmphasis = quote.closed && content.codePointCount(0, content.length) <= 6 &&
                    content.none { it in "。！？?!…" } && !spoken && !marked
                val dialogue = (explicitDialogue || spoken || marked || !quote.closed ||
                    (quote.content.length >= 12 && quote.content.any { it in "。？！?!" })) &&
                    (!filter || (!SpeechCues.isMonologue(cue) && !shortEmphasis))
                if (dialogue) {
                    emit(text.substring(narrationStart, index), false)
                    emit(quote.content, true, expected.takeIf { !quote.closed && quote.end == text.length })
                    narrationStart = quote.end
                }
                lineStart = maxOf(lineStart, text.lastIndexOf('\n', quote.end - 1) + 1)
                index = quote.end
                continue
            }
            if (char in "”」』" || trailingStraightQuote) {
                val start = maxOf(lineStart, narrationStart)
                emit(text.substring(narrationStart, start), false)
                emit(text.substring(start, index), true)
                narrationStart = index + 1
            }
            index++
        }
        emit(text.substring(narrationStart), false)
        return segments.ifEmpty { if (narrationStart == 0) listOf(Segment(text, false)) else emptyList() }
    }

    private fun startsStraightDialogue(text: String, index: Int): Boolean {
        if (text[index] != '"' || endsLine(text, index)) return false
        if (SpeechCues.verbs.any(SpeechCues.beforeQuote(text, index)::endsWith)) return true
        if (previousOnLine(text, index) != null) return false
        val next = text.indexOf('"', index + 1)
        return next >= 0 && SpeechCues.verbs.none(SpeechCues.beforeQuote(text, next)::endsWith)
    }

    private data class Quote(val content: String, val end: Int, val closed: Boolean)

    private fun readQuote(text: String, start: Int, expected: Char, acrossLines: Boolean): Quote {
        val stack = ArrayDeque<Char>()
        stack.addLast(expected)
        val content = StringBuilder()
        for (index in start + 1 until text.length) {
            val char = text[index]
            if (char == '\n' && !acrossLines) return Quote(content.toString(), index, false)
            // Some novels repeat the opening mark at each paragraph of a single speech.
            if (stack.size == 1 && char != expected && char == text[start] &&
                previousOnLine(text, index) == null
            ) continue
            if (char == stack.last()) {
                stack.removeLast()
                if (stack.isEmpty()) return Quote(content.toString(), index + 1, true)
            } else {
                pairs[char]?.let(stack::addLast)
            }
            content.append(char)
        }
        return Quote(content.toString(), text.length, false)
    }

    private fun previousOnLine(text: String, index: Int): Char? {
        var previous = index - 1
        while (previous >= 0 && text[previous] != '\n' && text[previous].isWhitespace()) previous--
        return text.getOrNull(previous)?.takeUnless { it == '\n' }
    }

    private fun endsLine(text: String, index: Int): Boolean {
        for (next in index + 1 until text.length) {
            val char = text[next]
            if (char == '\n') return true
            if (!char.isWhitespace()) return false
        }
        return true
    }
}
