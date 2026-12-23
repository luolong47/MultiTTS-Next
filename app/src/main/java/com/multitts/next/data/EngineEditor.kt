package com.multitts.next.data

import com.multitts.next.model.EngineKey
import com.multitts.next.engine.CloudEngineDraft
import com.multitts.next.engine.CloudVoice
import com.multitts.next.engine.HttpEngineDraft
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.VoicePack

internal sealed interface EngineEditor {
    val packId: String?
    val saving: Boolean
    val session: Any

    data class Http(
        override val packId: String,
        val code: String,
        val draft: HttpEngineDraft,
        override val saving: Boolean = false,
        override val session: Any = Any()
    ) : EngineEditor {
        override fun toString() = "EngineEditor.Http"
    }

    data class Cloud(
        override val packId: String?,
        val draft: CloudEngineDraft,
        val voiceInput: VoiceInput = VoiceInput(),
        val remote: List<CloudVoice> = emptyList(),
        val selected: Set<String> = emptySet(),
        override val saving: Boolean = false,
        override val session: Any = Any()
    ) : EngineEditor {
        override fun toString() = "EngineEditor.Cloud"
    }

    data class VoiceInput(
        val expanded: Boolean = false,
        val code: String = "",
        val name: String = "",
        val male: Boolean = false
    )
}

internal fun EngineEditor.retainIfInstalled(
    packs: List<VoicePack>,
    engines: Map<EngineKey, EngineInfo>
): EngineEditor? {
    val id = packId ?: return this
    if (packs.none { it.packId == id }) return null
    val exists = when (this) {
        is EngineEditor.Http -> engines[EngineKey(id, code)]?.kind == EngineKind.HTTP_PLUGIN
        is EngineEditor.Cloud -> engines[EngineKey(id, "cloud_$id")]?.kind == EngineKind.CLOUD_AI
    }
    return takeIf { exists }
}
