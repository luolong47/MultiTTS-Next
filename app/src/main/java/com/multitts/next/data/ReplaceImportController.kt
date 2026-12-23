package com.multitts.next.data

import android.content.Context
import android.net.Uri
import com.multitts.next.data.storage.VoiceStore
import com.multitts.next.engine.LegacyReplacementTranslator
import com.multitts.next.engine.RuntimeLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ReplaceImportController(
    private val context: Context,
    private val store: VoiceStore,
    private val scope: CoroutineScope,
    private val notify: (String) -> Unit
) {
    data class State(val busy: Boolean = false, val preview: ReplaceImportPreview? = null)

    private val form = MutableStateFlow(State())
    val state = form.asStateFlow()

    fun previewReplaceImport(uri: Uri) {
        if (form.value.busy) return
        form.update { it.copy(busy = true, preview = null) }
        launch("读取待导入的替换规则") {
            try {
                val preview = withContext(Dispatchers.IO) {
                    val drafts = checkNotNull(context.contentResolver.openInputStream(uri)) {
                        "无法打开规则文件"
                    }.use { LegacyReplacementTranslator.read(it, context.cacheDir) }
                    val snapshot = store.snapshot()
                    ReplaceImportPreview.build(drafts, snapshot.replaces, snapshot.replaceGroups)
                }
                form.update { it.copy(preview = preview) }
            } finally {
                form.update { it.copy(busy = false) }
            }
        }
    }

    internal fun confirmReplaceImport(selection: ReplaceImportSelection) {
        val state = form.value
        if (state.busy) return
        val preview = state.preview ?: return
        if (selection.count == 0) return
        form.update { it.copy(busy = true) }
        launch("导入替换规则") {
            try {
                val applied = store.importReplaces(preview, selection)
                val invalid = applied.added.count { it.error != null } + applied.overwritten.count { it.error != null }
                val suffix = buildString {
                    if (invalid > 0) append("，$invalid 条有错误的规则已停用")
                    if (applied.rejectedCount > 0) append("，已拒绝 ${applied.rejectedCount} 条超长规则")
                }
                form.update { it.copy(preview = null) }
                notify("已新增 ${applied.added.size} 条，覆盖 ${applied.overwritten.size} 条，" +
                    "跳过 ${applied.skippedCount} 条$suffix")
            } finally {
                form.update { it.copy(busy = false) }
            }
        }
    }

    fun dismissReplaceImport() {
        form.update { if (it.busy) it else it.copy(preview = null) }
    }

    fun exportReplaces(uri: Uri) = launch("导出替换规则") {
        val snapshot = store.snapshot()
        if (snapshot.replaces.none { it.packId == null }) {
            notify("没有可导出的全局替换规则")
            return@launch
        }
        withContext(Dispatchers.IO) {
            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) {
                "无法打开导出文件"
            }.use { LegacyReplacementTranslator.writeZip(it, snapshot.replaces, snapshot.replaceGroups) }
        }
        notify("替换规则已导出")
    }

    private fun launch(action: String, block: suspend () -> Unit): Unit {
        scope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                RuntimeLog.failure("Replace", "${action}失败", error)
                notify("${action}失败：${error.message ?: "未知错误"}")
            }
        }
    }
}
