package com.multitts.next.engine

internal object EpubHtml {
    private val blocks = setOf("address", "article", "aside", "blockquote", "br", "dd", "div", "dl", "dt",
        "figcaption", "figure", "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "li", "main",
        "nav", "ol", "p", "pre", "section", "table", "td", "th", "tr", "ul", "body")
    private val entities = mapOf("nbsp" to " ", "quot" to "\"", "amp" to "&", "lt" to "<", "gt" to ">", "apos" to "'")
    private val hidden = setOf("script", "style", "head")

    fun text(html: String, maxChars: Int, checkCancelled: () -> Unit): String {
        val body = StringBuilder()
        var index = 0
        var separator: Char? = null
        fun emit(char: Char) {
            if (char.isWhitespace() || char == '\u00a0') {
                if (separator == null) separator = ' '
            } else if (!char.isISOControl()) {
                if (body.isNotEmpty() && body.length < maxChars) separator?.let(body::append)
                separator = null
                if (body.length < maxChars) body.append(char)
            }
        }
        while (index < html.length && body.length < maxChars) {
            checkCancelled()
            val char = html[index]
            if (html.startsWith("<!--", index)) {
                index = find(html, "-->", index + 4, checkCancelled)?.plus(3) ?: html.length
                continue
            }
            if (char == '<' && index + 1 < html.length) {
                var start = index + 1
                val closing = html[start] == '/'
                if (closing) start++
                var end = start
                while (end < html.length && (html[end].isLetterOrDigit() || html[end] in "-:_")) {
                    checkCancelled()
                    end++
                }
                if ((end > start && html[start].isLetter()) || html[index + 1] in "!?") {
                    val name = html.substring(start, end).substringAfter(':').lowercase()
                    val tagEnd = tagEnd(html, end, checkCancelled) ?: break
                    index = tagEnd + 1
                    if (!closing && html[tagEnd - 1] != '/' && name in hidden) {
                        val close = find(html, "</$name", index, checkCancelled, closingTag = true) ?: break
                        index = (tagEnd(html, close + name.length + 2, checkCancelled) ?: break) + 1
                    } else if (name in blocks) separator = '\n'
                    continue
                }
            }
            if (char == '&') {
                val end = (index + 1 until minOf(html.length, index + 16)).firstOrNull { html[it] == ';' }
                val decoded = end?.let { entity(html.substring(index + 1, it)) }
                if (decoded != null) {
                    decoded.forEach(::emit)
                    index = end + 1
                    continue
                }
            }
            emit(char)
            index++
        }
        return body.toString()
    }

    private fun tagEnd(html: String, start: Int, checkCancelled: () -> Unit): Int? {
        var quote: Char? = null
        for (index in start until html.length) {
            if (index % 1024 == 0) checkCancelled()
            val char = html[index]
            if (quote != null) {
                if (char == quote) quote = null
            } else if (char == '>') return index
            else if (char == '\'' || char == '"') quote = char
        }
        return null
    }

    private fun find(html: String, target: String, start: Int, checkCancelled: () -> Unit,
        closingTag: Boolean = false): Int? {
        for (index in start..html.length - target.length) {
            if (index % 1024 == 0) checkCancelled()
            if (html.regionMatches(index, target, 0, target.length, ignoreCase = closingTag)) {
                val next = html.getOrNull(index + target.length)
                if (!closingTag || next == '>' || next?.isWhitespace() == true) return index
            }
        }
        return null
    }

    private fun entity(value: String): String? {
        entities[value]?.let { return it }
        if (!value.startsWith('#')) return null
        val point = if (value.startsWith("#x", ignoreCase = true)) value.substring(2).toIntOrNull(16)
        else value.substring(1).toIntOrNull()
        return point?.takeIf { it in 1..0x10ffff && it !in 0xd800..0xdfff }?.let { String(Character.toChars(it)) }
    }
}
