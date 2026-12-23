package com.multitts.next.engine

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ZipEntryUtilsTest {
    @get:Rule val cache = TemporaryFolder()

    @Test fun skipsUnrelatedDataAndBoundsCombinedYamlBytes() {
        val input = zip("ignored.png" to ByteArray(17 * 1024 * 1024),
            "rules/replaces.yaml" to byteArrayOf(1, 2), "other/replaces.yaml" to byteArrayOf(3))
        val entries = ZipEntryUtils.readYamlEntries(input.inputStream(), cache.root, "replaces.yaml", 3, multiple = true)
        assertArrayEquals(byteArrayOf(1, 2), entries.getValue("rules/replaces.yaml"))
        assertArrayEquals(byteArrayOf(3), entries.getValue("other/replaces.yaml"))
        assertThrows(IllegalArgumentException::class.java) {
            ZipEntryUtils.readYamlEntries(input.inputStream(), cache.root, "replaces.yaml", 2, multiple = true)
        }
        assertTrue(cache.root.list().orEmpty().isEmpty())
    }

    @Test fun rejectsUnsafePathsAndDuplicateRoleDocuments() {
        val data = byteArrayOf(1)
        for (path in listOf("../roles.yaml", "/roles.yaml", "C:/roles.yaml", "folder\\..\\roles.yaml")) {
            assertThrows(IllegalArgumentException::class.java) {
                ZipEntryUtils.readYamlEntries(zip(path to data).inputStream(), cache.root, "roles.yaml", 32)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZipEntryUtils.readYamlEntries(zip("roles.yaml" to data, "folder/ROLES.YAML" to data).inputStream(),
                cache.root, "roles.yaml", 32)
        }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output, Charsets.UTF_8).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
