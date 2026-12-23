package com.multitts.next.ui.components

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.ContextWrapper
import android.content.Intent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ReadingIntegrationTest {
    @Test
    fun openingReadingPreservesTheImportLinkAndPromptsForConfirmation() = runBlocking {
        var started: Intent? = null
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun startActivity(intent: Intent) {
                started = intent
            }
        }

        assertEquals(ReadingConnection.OPENED, connectReading(context, { error(it) }) { true })
        assertEquals(Intent.ACTION_VIEW, started?.action)
        assertEquals("legado://import/httpTTS?src=http://127.0.0.1:8774/legado", started?.dataString)
        assertEquals("请在阅读中确认导入。", ReadingConnection.OPENED.message)
    }

    @Test
    fun missingReadingCopiesTheAddressAndPromptsForOverwrite() = runBlocking {
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun startActivity(intent: Intent) {
                throw ActivityNotFoundException()
            }
        }

        assertEquals(ReadingConnection.COPIED, connectReading(context, { error(it) }) { true })
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        assertEquals("http://127.0.0.1:8774/legado", clipboard.primaryClip?.getItemAt(0)?.text)
        assertTrue(ReadingConnection.COPIED.message.contains("粘贴已复制的地址"))
    }
}
