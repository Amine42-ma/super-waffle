package com.amine.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.amine.app.MainActivity
import com.amine.app.R
import kotlinx.coroutines.flow.MutableStateFlow

/** حالة مشتركة بين الواجهة والإشعارات. */
object AppState {
    @Volatile var visible = false
    val route = MutableStateFlow<String?>(null)
}

class Notifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(PROGRESS, "تقدم البناء", NotificationManager.IMPORTANCE_LOW)
        )
        manager.createNotificationChannel(
            NotificationChannel(ALERTS, "تنبيهات أمين", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    private fun open(route: String): PendingIntent = PendingIntent.getActivity(
        context,
        route.hashCode(),
        Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_ROUTE, route)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun control(action: String, projectId: String): PendingIntent =
        PendingIntent.getForegroundService(
            context,
            (action + projectId).hashCode(),
            Intent(context, BuildService::class.java)
                .setAction(action)
                .putExtra(BuildService.EXTRA_PROJECT, projectId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun base(channel: String, title: String, text: String, route: String) =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open(route))

    fun progress(projectId: String, title: String, text: String): Notification =
        base(PROGRESS, title, text, "monitor/$projectId")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "إيقاف مؤقت", control(BuildService.ACTION_PAUSE, projectId))
            .build()

    fun update(notification: Notification) = manager.notify(PROGRESS_ID, notification)

    fun alert(
        projectId: String,
        title: String,
        text: String,
        preview: Boolean = false,
        resume: Boolean = false,
        quiet: Boolean = false
    ) {
        val route = if (preview) "preview/$projectId" else "monitor/$projectId"
        val builder = base(if (quiet) PROGRESS else ALERTS, title, text, route).setAutoCancel(true)
        if (resume) builder.addAction(0, "متابعة", control(BuildService.ACTION_RESUME, projectId))
        manager.notify(ALERT_ID, builder.build())
    }

    fun clearAlert() = manager.cancel(ALERT_ID)

    companion object {
        const val EXTRA_ROUTE = "route"
        const val PROGRESS_ID = 1
        private const val ALERT_ID = 2
        private const val PROGRESS = "progress"
        private const val ALERTS = "alerts"
    }
}
