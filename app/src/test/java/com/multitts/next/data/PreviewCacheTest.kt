package com.multitts.next.data

import com.multitts.next.engine.SynthesisAudio
import com.multitts.next.model.EngineInfo
import com.multitts.next.model.EngineKind
import com.multitts.next.model.ExtendUiOption
import com.multitts.next.model.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewCacheTest {
    private val speaker = Speaker("s", "code", "Voice", group = "engine", groupName = "Engine",
        packId = "pack", packRevision = "v1", extendUI = listOf(ExtendUiOption("style", "Style", "calm", emptyMap())))
    private val engine = EngineInfo("engine", "Engine", EngineKind.ONLINE_PROTOCOL, 2)

    @Test
    fun keyIgnoresPresentationFieldsAndTracksSynthesisInputs() {
        val base = PreviewCache.Key.from(speaker, engine, listOf("text"), false)
        val decorated = speaker.copy(name = "new", avatar = "avatar.png", desc = "note", gender = 1,
            extendUI = speaker.extendUI.map { it.copy(name = "New style", candidates = mapOf("calm" to "Calm")) })
        assertEquals(base, PreviewCache.Key.from(decorated, engine.copy(note = "note", speakerCount = 55),
            listOf("text"), false))
        assertNotEquals(base, PreviewCache.Key.from(speaker.copy(speed = 1.5f), engine, listOf("text"), false))
        assertNotEquals(base, PreviewCache.Key.from(speaker, engine.copy(configJson = """{"url":"new"}"""),
            listOf("text"), false))
        assertNotEquals(base, PreviewCache.Key.from(speaker, engine, listOf("text"), true))
        assertNotEquals(base, PreviewCache.Key.from(speaker.copy(packRevision = "v2"), engine, listOf("text"), false))
    }

    @Test
    fun cloudConfigIsRepresentedByItsUtf8Sha256Fingerprint() {
        val config = """{"apiKeys":["dummy-key"],"name":"音色"}"""
        val cloud = engine.copy(kind = EngineKind.CLOUD_AI, configJson = config)
        val key = PreviewCache.Key.from(speaker, cloud, listOf("text"), false)
        assertEquals("e105948d96df0fa4e2e6c7ce31658d70d04f7a1346e344248e3f499541dab39f", key.engineConfigFingerprint)
        assertFalse(key.toString().contains("dummy-key"))
        assertTrue(key.matchesEngineConfig(config))
        assertFalse(key.matchesEngineConfig("$config "))
        assertNotEquals(key, PreviewCache.Key.from(speaker, cloud.copy(configJson = "$config "), listOf("text"), false))
        assertNull(PreviewCache.Key.from(speaker, null, listOf("text"), false).engineConfigFingerprint)
    }

    @Test
    fun invalidationOnlyEvictsTheEditedPackEngine() {
        val http = engine.copy(kind = EngineKind.HTTP_PLUGIN)
        val a = PreviewCache.Key.from(speaker, http, listOf("text"), false)
        val b = PreviewCache.Key.from(speaker.copy(packId = "other-pack"), http, listOf("text"), false)
        val otherEngine = PreviewCache.Key.from(speaker, http.copy(code = "other-engine"), listOf("text"), false)
        val audio = SynthesisAudio.Pcm16(byteArrayOf(1, 2), 24_000, 1)
        val cache = PreviewCache(maxBytes = 6)
        for (key in listOf(a, b, otherEngine)) cache.put(key, audio)

        cache.invalidateEngine(a.packId, a.engineCode)
        cache.put(a.copy(sentences = listOf("new")), audio)
        assertNull(cache[a])
        assertSame(audio, cache[b])
        assertSame(audio, cache[otherEngine])
    }

    @Test
    fun evictsByRecencyCountAndBytesAndDropsOldRevisions() {
        val cache = PreviewCache(maxEntries = 2, maxBytes = 5)
        val a = PreviewCache.Key.from(speaker, engine, listOf("a"), false)
        val b = a.copy(sentences = listOf("b"))
        val c = a.copy(sentences = listOf("c"))
        val small = SynthesisAudio.Encoded(ByteArray(2), SynthesisAudio.Encoding.MP3)
        val large = small.copy(bytes = ByteArray(4))
        cache.put(a, small)
        cache.put(b, small)
        assertSame(small, cache[a])
        cache.put(c, small)
        assertNull(cache[b])
        cache.put(c, large)
        assertNull(cache[a])
        assertSame(large, cache[c])
        cache.put(c, large.copy(bytes = ByteArray(6)))
        assertSame(large, cache[c])
        cache.retainCurrentPacks(mapOf("pack" to "v2"))
        assertNull(cache[c])
    }
}
