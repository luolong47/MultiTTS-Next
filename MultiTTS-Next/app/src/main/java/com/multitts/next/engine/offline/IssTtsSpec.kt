package com.multitts.next.engine.offline

import java.io.File

internal data class IssTtsVoiceParam(
    val voiceId: Int,
    val variant: Int,
    val style: Int = 0
)

/**
 * iFlytek IssTTS offline packs (`isstts`).
 *
 * The original MultiTTS imports these packs as `isstts/xTTSRes` (variant 30) or
 * `isstts/40/xTTSRes` (variant 40, selected by a `param` ending in `,new`).
 * Pack layouts in the wild nest the resource directory a little differently,
 * so the lookup is intentionally tolerant: the variant folder is preferred and
 * a bounded scan finds `xTTSRes` anywhere under the engine directory.
 */
internal object IssTtsSpec : OfflineEngineSpec {
    override val code = "isstts"
    override val displayName = "IssTTS 离线引擎"

    const val VARIANT_30 = 30
    const val VARIANT_40 = 40

    override fun hasUsableResources(engineDir: File): Boolean =
        findResourceDir(engineDir) != null

    override fun resourceHint(): String =
        "语音包缺少 isstts 的 xTTSRes 离线资源目录（需要 .irf 模型文件）"

    fun parseParam(param: String): IssTtsVoiceParam? {
        val parts = param.split(',').map { it.trim() }
        val voiceId = parts.firstOrNull()?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val isNew = parts.drop(1).any { it.equals("new", ignoreCase = true) }
        return IssTtsVoiceParam(voiceId, if (isNew) VARIANT_40 else VARIANT_30)
    }

    fun variantFolder(variant: Int): String = if (variant == VARIANT_40) "40" else "30"

    /**
     * Finds the xTTSRes directory for [engineDir]. When [variant] is supplied
     * the matching `30`/`40` layout wins, but any usable xTTSRes is accepted as
     * a fallback so imported packs keep working when the manifest's subtype
     * does not match the folder name.
     */
    fun findResourceDir(engineDir: File, variant: Int? = null): File? {
        if (!engineDir.isDirectory) return null
        val preferredNames = buildList {
            if (variant == VARIANT_40) add("40")
            if (variant == VARIANT_30) add("30")
            if (variant == null) {
                add("40")
                add("30")
            }
        }
        for (name in preferredNames) {
            val candidate = File(engineDir, "$name/xTTSRes")
            if (candidate.isDirectory && hasModelFiles(candidate)) return candidate
        }
        File(engineDir, "xTTSRes").takeIf { it.isDirectory && hasModelFiles(it) }?.let { return it }

        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(engineDir to 0)
        var visited = 0
        var fallback: File? = null
        while (queue.isNotEmpty() && visited < MAX_SCAN_DIRS) {
            val (dir, depth) = queue.removeFirst()
            visited++
            if (depth >= MAX_SCAN_DEPTH) continue
            for (child in dir.listFiles().orEmpty()) {
                if (!child.isDirectory) continue
                if (child.name.equals("xTTSRes", ignoreCase = true) && hasModelFiles(child)) {
                    val parentName = child.parentFile?.name.orEmpty()
                    if (variant != null && parentName == variantFolder(variant)) return child
                    if (fallback == null) fallback = child
                    continue
                }
                queue.add(child to depth + 1)
            }
        }
        if (fallback != null) return fallback
        // Some packs name the directory after the variant only (isstts/30).
        if (variant != null) {
            val direct = File(engineDir, variantFolder(variant))
            if (direct.isDirectory && hasModelFiles(direct)) return direct
        }
        return null
    }

    private fun hasModelFiles(dir: File): Boolean {
        var visited = 0
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(dir to 0)
        while (queue.isNotEmpty() && visited < MAX_MODEL_SCAN) {
            val (current, depth) = queue.removeFirst()
            visited++
            for (child in current.listFiles().orEmpty()) {
                if (child.isFile) {
                    if (child.extension.equals("irf", ignoreCase = true) ||
                        child.name.endsWith(".irf", ignoreCase = true)
                    ) return true
                } else if (child.isDirectory && depth < 2) {
                    queue.add(child to depth + 1)
                }
            }
        }
        return false
    }

    private const val MAX_SCAN_DEPTH = 4
    private const val MAX_SCAN_DIRS = 600
    private const val MAX_MODEL_SCAN = 400
}
