package com.multitts.next.engine.offline

import com.multitts.next.engine.containedFile
import java.io.File

internal data class BaiduOfflineVoiceParam(
    val modelId: String,
    val packageName: String,
    val extName: String? = null,
    val style: String? = null,
    val textName: String? = null
)

/**
 * Baidu offline TTS packs (`bdetts`).
 *
 * Community packs keep Baidu SDK model data under `bdetts/<modelId>/`, e.g.
 * `bdetts/90013/acoustic/duxiaoxiao.voc.dat` together with `text.dat` and
 * `licence.dat`. The speaker `param` is `modelId,packageName[,extName[,style[,textName]]]`.
 */
internal object BaiduOfflineSpec : OfflineEngineSpec {
    override val code = "bdetts"
    override val displayName = "BDeTTS 离线引擎"

    override fun hasUsableResources(engineDir: File): Boolean {
        if (!engineDir.isDirectory) return false
        var visited = 0
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(engineDir to 0)
        while (queue.isNotEmpty() && visited < MAX_SCAN) {
            val (dir, depth) = queue.removeFirst()
            visited++
            for (child in dir.listFiles().orEmpty()) {
                if (child.isFile) {
                    if (child.name.endsWith(".voc.dat", ignoreCase = true)) return true
                } else if (child.isDirectory && depth < 4) {
                    queue.add(child to depth + 1)
                }
            }
        }
        return false
    }

    override fun resourceHint(): String =
        "语音包缺少 BDeTTS 离线模型（bdetts/<id>/acoustic/*.voc.dat、text.dat、licence.dat）"

    fun parseParam(param: String): BaiduOfflineVoiceParam {
        val parts = param.split(',').map { it.trim() }
        val modelId = parts.getOrNull(0).orEmpty().ifEmpty { DEFAULT_MODEL_ID }
        val packageName = parts.getOrNull(1).orEmpty().ifEmpty { defaultPackage(modelId) }
        return BaiduOfflineVoiceParam(
            modelId = modelId,
            packageName = packageName,
            extName = parts.getOrNull(2)?.takeIf { it.isNotEmpty() },
            style = parts.getOrNull(3)?.takeIf { it.isNotEmpty() },
            textName = parts.getOrNull(4)?.takeIf { it.isNotEmpty() }
        )
    }

    fun defaultPackage(modelId: String): String = when (modelId) {
        "90013" -> "com.baidu.BaiduMap"
        "6082724" -> "com.baidu.searchbox.tts.plugin"
        else -> "com.baidu.BaiduMap"
    }

    fun isSupportedVariant(modelId: String): Boolean = modelId in setOf("6082724", "90013", "9294715")

    /**
     * Locates the `bdetts/<modelId>` directory inside the pack.
     */
    fun resolveModelDir(packRoot: File, resourceDir: String, modelId: String): File? {
        val engineDir = if (resourceDir.isBlank()) packRoot
        else containedFile(packRoot, resourceDir) ?: packRoot
        File(engineDir, modelId).takeIf { it.isDirectory }?.let { return it }
        File(packRoot, "bdetts/$modelId").takeIf { it.isDirectory }?.let { return it }
        File(packRoot, modelId).takeIf { it.isDirectory }?.let { return it }
        var visited = 0
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(packRoot to 0)
        while (queue.isNotEmpty() && visited < MAX_SCAN) {
            val (dir, depth) = queue.removeFirst()
            visited++
            if (dir.name == modelId && dir.isDirectory) return dir
            if (depth >= 4) continue
            dir.listFiles().orEmpty().filter { it.isDirectory }.forEach { queue.add(it to depth + 1) }
        }
        return null
    }

    private const val DEFAULT_MODEL_ID = "90013"
    private const val MAX_SCAN = 600
}
