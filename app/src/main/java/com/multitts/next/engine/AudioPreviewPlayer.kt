package com.multitts.next.engine

import android.content.Context
import android.media.MediaPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * 试听播放器。
 */
class AudioPreviewPlayer(private val context: Context) {

    private var player: MediaPlayer? = null

    suspend fun playAudio(audio: SynthesisAudio, onComplete: () -> Unit, onError: (Exception) -> Unit) {
        stop()
        val mp = MediaPlayer()
        try {
            withContext(Dispatchers.IO) {
                val encoded = when (audio) {
                    is SynthesisAudio.Encoded -> audio
                    is SynthesisAudio.Pcm16 -> SynthesisAudio.Encoded(
                        TtsRuntimeHub.encodePcm16ToWav(audio.bytes, audio.sampleRate, audio.channelCount),
                        SynthesisAudio.Encoding.WAV
                    )
                }
                val cacheFile = File.createTempFile("tts_preview_", ".${encoded.format.extension}", context.cacheDir)
                try {
                    cacheFile.writeBytes(encoded.bytes)
                    cacheFile.inputStream().use { mp.setDataSource(it.fd) }
                    mp.prepare()
                } finally {
                    cacheFile.delete()
                }
            }
            mp.setOnCompletionListener {
                if (player === mp) {
                    releaseInternal()
                    onComplete()
                }
            }
            mp.setOnErrorListener { _, what, extra ->
                if (player === mp) {
                    releaseInternal()
                    onError(IOException("MediaPlayer error ($what/$extra)"))
                }
                true
            }
            player = mp
            mp.start()
        } catch (e: CancellationException) {
            mp.release()
            throw e
        } catch (e: Exception) {
            if (player === mp) releaseInternal() else mp.release()
            onError(e)
        }
    }

    fun stop() {
        releaseInternal()
    }

    private fun releaseInternal() {
        try {
            player?.release()
        } catch (_: Exception) {
        } finally {
            player = null
        }
    }
}
