package de.adminforge.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

object NotificationHelper {
    private const val CHANNEL_ID = "adminforge_alerts"
    // Separate, silent channel for WorkManager's expedited-work notification (Android 8-11 run
    // expedited work as a foreground service, which must show a notification).
    private const val SYNC_CHANNEL_ID = "adminforge_sync"

    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val text = LocaleHelper.onAttach(context)
            val importance = NotificationManager.IMPORTANCE_HIGH
            val channel = NotificationChannel(CHANNEL_ID, text.getString(R.string.notif_channel_name), importance).apply {
                description = text.getString(R.string.notif_channel_desc)
                setShowBadge(true)
                enableLights(true)
                enableVibration(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
            val notificationManager: NotificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
            notificationManager.createNotificationChannel(
                NotificationChannel(SYNC_CHANNEL_ID, text.getString(R.string.notif_sync_channel_name),
                    NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) }
            )
        }
    }

    fun showNotification(context: Context, title: String, message: String, targetActivity: Class<*> = MainActivity::class.java, notificationId: Int = System.currentTimeMillis().toInt()) {
        val intent = Intent(context, targetActivity).apply {
            // Bring the target screen up without wiping what the user has open (CLEAR_TASK did).
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent: PendingIntent = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val largeIcon = android.graphics.BitmapFactory.decodeResource(context.resources, R.drawable.ic_notification_custom)

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
        builder.setSmallIcon(R.drawable.ic_notification_af)
        builder.setColor(androidx.core.content.ContextCompat.getColor(context, R.color.notification_accent))
        builder.setLargeIcon(largeIcon)
        builder.setContentTitle(title)
        builder.setContentText(message)
        builder.setPriority(NotificationCompat.PRIORITY_HIGH)
        builder.setDefaults(NotificationCompat.DEFAULT_ALL)
        builder.setContentIntent(pendingIntent)
        builder.setAutoCancel(true)

        with(NotificationManagerCompat.from(context)) {
            try {
                notify(notificationId, builder.build())
            } catch (e: SecurityException) {
                // Permission not granted
            }
        }
    }

    fun createExpeditedNotification(context: Context): android.app.Notification {
        createNotificationChannel(context)
        val text = LocaleHelper.onAttach(context)
        return NotificationCompat.Builder(context, SYNC_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_af)
            .setColor(androidx.core.content.ContextCompat.getColor(context, R.color.notification_accent))
            .setContentTitle(text.getString(R.string.app_name))
            .setContentText(text.getString(R.string.notif_sync_text))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .build()
    }
}
