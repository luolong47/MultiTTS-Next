package com.multitts.next.engine

import android.util.Base64
import com.multitts.next.model.Speaker
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 真实讯飞配音在线合成客户端 (源自 deobf/F6/x.java 逆向协议)
 */
object XfPeiyinClient {

    private const val AES_KEY = "G%.g7\"Y&Nf^40Ee<"
    private const val SIGN_URL = "https://peiyin.xunfei.cn/web-server/1.0/works_synth_sign"
    private const val SYNTH_URL = "https://peiyin.xunfei.cn/synth"
    private const val MAX_SIGN_RESPONSE_BYTES = 64 * 1024
    // The signed protocol maps its reference setting (50) to speed=0.
    internal const val REFERENCE_SPEED = 0
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"

    fun resolveVid(speaker: Speaker): String {
        val raw = speaker.param.split(",").firstOrNull()?.trim().orEmpty()
        if (raw.startsWith("@")) {
            val opt = speaker.extendUI.firstOrNull()
            if (opt != null && opt.value.isNotBlank()) return opt.value
        }
        return raw.ifBlank { "559766770" }
    }

    internal fun synthesize(speaker: Speaker, text: String, token: DriverCancelToken, deadline: OnlineDeadline): SynthesisAudio.Encoded {
        val headers = mapOf("User-Agent" to USER_AGENT, "X-Forwarded-For" to
            "${Random.nextInt(8, 136)}.${Random.nextInt(32, 160)}.${Random.nextInt(1, 250)}.${Random.nextInt(1, 250)}")
        val vid = resolveVid(speaker)

        // Keep a common baseline across voices. The driver applies the requested tempo to the PCM.
        val volumeNorm = finiteTuning(speaker.volume, 0f..1f) * 50f
        val volumeParam = (0.4 * volumeNorm - 20.0).roundToInt()

        val md5Hex = md5(text)
        val innerJson = "{\"synth_text_hash_code\":\"$md5Hex\"}"
        val keySpec = SecretKeySpec(AES_KEY.toByteArray(StandardCharsets.UTF_8), "AES")
        val encCipher = Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
            init(Cipher.ENCRYPT_MODE, keySpec)
        }
        val reqEncryptedB64 = Base64.encodeToString(
            encCipher.doFinal(innerJson.toByteArray(StandardCharsets.UTF_8)),
            Base64.NO_WRAP
        )
        val postBody = "{\"req\":\"$reqEncryptedB64\"}"

        val signResponse = onlineRequest(SIGN_URL, token, "POST",
            headers + ("Content-Type" to "application/json"), postBody,
            limit = MAX_SIGN_RESPONSE_BYTES, deadline = deadline, discardErrorBody = true)
        if (signResponse.status !in 200..299) throw UpstreamException(signResponse.status, "讯飞签名请求失败")
        val signResp = signResponse.bytes.decodeToString()
        val decCipher = Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
            init(Cipher.DECRYPT_MODE, keySpec)
        }
        val (ts, sign) = parseSignature(signResp) { body ->
            String(decCipher.doFinal(Base64.decode(body, Base64.DEFAULT)), StandardCharsets.UTF_8)
        }

        val queryUrl = buildString {
            append(SYNTH_URL)
            append("?ts=").append(urlEnc(ts))
            append("&sign=").append(urlEnc(sign))
            append("&sid=")
            append("&vid=").append(urlEnc(vid))
            append("&volume=").append(volumeParam)
            append("&speed=").append(REFERENCE_SPEED)
            append("&content=").append(urlEnc(text))
            append("&listen=0")
        }

        val response = onlineRequest(queryUrl, token, headers = headers, deadline = deadline, discardErrorBody = true)
        if (response.status !in 200..299) throw UpstreamException(response.status, "讯飞合成请求失败")
        return requireXfAudio(response.bytes)
    }

    private fun md5(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8")

    internal fun parseSignature(response: String, decrypt: (String) -> String): Pair<String, String> = try {
        val body = (JSONObject(response).opt("body") as? String)?.takeIf { it.isNotBlank() }
            ?: throw IOException("讯飞签名响应缺少 body 字段")
        val signature = JSONObject(decrypt(body))
        val timestamp = signature.opt("time_stamp")?.takeUnless { it == JSONObject.NULL }?.toString()
        val text = signature.opt("sign_text") as? String
        if (timestamp.isNullOrBlank() || text.isNullOrBlank()) throw IOException("讯飞签名响应缺少时间戳或签名")
        timestamp to text
    } catch (_: JSONException) {
        throw IOException("讯飞签名响应格式无效")
    } catch (_: GeneralSecurityException) {
        throw IOException("讯飞签名响应无法解密")
    } catch (_: IllegalArgumentException) {
        throw IOException("讯飞签名响应编码无效")
    }

    internal fun requireXfAudio(bytes: ByteArray): SynthesisAudio.Encoded {
        val audio = detectOnlineAudio(bytes)
        if (audio == null || audio.format == SynthesisAudio.Encoding.OGG) {
            throw IOException("讯飞音频响应缺少有效的 WAV 或 MP3 文件头")
        }
        if (audio.format == SynthesisAudio.Encoding.MP3 && bytes.size < 256) {
            throw IOException("讯飞音频响应未接收完整")
        }
        return audio
    }
}
