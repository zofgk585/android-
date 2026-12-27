package com.sky.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

class SkyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        Repo.init(this)
    }
}

object Notifier {
    const val CH_STATUS = "sky_status"
    const val CH_ALERT = "sky_alert"
    const val ID_STATUS = 1
    private var alertId = 100

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val status = NotificationChannel(CH_STATUS, "连接状态", NotificationManager.IMPORTANCE_LOW).apply {
            description = "常驻显示当前节点、出口 IP 与速率"
            setShowBadge(false)
        }
        val alert = NotificationChannel(CH_ALERT, "节点告警", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "节点不可用、出口 IP 变化、自动断开时立即提醒"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 150, 250)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).build(),
            )
        }
        nm.createNotificationChannel(status)
        nm.createNotificationChannel(alert)
    }

    private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun stopIntent(ctx: Context): PendingIntent = PendingIntent.getService(
        ctx, 1, Intent(ctx, SkyVpnService::class.java).setAction(SkyVpnService.ACTION_STOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun status(ctx: Context, title: String, text: String) =
        NotificationCompat.Builder(ctx, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat_sky)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(ctx))
            .addAction(0, "断开", stopIntent(ctx))
            .build()

    fun updateStatus(ctx: Context, title: String, text: String) {
        runCatching { NotificationManagerCompat.from(ctx).notify(ID_STATUS, status(ctx, title, text)) }
    }

    fun alert(ctx: Context, title: String, text: String, withStop: Boolean) {
        VpnState.alert(title, text)
        val b = NotificationCompat.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_sky)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setAutoCancel(true)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentIntent(openApp(ctx))
        if (withStop) b.addAction(0, "断开", stopIntent(ctx))
        runCatching { NotificationManagerCompat.from(ctx).notify(alertId++, b.build()) }
    }
}
