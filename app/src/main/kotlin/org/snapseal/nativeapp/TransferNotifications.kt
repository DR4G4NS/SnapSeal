package org.snapseal.nativeapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings

internal const val DOWNLOAD_PROGRESS = "transfers"
internal const val DOWNLOAD_COMPLETE = "completed"

internal fun Context.prepareDownloadChannels() {
    getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
        NotificationChannel(DOWNLOAD_PROGRESS, uiText("Progreso de descarga"), NotificationManager.IMPORTANCE_LOW),
        NotificationChannel(DOWNLOAD_COMPLETE, uiText("Descargas completadas"), NotificationManager.IMPORTANCE_LOW)
    ))
}

internal fun Context.notificationPreferences(channel: String? = null) =
    Intent(if (channel == null) Settings.ACTION_APP_NOTIFICATION_SETTINGS else Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        .apply { if (channel != null) putExtra(Settings.EXTRA_CHANNEL_ID, channel) }

internal fun Context.transferDestination(action: String, id: String? = null) =
    Intent(this, MainActivity::class.java).setAction("$packageName.$action")
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .setIdentifier(id)

internal fun Context.transferLink(intent: Intent): PendingIntent =
    PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

// A private file only leads to the locked vault. Public notifications carry a queue ID,
// never a playable URI, remote URL or an instruction to share/play a file.
internal fun Context.completedDestination(task: Transfer) = if (task.privateDownload)
    transferDestination("VAULT") else transferDestination("FILES", task.id)

internal fun Context.completedNotification(task: Transfer): Notification {
    val target = transferLink(completedDestination(task))
    return Notification.Builder(this, DOWNLOAD_COMPLETE)
        .setSmallIcon(R.drawable.ic_download)
        .setContentTitle(uiText("Descarga completada"))
        .setContentText(if (task.privateDownload) uiText("Descarga privada") else task.title)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setContentIntent(target)
        .apply {
            if (!task.privateDownload) addAction(Notification.Action.Builder(null,
                uiText("Mostrar en Mis archivos"), target).build())
        }
        .setAutoCancel(true).build()
}
