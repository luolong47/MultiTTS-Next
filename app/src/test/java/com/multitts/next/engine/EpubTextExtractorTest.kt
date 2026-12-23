package com.multitts.next.engine

import android.app.Application
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class EpubTextExtractorTest {
    @get:Rule val cache = TemporaryFolder()

    @Test fun followsNamespaceAwareSpineAndResolvesRelativeChapterPaths() {
        val epub = archive {
            add("OPS/chapters/10.xhtml", "<p>开篇</p>")
            add("OPS/chapters/2.html", "<p>第二幕</p>")
            add("OPS/extra.htm", "目录")
            add("OPS/meta/book.opf", packageXml)
            add("META-INF/container.xml", containerXml)
        }
        assertEquals("开篇\n第二幕", SpeakerExtractor.readBook(epub, cache.root).text)
    }

    @Test fun missingOrMalformedMetadataFallsBackToNaturalOrder() {
        for (metadata in listOf(null, "<container", containerXml,
            """<!DOCTYPE container SYSTEM "urn:example:external"><container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""")) {
            val epub = archive {
                metadata?.let { add("META-INF/container.xml", it) }
                add("book.opf", "<package><manifest><item id='reversed' href='10.xhtml'/></manifest><spine><itemref idref='reversed'/></spine></package>")
                add("OPS/meta/book.opf", "<package><manifest>")
                add("10.xhtml", "十")
                add("2.HTML", "二")
                add("1.htm", "一")
            }
            assertEquals("一\n二\n十", read(epub).text)
        }
    }

    @Test fun stripsMarkupPreservesParagraphsAndDecodesEntitiesOnce() {
        val epub = archive {
            add("content.xhtml", """<html><head><title>题名</title></head><body>
                <SCRIPT>if (a < b) { '</scripted>' }</SCRIPT><style>.hidden { color: red }</style>
                <!-- 评论 --><p data-label="1 > 0">林&nbsp;动<em>说</em>：&quot;&lt;试&gt;&amp;&apos;&quot;</p>
                <div>&#20013;&#x6587;<br/>&#x1F600; &amp;lt;</div></body></html>""")
        }
        assertEquals("林 动说：\"<试>&'\"\n中文\n😀 &lt;", read(epub).text)
    }

    @Test fun ignoresTraversalAbsoluteAndWindowsPaths() {
        val epub = archive {
            for (name in listOf("../outside.xhtml", "OPS/../outside.htm", "/absolute.html", "C:/absolute.html",
                "OPS\\..\\outside.xhtml", "\\\\server\\outside.xhtml")) add(name, "不可进入正文")
            add("OPS/inside.xhtml", "保留正文")
        }
        assertEquals("保留正文", read(epub).text)
    }

    @Test fun acceptsZip64EntryCountAndReadsOnlySpineChapters() {
        val epub = archive {
            repeat(65_536) { add("assets/$it", "") }
            add("OPS/chapters/10.xhtml", "<p>开篇</p>")
            add("OPS/chapters/2.html", "<p>第二幕</p>")
            add("OPS/meta/book.opf", packageXml)
            add("META-INF/container.xml", containerXml)
        }
        assertEquals("开篇\n第二幕", read(epub).text)
    }

    @Test fun acceptsArchiveAtByteLimitAndRejectsOneExtraByte() {
        val source = cache.newFile()
        val directory = cache.newFolder()
        val emptyArchiveSize = archive {
            stored("image.jpg", ByteArray(0))
            add("content.xhtml", "正文")
        }.available()
        val assetSize = 128 * MIB - emptyArchiveSize
        val chunk = ByteArray(8192)
        val blocks = assetSize / chunk.size
        val remainder = assetSize % chunk.size
        val checksum = CRC32().apply {
            repeat(blocks) { update(chunk) }
            update(chunk, 0, remainder)
        }
        ZipOutputStream(source.outputStream(), Charsets.UTF_8).use { zip ->
            zip.putNextEntry(ZipEntry("image.jpg").apply {
                method = ZipEntry.STORED
                size = assetSize.toLong()
                crc = checksum.value
            })
            repeat(blocks) { zip.write(chunk) }
            zip.write(chunk, 0, remainder)
            zip.closeEntry()
            zip.add("content.xhtml", "正文")
        }
        assertEquals(128L * MIB, source.length())
        val book = EpubTextExtractor.read(source.inputStream(), directory)
        assertEquals("正文", book.text)
        assertFalse(book.truncated)
        val oversized = SequenceInputStream(source.inputStream(), ByteArrayInputStream(byteArrayOf(0)))
        assertEquals("EPUB 文件超过 128 MiB", assertThrows(BookTextException::class.java) {
            EpubTextExtractor.read(oversized, directory)
        }.message)
        assertTrue(directory.list().orEmpty().isEmpty())
    }

    @Test fun rejectsSingleAndCumulativeInflatedLimits() {
        val oversized = archive { stored("too-large.xhtml", ByteArray(2 * MIB + 1)) }
        assertTrue(assertThrows(BookTextException::class.java) { read(oversized) }.message!!.contains("2 MiB"))
        val total = archive {
            val bytes = "<!--${"a".repeat(2 * MIB - 7)}-->".toByteArray(Charsets.UTF_8)
            repeat(12) { stored("chapter$it.xhtml", bytes) }
            add("last.xhtml", "正文")
        }
        assertTrue(assertThrows(BookTextException::class.java) { read(total) }.message!!.contains("24 MiB"))
    }

    @Test fun rejectsAbnormalCompressionRatioForSelectedEntries() {
        val epub = archive { add("repeat.html", "a".repeat(MIB)) }
        assertEquals("EPUB 的 ZIP 条目压缩比异常",
            assertThrows(BookTextException::class.java) { read(epub) }.message)
    }

    @Test fun readsLateMetadataAndSpineOrderAroundLargeAssetsAndStopsBeforeInflatingLaterChapter() {
        val epub = archive {
            stored("OPS/chapters/2.html", ByteArray(2 * MIB + 1))
            val asset = ByteArray(13 * MIB)
            stored("OPS/illustration.jpg", asset)
            add("OPS/chapters/10.xhtml", "<p>正文${"甲".repeat(60_000)}</p>", compressed = false)
            stored("OPS/embedded.otf", asset)
            add("OPS/meta/book.opf", packageXml)
            add("META-INF/container.xml", containerXml)
        }
        val text = read(epub)
        assertTrue(text.truncated)
        assertEquals(60_000, text.text.length)
        assertTrue(text.text.startsWith("正文"))
        assertTrue(cache.root.list().orEmpty().isEmpty())
    }

    @Test fun rejectsExcessManifestAndSpineItemsCombined() {
        val manifest = "<item id='same' href='chapter.xhtml'/>".repeat(2_000)
        val spine = "<itemref idref='same'/>".repeat(2_001)
        assertPackageLimit(manifest, spine, "4,000")
    }

    @Test fun rejectsOversizedNormalizedPath() {
        val prefix = "深".repeat(330)
        val opf = "$prefix/book.opf"
        val epub = archive {
            add("META-INF/container.xml", "<container><rootfiles><rootfile full-path='$opf'/></rootfiles></container>")
            add(opf, "<package><manifest><item id='a' href='${"字".repeat(30)}.xhtml'/></manifest></package>")
        }
        assertTrue(assertThrows(BookTextException::class.java) { read(epub) }.message!!.contains("1,024 字节"))
    }

    @Test fun rejectsCumulativeNormalizedUtf8PathBytes() {
        val manifest = "<item id='same' href='../chapters/${"字".repeat(250)}.xhtml'/>".repeat(350)
        assertPackageLimit(manifest, "<itemref idref='same'/>", "256 KiB")
    }

    @Test fun detectsPlainTxtAndChecksCancellationWhileReading() {
        val text = "PK 开头仍是文本\n林动说道：“走吧。”"
        assertEquals(text, SpeakerExtractor.readBook(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), cache.root).text)
        val epub = archive { stored("large.html", ByteArray(MIB)) }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            EpubTextExtractor.read(epub, cache.root) { if (++checks == 7) throw CancellationException() }
        }
        assertTrue(epub.available() > MIB / 2)
        assertTrue(cache.root.list().orEmpty().isEmpty())
    }

    private fun read(input: InputStream) = EpubTextExtractor.read(input, cache.root)

    private fun assertPackageLimit(manifest: String, spine: String, message: String) {
        val epub = archive {
            add("META-INF/container.xml", containerXml)
            add("OPS/meta/book.opf", "<package><manifest>$manifest</manifest><spine>$spine</spine></package>", compressed = false)
            add("chapter.xhtml", "不应降级读取")
        }
        assertTrue(assertThrows(BookTextException::class.java) { read(epub) }.message!!.contains(message))
    }

    private fun archive(entries: ZipOutputStream.() -> Unit): ByteArrayInputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes, Charsets.UTF_8).use(entries)
        return ByteArrayInputStream(bytes.toByteArray())
    }

    private fun ZipOutputStream.add(path: String, text: String, compressed: Boolean = true) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (!compressed) return stored(path, bytes)
        putNextEntry(ZipEntry(path))
        write(bytes)
        closeEntry()
    }

    private fun ZipOutputStream.stored(path: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(path).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            crc = CRC32().apply { update(bytes) }.value
        })
        write(bytes)
        closeEntry()
    }

    private companion object {
        const val MIB = 1024 * 1024
        const val containerXml = """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>
            <rootfile full-path="OPS/meta/book.opf" media-type="application/oebps-package+xml"/>
        </rootfiles></container>"""
        const val packageXml = """<package xmlns="http://www.idpf.org/2007/opf"><manifest>
            <item id="second" href="../chapters/2.html#text" media-type="text/html"/>
            <item id="first" href="../chapters/%31%30.xhtml" media-type="application/xhtml+xml"/>
        </manifest><spine><itemref idref="first"/><itemref idref="second"/></spine></package>"""
    }
}
