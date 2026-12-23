package com.multitts.next.engine

import com.multitts.next.model.RoleRule
import java.io.BufferedReader
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

internal object SpeakerExtractor {
    const val MAX_CHARS = 60_000
    const val MAX_BYTES = 2 * 1024 * 1024
    data class Candidate(val name: String, val count: Int)
    data class Result(val candidates: List<Candidate>, val truncated: Boolean)
    data class BookText(val text: String, val truncated: Boolean)

    private val modifiers = listOf("纷纷", "缓缓", "慢慢", "悄悄", "急忙", "连忙", "立刻", "忽然", "轻轻", "冷笑",
        "微皱", "淡淡", "轻声", "沉声", "笑着", "低声", "怒")
    private val stop = setOf("他", "她", "它", "我", "你", "您", "他们", "她们", "我们", "你们", "众人", "大家",
        "此时", "然后", "忽然", "接着", "对方", "那人", "有人", "自己", "其中", "此人", "那位", "两人", "一人",
        "不禁", "只是", "似乎", "同时", "终于", "只见", "于是", "顿时", "随后", "闻言", "这时", "却", "又")
    data class FileExtraction(val preview: BookText, val result: Result, val fullTextScanned: Boolean)

    private const val DETECTION_BYTES = 8192
    private const val LEAD_LENGTH = 10
    private val verbsByInitial = SpeechCues.verbs.groupBy { it.first() }
    private val prefixes = (stop + modifiers).filter { it.length >= 2 }.sortedByDescending { it.length }
    private val gb18030 by lazy { Charset.forName("GB18030") }

    fun extract(text: String, existing: List<RoleRule>, checkCancelled: () -> Unit = {}): Result {
        val candidates = scan(text.take(MAX_CHARS).reader().buffered(), existing, checkCancelled)
        return Result(candidates, text.length > MAX_CHARS)
    }

    private fun scan(reader: BufferedReader, existing: List<RoleRule>, checkCancelled: () -> Unit): List<Candidate> {
        val known = existing.flatMap { listOf(it.name) + it.aliases }.toHashSet()
        val counts = linkedMapOf<String, Int>()
        val lead = StringBuilder(LEAD_LENGTH)
        while (true) {
            checkCancelled()
            val value = reader.read()
            if (value < 0) break
            val char = value.toChar()
            val verb = reader.speechVerb(char)
            if (verb != null) {
                var consumedSeparator = false
                val spoken = verb in SpeechCues.strongVerbs ||
                    reader.hasQuotedSpeech(checkCancelled) { consumedSeparator = true }
                if (spoken) {
                    candidateName(lead.toString(), known)?.let { name ->
                        counts[name] = (counts[name] ?: 0) + 1
                    }
                }
                if (spoken || consumedSeparator) {
                    lead.clear()
                    continue
                }
            }
            if (char.isLetterOrDigit()) {
                if (lead.length == LEAD_LENGTH) lead.deleteCharAt(0)
                lead.append(char)
            } else {
                lead.clear()
            }
        }
        return counts.map { Candidate(it.key, it.value) }.sortedByDescending { it.count }
    }

    private fun BufferedReader.speechVerb(first: Char): String? {
        val options = verbsByInitial[first] ?: return null
        for (verb in options) {
            mark(verb.length)
            if ((1 until verb.length).all { read() == verb[it].code }) return verb
            reset()
        }
        return null
    }

    private fun BufferedReader.hasQuotedSpeech(checkCancelled: () -> Unit, onRejectedSeparator: () -> Unit): Boolean {
        var consumedSeparator = false
        fun skipSpaces() {
            while (true) {
                checkCancelled()
                mark(1)
                val char = read()
                if (char != ' '.code && char != '\t'.code && char != '\u3000'.code) {
                    reset()
                    return
                }
                consumedSeparator = true
            }
        }
        skipSpaces()
        mark(1)
        val colon = read()
        if (colon != '：'.code && colon != ':'.code) {
            reset()
            if (consumedSeparator) onRejectedSeparator()
            return false
        }
        skipSpaces()
        mark(1)
        val quote = read() in listOf('“'.code, '「'.code, '『'.code, '"'.code)
        reset()
        if (!quote) onRejectedSeparator()
        return quote
    }

    private fun candidateName(lead: String, known: Set<String>): String? {
        if (SpeechCues.isMonologue(lead)) return null
        var stem = lead
        while (stem.isNotEmpty()) {
            val suffix = modifiers.firstOrNull(stem::endsWith)
            val prefix = prefixes.firstOrNull(stem::startsWith)
            stem = when {
                suffix != null -> stem.dropLast(suffix.length)
                prefix != null -> stem.removePrefix(prefix)
                else -> break
            }
        }
        return RoleValidator.nameOrNull(stem.takeLast(4))?.takeIf { name ->
            name.length in 2..4 && name !in stop && name !in modifiers && name !in known && name.any(Char::isLetter)
        }
    }

    fun extractFile(
        input: InputStream,
        existing: List<RoleRule>,
        cacheDir: File,
        useGb18030: Boolean = false,
        checkCancelled: () -> Unit = {}
    ): FileExtraction = input.buffered().use { source ->
        if (source.isEpub(checkCancelled)) {
            val book = EpubTextExtractor.read(source, cacheDir, checkCancelled = checkCancelled)
            val result = extract(book.text, existing, checkCancelled).copy(truncated = book.truncated)
            return@use FileExtraction(book, result, fullTextScanned = false)
        }

        source.mark(DETECTION_BYTES + 1)
        val sample = source.readNBytesCompat(DETECTION_BYTES, checkCancelled)
        source.reset()
        val bom = textBom(sample)
        val charset = when {
            useGb18030 -> gb18030
            bom != null -> bom.first
            else -> detectUtf16(sample) ?: try {
                decodeWith(sample, Charsets.UTF_8, 0, sample.size == DETECTION_BYTES)
                Charsets.UTF_8
            } catch (_: CharacterCodingException) {
                gb18030
            }
        }
        repeat(bom?.second ?: 0) { source.read() }
        val reader = InputStreamReader(source, charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)).buffered()
        // Keep a bounded preview for the editor; the scanner reads past it to EOF.
        val preview = CharArray(MAX_CHARS + 1)
        try {
            reader.mark(preview.size + 1)
            var size = 0
            while (size < preview.size) {
                checkCancelled()
                val read = reader.read(preview, size, preview.size - size)
                if (read < 0) break
                size += read
            }
            reader.reset()
            val candidates = scan(reader, existing, checkCancelled)
            FileExtraction(
                BookText(String(preview, 0, minOf(size, MAX_CHARS)).trimEnd(Char::isHighSurrogate), size > MAX_CHARS),
                Result(candidates, truncated = false),
                fullTextScanned = true
            )
        } catch (error: CharacterCodingException) {
            if (bom == null && charset != gb18030) throw error
            throw BookTextException("无法识别 TXT 编码，请另存为 UTF-8 后重试")
        }
    }

    fun readBook(input: InputStream, cacheDir: File, checkCancelled: () -> Unit = {}): BookText = input.buffered().use { source ->
        if (source.isEpub(checkCancelled)) return@use EpubTextExtractor.read(source, cacheDir, checkCancelled = checkCancelled)
        val bytes = source.readNBytesCompat(MAX_BYTES + 1, checkCancelled)
        val truncated = bytes.size > MAX_BYTES
        val text = try {
            decode(if (truncated) bytes.copyOf(MAX_BYTES) else bytes, truncated)
        } catch (_: CharacterCodingException) {
            throw BookTextException("无法识别 TXT 编码，请另存为 UTF-8 后重试")
        }
        checkCancelled()
        BookText(text.take(MAX_CHARS).trimEnd(Char::isHighSurrogate), truncated || text.length > MAX_CHARS)
    }

    private fun BufferedInputStream.isEpub(checkCancelled: () -> Unit): Boolean {
        checkCancelled()
        mark(4)
        val header = readNBytesCompat(4, checkCancelled)
        reset()
        return header.size == 4 && header[0] == 0x50.toByte() && header[1] == 0x4b.toByte() &&
            ((header[2] == 3.toByte() && header[3] == 4.toByte()) || (header[2] == 5.toByte() && header[3] == 6.toByte()))
    }

    fun isStopWord(name: String): Boolean = name in stop || name in modifiers

    private fun InputStream.readNBytesCompat(limit: Int, checkCancelled: () -> Unit): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (output.size() < limit) {
            checkCancelled()
            val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun textBom(bytes: ByteArray): Pair<Charset, Int>? {
        fun has(vararg prefix: Int): Boolean = bytes.size >= prefix.size &&
            prefix.indices.all { bytes[it].toInt() and 255 == prefix[it] }
        return when {
            has(0xff, 0xfe) -> Charsets.UTF_16LE to 2
            has(0xfe, 0xff) -> Charsets.UTF_16BE to 2
            has(0xef, 0xbb, 0xbf) -> Charsets.UTF_8 to 3
            else -> null
        }
    }

    private fun decodeWith(bytes: ByteArray, charset: Charset, skip: Int, truncated: Boolean): String {
        val decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(bytes, skip, bytes.size - skip)
        if (!truncated) return decoder.decode(input).toString()
        val result = java.nio.CharBuffer.allocate(bytes.size)
        val status = decoder.decode(input, result, false)
        if (status.isError) status.throwException()
        return result.flip().toString()
    }

    internal fun decode(bytes: ByteArray, truncated: Boolean): String {
        textBom(bytes)?.let { (charset, skip) -> return decodeWith(bytes, charset, skip, truncated) }
        return try {
            decodeWith(bytes, detectUtf16(bytes) ?: Charsets.UTF_8, 0, truncated)
        } catch (_: CharacterCodingException) {
            decodeWith(bytes, gb18030, 0, truncated)
        }
    }

    private fun detectUtf16(bytes: ByteArray): Charset? {
        if (bytes.size < 8 || bytes.size % 2 != 0) return null
        val sample = minOf(bytes.size, 8192)
        fun score(bigEndian: Boolean): Int {
            var ascii = 0
            var punctuation = 0
            var controls = 0
            for (index in 0 until sample step 2) {
                val first = bytes[index].toInt() and 255
                val second = bytes[index + 1].toInt() and 255
                val char = (if (bigEndian) (first shl 8) + second else (second shl 8) + first).toChar()
                when {
                    char in "\t\r\n" || char in ' '..'~' -> ascii++
                    char in "“”「」『』，。？！：；、" -> punctuation++
                    char.isISOControl() -> controls++
                }
            }
            if (controls > 0 || (ascii < 3 && punctuation < 3)) return 0
            return ascii + punctuation * 2
        }
        val little = score(false)
        val big = score(true)
        return when {
            little >= 3 && little >= 3 * big -> Charsets.UTF_16LE
            big >= 3 && big >= 3 * little -> Charsets.UTF_16BE
            else -> null
        }
    }
}
