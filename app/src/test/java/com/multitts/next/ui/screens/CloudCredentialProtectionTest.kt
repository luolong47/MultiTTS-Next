package com.multitts.next.ui.screens

import com.multitts.next.ui.components.CloudKeyClipboard
import com.multitts.next.ui.components.cloudKeyVisualTransformation
import com.multitts.next.ui.components.isCloudKeyCopyOrCut

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import java.io.File
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class CloudCredentialProtectionTest {
    @Test fun voiceDiscoveryStatusExplainsValidationAndNetworkErrorsWithoutEchoingCredentials() {
        val keys = listOf("dummy-key")
        assertEquals("拉取失败 · 请至少填写一个 API Key",
            cloudVoiceDiscoveryError(IllegalArgumentException("请至少填写一个 API Key"), keys))
        assertEquals("拉取失败 · HTTP 401 · ••••",
            cloudVoiceDiscoveryError(IOException("HTTP 401 · dummy-key"), keys))
    }

    @Test fun hiddenKeysUseComposePasswordSemantics() {
        val hidden = cloudKeyVisualTransformation(visible = false)
        assertEquals(PasswordVisualTransformation::class.java, hidden.javaClass)
        val keys = AnnotatedString("dummy-key-1\ndummy-key-2")
        assertEquals("•".repeat(keys.length), hidden.filter(keys).text.text)
        assertSame(VisualTransformation.None, cloudKeyVisualTransformation(visible = true))
    }

    @Test fun hiddenKeysAllowPasteAndSuppressClipboardWritesAndCutShortcuts() {
        val existing = AnnotatedString("existing clipboard text")
        var actual = existing
        val clipboard = object : ClipboardManager {
            override fun getText() = actual
            override fun setText(annotatedString: AnnotatedString) { actual = annotatedString }
        }
        val protectedClipboard = CloudKeyClipboard(clipboard)
        protectedClipboard.setText(AnnotatedString("dummy-key"))
        protectedClipboard.setClip(null)
        assertSame(existing, protectedClipboard.getText())
        for (key in listOf(Key.C, Key.X, Key.Insert)) assertTrue(isCloudKeyCopyOrCut(key, shortcut = true, shift = false))
        for (key in listOf(Key.V, Key.A)) assertFalse(isCloudKeyCopyOrCut(key, shortcut = true, shift = false))
        for (key in listOf(Key.Copy, Key.Cut)) assertTrue(isCloudKeyCopyOrCut(key, shortcut = false, shift = false))
        assertTrue(isCloudKeyCopyOrCut(Key.Delete, shortcut = false, shift = true))
        assertFalse(isCloudKeyCopyOrCut(Key.Delete, shortcut = false, shift = false))
    }

    @Test fun cloudBackupAndDeviceTransferExcludeCredentialDirectories() {
        val source = listOf(File("src/main"), File("app/src/main"), File("MultiTTS-Next/app/src/main"))
            .first { it.resolve("AndroidManifest.xml").isFile }
        val parser = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        val app = parser.parse(source.resolve("AndroidManifest.xml")).getElementsByTagName("application").item(0) as Element
        val android = "http://schemas.android.com/apk/res/android"
        assertEquals("false", app.getAttributeNS(android, "allowBackup"))
        val rules = app.getAttributeNS(android, "dataExtractionRules")
        assertTrue(rules.startsWith("@xml/"))
        val policy = parser.parse(source.resolve("res/xml/${rules.removePrefix("@xml/")}.xml"))
        val privateDomains = setOf("root", "file", "database", "sharedpref", "external", "device_root",
            "device_file", "device_database", "device_sharedpref")
        for (operation in listOf("cloud-backup", "device-transfer")) {
            val excludes = (policy.getElementsByTagName(operation).item(0) as Element).getElementsByTagName("exclude")
            val domains = (0 until excludes.length).map { excludes.item(it) as Element }
                .filter { it.getAttribute("path") == "." }.map { it.getAttribute("domain") }.toSet()
            assertEquals(privateDomains, domains)
        }
    }
}
