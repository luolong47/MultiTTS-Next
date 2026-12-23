package com.multitts.next.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipException
import java.util.zip.ZipFile

internal object ZipEntryUtils {
    private const val MAX_ARCHIVE_BYTES = 16L * 1024 * 1024
    private const val MAX_ENTRIES = 256

    fun hasZipHeader(input: java.io.BufferedInputStream): Boolean {
        input.mark(2)
        val zip = input.read() == 'P'.code && input.read() == 'K'.code
        input.reset()
        return zip
    }

    fun readYamlEntries(
        input: InputStream,
        cacheDir: File?,
        filename: String,
        maxYamlBytes: Long,
        multiple: Boolean = false,
        checkCancelled: () -> Unit = {}
    ): Map<String, ByteArray> {
        val temp = File.createTempFile("yaml-import-", ".zip", cacheDir)
        try {
            temp.outputStream().use {
                copyBounded(input, it, MAX_ARCHIVE_BYTES, "ZIP 文件超出大小限制", checkCancelled)
            }
            return ZipFile(temp, Charsets.UTF_8).use { zip ->
                require(zip.size() <= MAX_ENTRIES) { "ZIP 条目超过 $MAX_ENTRIES 个" }
                val files = linkedMapOf<String, ByteArray>()
                var remaining = maxYamlBytes
                for (entry in zip.entries()) {
                    checkCancelled()
                    val path = entry.name.replace('\\', '/')
                    require(!path.startsWith('/') && ':' !in path &&
                        '\u0000' !in path && ".." !in path.split('/')) { "ZIP 包含不安全的路径" }
                    if (entry.isDirectory || !path.substringAfterLast('/').equals(filename, true)) continue
                    val normalized = path.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")
                    require(normalized !in files && (multiple || files.isEmpty())) { "ZIP 包含重复的 $filename" }
                    val message = "ZIP 中的 $filename 超出解压大小限制"
                    require(entry.size in 0..remaining) { message }
                    val bytes = ByteArrayOutputStream()
                    zip.getInputStream(entry).use { copyBounded(it, bytes, remaining, message, checkCancelled) }
                    val data = bytes.toByteArray()
                    require(data.size.toLong() == entry.size && CRC32().apply { update(data) }.value == entry.crc) {
                        "ZIP 条目损坏：$normalized"
                    }
                    remaining -= data.size
                    files[normalized] = data
                }
                require(files.isNotEmpty()) { "ZIP 中找不到 $filename" }
                files
            }
        } catch (error: ZipException) {
            throw IllegalArgumentException("ZIP 格式或文件名编码异常", error)
        } finally {
            temp.delete()
        }
    }

    fun copyBounded(
        input: InputStream, output: OutputStream, limit: Long, error: String,
        checkCancelled: () -> Unit = {}
    ) {
        val buffer = ByteArray(8192)
        var remaining = limit
        while (true) {
            checkCancelled()
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining + 1).toInt())
            if (count < 0) return
            require(count <= remaining) { error }
            output.write(buffer, 0, count)
            remaining -= count
        }
    }
}
