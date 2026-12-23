package com.multitts.next.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory

internal class BookTextException(message: String) : IOException(message)

internal object EpubTextExtractor {
    private const val CONTAINER = "META-INF/container.xml"
    private const val MAX_ENTRIES = 100_000
    private const val MAX_ARCHIVE_BYTES = 128L * 1024 * 1024
    private const val MAX_PACKAGE_ITEMS = 4_000
    private const val MAX_PATH_BYTES = 1024
    private const val MAX_PACKAGE_PATH_BYTES = 256 * 1024
    private const val MAX_ENTRY_BYTES = 2 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 24 * 1024 * 1024
    private const val MAX_RATIO = 250L
    private const val RATIO_MIN_BYTES = 64 * 1024

    fun read(input: InputStream, cacheDir: File, maxChars: Int = SpeakerExtractor.MAX_CHARS,
        checkCancelled: () -> Unit = {}): SpeakerExtractor.BookText {
        require(maxChars > 0)
        try {
            return input.use { stream ->
                val temp = File.createTempFile("role-epub-", ".zip", cacheDir)
                try {
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var remaining = MAX_ARCHIVE_BYTES
                        while (remaining > 0) {
                            checkCancelled()
                            val count = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            remaining -= count
                        }
                        if (remaining == 0L) {
                            checkCancelled()
                            if (stream.read() != -1) throw BookTextException("EPUB 文件超过 128 MiB")
                        }
                    }
                    checkCancelled()
                    ZipFile(temp).use { zip -> readBook(zip, maxChars, checkCancelled) }
                } finally {
                    temp.delete()
                }
            }
        } catch (error: BookTextException) {
            throw error
        } catch (_: IOException) {
            checkCancelled()
            throw BookTextException("EPUB 文件损坏或无法读取")
        } catch (_: IllegalArgumentException) {
            checkCancelled()
            throw BookTextException("EPUB 文件包含无效条目")
        }
    }

    private fun readBook(zip: ZipFile, maxChars: Int, checkCancelled: () -> Unit): SpeakerExtractor.BookText {
        if (zip.size() > MAX_ENTRIES) throw BookTextException("EPUB 的 ZIP 条目超过 100,000 个")
        val entries = linkedMapOf<String, ZipEntry>()
        val directory = zip.entries()
        while (directory.hasMoreElements()) {
            checkCancelled()
            val entry = directory.nextElement()
            val name = entry.name
            if (entry.isDirectory || name.endsWith('\\') || name.length > MAX_PATH_BYTES) continue
            val path = safePath(name)?.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_PATH_BYTES } ?: continue
            if (path == CONTAINER || path.endsWith(".opf", ignoreCase = true) || htmlPath(path)) {
                entries.putIfAbsent(path, entry)
            }
        }

        val reader = BoundedEntries(zip, checkCancelled)
        val packagePath = entries[CONTAINER]?.let { containerPackage(reader.read(it), checkCancelled) }
        val spine = packagePath?.let { path -> entries[path]?.let { packageChapters(path, reader.read(it), checkCancelled) } }
        val ordered = spine.orEmpty().filter(entries::containsKey).ifEmpty {
            entries.keys.filter(::htmlPath).sortedWith { left, right ->
                checkCancelled()
                comparePaths(left, right)
            }
        }
        val text = StringBuilder()
        for (path in ordered) {
            checkCancelled()
            val chapter = EpubHtml.text(decodeChapter(reader.read(entries.getValue(path))), maxChars, checkCancelled)
            if (appendChapter(text, chapter, maxChars)) return bookText(text, maxChars, true)
        }
        if (text.isBlank()) throw BookTextException("EPUB 中没有可提取的正文")
        return bookText(text, maxChars, false)
    }
    private fun appendChapter(text: StringBuilder, chapter: String, maxChars: Int): Boolean {
        if (chapter.isBlank()) return false
        if (text.isNotEmpty()) text.append('\n')
        text.append(chapter, 0, minOf(chapter.length, (maxChars - text.length).coerceAtLeast(0)))
        return text.length >= maxChars
    }

    private fun bookText(text: StringBuilder, maxChars: Int, truncated: Boolean) =
        SpeakerExtractor.BookText(text.toString().take(maxChars).trimEnd().trimEnd(Char::isHighSurrogate), truncated)

    private fun decodeChapter(data: ByteArray): String = try {
        SpeakerExtractor.decode(data, false)
    } catch (_: java.nio.charset.CharacterCodingException) {
        data.decodeToString()
    }

    private fun containerPackage(data: ByteArray, checkCancelled: () -> Unit): String? {
        var packagePath: String? = null
        return if (parseMetadata(data, "container", checkCancelled) { parser ->
                if (parser.depth == 3 && parser.name == "rootfile" && packagePath == null) {
                    val path = parser.getAttributeValue(null, "full-path").orEmpty()
                    checkPathLength(path)
                    packagePath = safePath(path)
                        ?.takeIf { it.endsWith(".opf", ignoreCase = true) }
                }
            }) packagePath else null
    }

    private fun packageChapters(path: String, data: ByteArray, checkCancelled: () -> Unit): List<String>? {
        val manifest = mutableMapOf<String, String>()
        val spine = mutableListOf<String>()
        var section = ""
        var items = 0
        var pathBytes = 0
        val valid = parseMetadata(data, "package", checkCancelled) { parser ->
            if (parser.depth == 2) section = parser.name
            if (parser.depth != 3) return@parseMetadata
            val manifestItem = section == "manifest" && parser.name == "item"
            val spineItem = section == "spine" && parser.name == "itemref"
            if ((manifestItem || spineItem) && ++items > MAX_PACKAGE_ITEMS) {
                throw BookTextException("EPUB 的 OPF 清单和书脊条目合计超过 4,000 个")
            }
            if (manifestItem) {
                val id = parser.getAttributeValue(null, "id")
                val href = parser.getAttributeValue(null, "href")
                if (href != null) resolveHref(path, href)?.let { resolved ->
                    pathBytes += checkPathLength(resolved)
                    if (pathBytes > MAX_PACKAGE_PATH_BYTES) throw BookTextException("EPUB 的 OPF 路径总量超过 256 KiB")
                    if (id != null && htmlPath(resolved)) manifest[id] = resolved
                }
            }
            if (spineItem) {
                parser.getAttributeValue(null, "idref")?.let(spine::add)
            }
        }
        return if (valid) spine.mapNotNull(manifest::get).distinct().takeIf { it.isNotEmpty() } else null
    }

    private fun parseMetadata(data: ByteArray, root: String, checkCancelled: () -> Unit,
        onTag: (XmlPullParser) -> Unit): Boolean {
        return try {
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            parser.setInput(ByteArrayInputStream(data), null)
            var foundRoot = false
            while (true) {
                checkCancelled()
                when (parser.nextToken()) {
                    XmlPullParser.END_DOCUMENT -> break
                    XmlPullParser.DOCDECL -> return false
                    XmlPullParser.START_TAG -> {
                        if (parser.depth == 1) {
                            if (foundRoot || parser.name != root) return false
                            foundRoot = true
                        }
                        if (parser.depth > 128) return false
                        onTag(parser)
                    }
                }
            }
            foundRoot
        } catch (_: XmlPullParserException) {
            false
        } catch (error: BookTextException) {
            throw error
        } catch (_: IOException) {
            false
        }
    }

    private fun resolveHref(opf: String, href: String): String? {
        checkPathLength(href)
        val uri = runCatching { URI(href.replace(" ", "%20")) }.getOrNull() ?: return null
        if (uri.isAbsolute || uri.rawAuthority != null || uri.rawQuery != null) return null
        val relative = uri.path?.takeIf { it.isNotBlank() && !it.startsWith('/') && '\\' !in it } ?: return null
        val resolved = opf.substringBeforeLast('/', "").split('/').filter(String::isNotEmpty).toMutableList()
        for (part in relative.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (resolved.isEmpty()) return null else resolved.removeAt(resolved.lastIndex)
                else -> resolved.add(part)
            }
        }
        return safePath(resolved.joinToString("/"))
    }

    private fun checkPathLength(path: String): Int {
        val bytes = if (path.length <= MAX_PATH_BYTES) path.toByteArray(Charsets.UTF_8).size else MAX_PATH_BYTES + 1
        if (bytes > MAX_PATH_BYTES) throw BookTextException("EPUB 的元数据路径超过 1,024 字节")
        return bytes
    }

    private fun safePath(raw: String): String? {
        val path = raw.replace('\\', '/')
        if (path.startsWith('/') || ':' in path || '\u0000' in path) return null
        val segments = path.split('/')
        if (".." in segments) return null
        return segments.filter { it.isNotEmpty() && it != "." }.joinToString("/").ifEmpty { null }
    }

    private fun htmlPath(path: String) = path.substringAfterLast('.', "").lowercase() in setOf("xhtml", "html", "htm")

    private fun comparePaths(left: String, right: String): Int {
        var a = 0
        var b = 0
        while (a < left.length && b < right.length) {
            if (left[a] in '0'..'9' && right[b] in '0'..'9') {
                val endA = left.digitEnd(a)
                val endB = right.digitEnd(b)
                val digitsA = left.substring(a, endA).trimStart('0')
                val digitsB = right.substring(b, endB).trimStart('0')
                val order = digitsA.length.compareTo(digitsB.length).takeIf { it != 0 } ?: digitsA.compareTo(digitsB)
                if (order != 0) return order
                a = endA
                b = endB
            } else {
                val order = left[a++].lowercaseChar().compareTo(right[b++].lowercaseChar())
                if (order != 0) return order
            }
        }
        val remaining = (left.length - a).compareTo(right.length - b)
        return if (remaining != 0) remaining else left.compareTo(right)
    }

    private fun String.digitEnd(start: Int): Int {
        var end = start
        while (end < length && this[end] in '0'..'9') end++
        return end
    }

    private class BoundedEntries(private val zip: ZipFile, private val checkCancelled: () -> Unit) {
        private var total = 0L
        private val buffer = ByteArray(8192)

        fun read(entry: ZipEntry): ByteArray {
            checkSize(entry.size)
            checkRatio(entry.size, entry.compressedSize)
            val data = ByteArrayOutputStream()
            val crc = CRC32()
            zip.getInputStream(entry).use { stream ->
                var size = 0L
                while (true) {
                    checkCancelled()
                    val wanted = minOf(buffer.size.toLong(), MAX_ENTRY_BYTES - size + 1, MAX_TOTAL_BYTES - total + 1)
                    val count = stream.read(buffer, 0, wanted.toInt())
                    if (count < 0) break
                    size += count
                    checkSize(size)
                    checkRatio(size, entry.compressedSize)
                    data.write(buffer, 0, count)
                    crc.update(buffer, 0, count)
                }
                if (size != entry.size || crc.value != entry.crc) throw BookTextException("EPUB 的 ZIP 条目校验失败")
                total += size
            }
            return data.toByteArray()
        }

        private fun checkSize(size: Long) {
            if (size > MAX_ENTRY_BYTES) throw BookTextException("EPUB 单个 ZIP 条目解压后超过 2 MiB")
            if (size > MAX_TOTAL_BYTES - total) throw BookTextException("EPUB 的文本总解压大小超过 24 MiB")
        }

        private fun checkRatio(size: Long, compressed: Long) {
            if (size >= RATIO_MIN_BYTES && compressed in 1..MAX_ENTRY_BYTES.toLong() && size > compressed * MAX_RATIO) {
                throw BookTextException("EPUB 的 ZIP 条目压缩比异常")
            }
        }
    }
}
