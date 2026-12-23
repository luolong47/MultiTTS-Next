package com.multitts.next.ui.components

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.multitts.next.engine.RuntimeLog
import com.multitts.next.engine.RuntimeLogExport
import com.multitts.next.engine.formatRuntimeLogExport
import com.multitts.next.model.LogEntry
import java.io.File
import java.io.IOException
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SHARE_UNAVAILABLE = "暂无可用的分享应用，请选择「保存到本地」"

internal fun snapshotRuntimeLogs(context: Context, logs: List<LogEntry>): RuntimeLogExport {
    val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    return formatRuntimeLogExport(logs.toList(), Date(), version, Build.VERSION.RELEASE, Build.MODEL)
}

internal suspend fun shareRuntimeLogs(context: Context, export: RuntimeLogExport, onMessage: (String) -> Unit) {
    try {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        if (send.resolveActivity(context.packageManager) == null) {
            onMessage(SHARE_UNAVAILABLE)
            return
        }
        val file = withContext(Dispatchers.IO) {
            val folder = File(context.cacheDir, "logs")
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("无法创建日志缓存目录")
            folder.listFiles().orEmpty().forEach {
                if (it.isFile && it.name.startsWith("multitts-log-") && it.extension == "txt" && !it.delete()) {
                    throw IOException("无法清理旧日志文件")
                }
            }
            File(folder, export.fileName).apply { writeText(export.text, Charsets.UTF_8) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.logfiles", file)
        send.putExtra(Intent.EXTRA_STREAM, uri)
        send.clipData = ClipData.newRawUri(export.fileName, uri)
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "分享日志文件"))
    } catch (_: ActivityNotFoundException) {
        onMessage(SHARE_UNAVAILABLE)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        RuntimeLog.failure("LogExport", "分享日志失败", e)
        onMessage("分享日志失败，请尝试保存到本地")
    }
}

@Composable
internal fun rememberRuntimeLogSaver(onMessage: (String) -> Unit): (RuntimeLogExport) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingText by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = pendingText
        pendingText = null
        if (uri != null && text != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val output = context.contentResolver.openOutputStream(uri, "wt")
                            ?: throw IOException("无法打开目标文件")
                        output.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
                    }
                    onMessage("日志已保存")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    RuntimeLog.failure("LogExport", "保存日志失败", e)
                    onMessage("保存日志失败")
                }
            }
        }
    }
    return { export ->
        pendingText = export.text
        try {
            picker.launch(export.fileName)
        } catch (e: ActivityNotFoundException) {
            pendingText = null
            RuntimeLog.failure("LogExport", "打开本地保存界面失败", e)
            onMessage("设备没有可用的文件保存应用")
        }
    }
}
