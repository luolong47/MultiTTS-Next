package com.multitts.next.ui.components

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

private const val READING_URL = "http://127.0.0.1:8774/legado"

internal enum class ReadingConnection(val message: String) {
    OPENED("请在阅读中确认导入。"),
    COPIED("请在阅读中粘贴已复制的地址并导入。"),
    SYSTEM_TTS("请在系统设置中选择 MultiTTS Next。"),
    SYSTEM_SETTINGS("请在系统设置中搜索「文字转语音」，并选择 MultiTTS Next。")
}

internal fun openSystemTtsSettings(context: Context, onMessage: (String) -> Unit): ReadingConnection? {
    if (context.tryOpen(Intent("com.android.settings.TTS_SETTINGS"))) return ReadingConnection.SYSTEM_TTS
    if (context.tryOpen(Intent(Settings.ACTION_SETTINGS))) return ReadingConnection.SYSTEM_SETTINGS
    onMessage("无法打开系统 TTS 设置")
    return null
}

internal suspend fun connectReading(
    context: Context,
    onMessage: (String) -> Unit,
    ensureForwardRunning: suspend () -> Boolean
): ReadingConnection? {
    if (!ensureForwardRunning()) {
        onMessage("HTTP 转发未能启动，请稍后重试")
        return null
    }
    val deepLink = Uri.parse("legado://import/httpTTS?src=$READING_URL")
    if (context.tryOpen(Intent(Intent.ACTION_VIEW, deepLink))) return ReadingConnection.OPENED

    val clipboard = context.getSystemService(ClipboardManager::class.java)
    if (clipboard == null) {
        onMessage("未检测到阅读 App，无法复制配置地址")
        return null
    }
    clipboard.setPrimaryClip(ClipData.newPlainText("阅读配置地址", READING_URL))
    return ReadingConnection.COPIED
}

private fun Context.tryOpen(intent: Intent): Boolean = try {
    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
