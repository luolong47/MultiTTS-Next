package com.multitts.next.data

import com.multitts.next.engine.SynthesisAudio
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.Speaker
import java.security.MessageDigest

internal class PreviewCache(
    private val maxEntries: Int = 24,
    private val maxBytes: Int = 15 * 1024 * 1024
) {
    data class Key(
        val speakerId: String,
        val packId: String,
        val packRevision: String,
        val engineCode: String,
        val engineKind: EngineKind?,
        val engineConfigFingerprint: String?,
        val param: String,
        val sampleRate: Int,
        val resourceDir: String,
        val speed: Float,
        val pitch: Float,
        val volume: Float,
        val styles: List<Pair<String, String>>,
        val sentences: List<String>,
        val trimSilence: Boolean
    ) {
        fun matchesEngineConfig(configJson: String?): Boolean =
            engineConfigFingerprint == configJson?.let(::sha256Fingerprint)

        companion object {
            fun from(speaker: Speaker, engine: EngineInfo?, sentences: List<String>, trimSilence: Boolean) = Key(
                speaker.id, speaker.packId, speaker.packRevision, engine?.code ?: speaker.group, engine?.kind,
                engine?.configJson?.let(::sha256Fingerprint), speaker.param, speaker.sampleRate, speaker.resourceDir,
                speaker.speed, speaker.pitch, speaker.volume, speaker.extendUI.map { it.code to it.value },
                sentences, trimSilence
            )

            private fun sha256Fingerprint(value: String): String = MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }

    private data class Entry(val audio: SynthesisAudio, val bytes: Int)

    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)
    private var totalBytes = 0L

    @Synchronized
    operator fun get(key: Key): SynthesisAudio? = entries[key]?.audio

    @Synchronized
    fun put(key: Key, audio: SynthesisAudio) {
        val bytes = when (audio) {
            is SynthesisAudio.Pcm16 -> audio.bytes.size
            is SynthesisAudio.Encoded -> audio.bytes.size
        }
        if (bytes == 0 || bytes > maxBytes) return
        totalBytes += bytes - (entries.put(key, Entry(audio, bytes))?.bytes ?: 0)
        val oldest = entries.values.iterator()
        while (totalBytes > maxBytes || entries.size > maxEntries) {
            totalBytes -= oldest.next().bytes
            oldest.remove()
        }
    }

    @Synchronized
    fun retainCurrentPacks(revisions: Map<String, String>) {
        entries.entries.removeAll { (key, entry) ->
            (revisions[key.packId] != key.packRevision).also { stale ->
                if (stale) totalBytes -= entry.bytes
            }
        }
    }

    @Synchronized
    fun invalidateEngine(packId: String, code: String) {
        entries.entries.removeAll { (key, entry) ->
            (key.packId == packId && key.engineCode == code).also { stale -> if (stale) totalBytes -= entry.bytes }
        }
    }

    @Synchronized
    fun remove(key: Key) {
        totalBytes -= entries.remove(key)?.bytes ?: 0
    }
}
