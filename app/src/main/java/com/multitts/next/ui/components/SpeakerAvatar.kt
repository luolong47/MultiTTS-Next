package com.multitts.next.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.multitts.next.engine.avatarCandidates
import com.multitts.next.engine.containedFile
import com.multitts.next.model.Speaker
import com.multitts.next.ui.theme.LocalFintechColors
import com.multitts.next.ui.theme.FintechTypography
import com.multitts.next.ui.theme.FintechDimensions
import com.multitts.next.ui.theme.MaleAvatarGradient
import com.multitts.next.ui.theme.DefaultAvatarGradient
import com.multitts.next.ui.theme.FintechStroke
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val AVATAR_CACHE_LIMIT = 8 * 1024 * 1024
private const val PRELOAD_LIMIT = 200
private val StatusDotSize = 11.dp

private data class AvatarKey(
    val packId: String,
    val packRevision: String,
    val packDir: String,
    val group: String,
    val resourceDir: String,
    val avatarPath: String,
    val fileName: String
)

private val avatarCacheLock = Any()
private var currentAvatarRevisions = emptyMap<String, String>()
private val AvatarMemoryCache = object : android.util.LruCache<AvatarKey, Bitmap>(AVATAR_CACHE_LIMIT) {
    override fun sizeOf(key: AvatarKey, value: Bitmap): Int = value.allocationByteCount
}

internal fun retainCurrentSpeakerAvatars(revisions: Map<String, String>) = synchronized(avatarCacheLock) {
    if (currentAvatarRevisions == revisions) return@synchronized
    currentAvatarRevisions = revisions
    AvatarMemoryCache.snapshot().keys.forEach { key ->
        if (revisions[key.packId] != key.packRevision) AvatarMemoryCache.remove(key)
    }
}

private fun decodeSampledBitmapFromStream(
    openStream: () -> java.io.InputStream?,
    reqSizePx: Int = 128
): Bitmap? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    openStream()?.use { BitmapFactory.decodeStream(it, null, opts) }
    if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
    var inSample = 1
    val halfH = opts.outHeight / 2
    val halfW = opts.outWidth / 2
    while (halfH / inSample >= reqSizePx && halfW / inSample >= reqSizePx) {
        inSample *= 2
    }
    val finalOpts = BitmapFactory.Options().apply {
        inSampleSize = inSample
        inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
    }
    return openStream()?.use { BitmapFactory.decodeStream(it, null, finalOpts) }
}

private fun avatarCacheKey(speaker: Speaker): AvatarKey {
    val fileName = speaker.avatar.ifBlank { "${speaker.code}.png" }
    return AvatarKey(speaker.packId, speaker.packRevision, speaker.packDir, speaker.group,
        speaker.resourceDir, speaker.avatarPath, fileName)
}

private fun loadSpeakerAvatarBitmap(appContext: Context, speaker: Speaker): ImageBitmap? {
    val cacheKey = avatarCacheKey(speaker)
    AvatarMemoryCache.get(cacheKey)?.let { return it.asImageBitmap() }

    if (!speaker.packDir.startsWith("packs/")) return null
    val root = containedFile(appContext.filesDir, speaker.packDir) ?: return null
    val resourceDir = containedFile(root, speaker.resourceDir) ?: root
    val candidates = listOfNotNull(containedFile(root, speaker.avatarPath)) + avatarCandidates(resourceDir, speaker)
    for (file in candidates) {
        if (file.isFile) {
            val bmp = runCatching { decodeSampledBitmapFromStream({ file.inputStream() }) }.getOrNull()
            if (bmp != null) {
                synchronized(avatarCacheLock) {
                    if (currentAvatarRevisions[cacheKey.packId] == cacheKey.packRevision) {
                        AvatarMemoryCache.put(cacheKey, bmp)
                    }
                }
                return bmp.asImageBitmap()
            }
        }
    }
    return null
}

/**
 * 按头像键隔离状态，避免 key 变更时沿用旧位图导致串图
 */
@Composable
internal fun rememberSpeakerAvatarBitmap(speaker: Speaker): ImageBitmap? {
    val appContext = LocalContext.current.applicationContext
    val cacheKey = avatarCacheKey(speaker)
    val cachedSync = remember(cacheKey) { AvatarMemoryCache.get(cacheKey)?.asImageBitmap() }
    var avatarBitmap by remember(cacheKey) { mutableStateOf(cachedSync) }

    LaunchedEffect(cacheKey) {
        val hit = AvatarMemoryCache.get(cacheKey)
        if (hit != null) {
            avatarBitmap = hit.asImageBitmap()
        } else {
            avatarBitmap = withContext(Dispatchers.IO) {
                loadSpeakerAvatarBitmap(appContext, speaker)
            }
        }
    }
    return avatarBitmap
}

/**
 * 后台轻量预热可用声线头像缩略图，按缓存上限控制并响应协程取消
 */
suspend fun preloadSpeakerAvatars(context: Context, speakers: List<Speaker>) {
    val appContext = context.applicationContext
    withContext(Dispatchers.IO) {
        val seenKeys = HashSet<AvatarKey>(minOf(speakers.size, PRELOAD_LIMIT))
        var loaded = 0
        for (sp in speakers) {
            currentCoroutineContext().ensureActive()
            val key = avatarCacheKey(sp)
            if (!seenKeys.add(key)) continue
            if (AvatarMemoryCache.get(key) != null) continue
            if (loadSpeakerAvatarBitmap(appContext, sp) != null) {
                loaded++
                if (loaded >= PRELOAD_LIMIT) break
            }
        }
    }
}

@Composable
fun CircleSpeakerAvatar(
    speaker: Speaker,
    size: Dp = FintechDimensions.Avatar,
    modifier: Modifier = Modifier
) {
    val colors = LocalFintechColors.current
    val avatarBitmap = rememberSpeakerAvatarBitmap(speaker)

    val gradient = if (speaker.gender == 1) {
        MaleAvatarGradient
    } else {
        DefaultAvatarGradient
    }
    val dotColor = if (speaker.isOnline) colors.onlineDot else colors.offlineDot
    val initial = speaker.name.firstOrNull()?.toString() ?: "音"

    Box(modifier = modifier.size(size)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(Brush.linearGradient(gradient)),
            contentAlignment = Alignment.Center
        ) {
            if (avatarBitmap != null) {
                Image(
                    bitmap = avatarBitmap,
                    contentDescription = speaker.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = initial,
                    color = colors.onBrand,
                    fontWeight = FontWeight.Bold,
                    style = if (size <= FintechDimensions.SmallAvatar) FintechTypography.Micro else FintechTypography.CardTitle
                )
            }
        }
        Box(
            modifier = Modifier
                .size(StatusDotSize)
                .align(Alignment.BottomEnd)
                .clip(CircleShape)
                .background(dotColor)
                .border(FintechStroke.Strong, colors.surfaceWhite, CircleShape)
        )
    }
}
