package com.multitts.next.service

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

internal const val TTS_NOTIFICATION_CHANNEL_ID = "multitts_tts_keepalive"

internal fun canShowTtsNotifications(context: Context): Boolean =
    (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED) &&
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        !isTtsNotificationChannelBlocked(context)

internal fun isTtsNotificationChannelBlocked(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    val manager = context.getSystemService(NotificationManager::class.java)
    return manager.getNotificationChannel(TTS_NOTIFICATION_CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE
}
