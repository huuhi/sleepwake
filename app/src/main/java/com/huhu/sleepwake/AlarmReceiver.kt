package com.huhu.sleepwake

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val kind = intent.getStringExtra(AlarmScheduler.EXTRA_KIND) ?: AlarmScheduler.KIND_SAFETY
        if (kind == AlarmScheduler.KIND_AUTO_ARM) {
            SleepWakeService.startAutoArm(context)
            return
        }
        if (kind == AlarmScheduler.KIND_DETECT) {
            // The earliest-time alarm: only starts the short phone-sensor detection window.
            SleepWakeService.startDetection(context)
            return
        }
        val label = intent.getStringExtra(AlarmScheduler.EXTRA_LABEL) ?: "保底起床时间到了"
        val target = intent.getLongExtra(AlarmScheduler.EXTRA_TARGET, System.currentTimeMillis())
        AlarmScheduler.ensureChannels(context)

        val full = Intent(context, AlarmActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(AlarmScheduler.EXTRA_KIND, kind)
            putExtra(AlarmScheduler.EXTRA_LABEL, label)
            putExtra(AlarmScheduler.EXTRA_TARGET, target)
        }
        val pending = PendingIntent.getActivity(
            context, 9000 + kind.hashCode(), full,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, AlarmScheduler.CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_moon)
            .setContentTitle("该起床了")
            .setContentText(label)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setFullScreenIntent(pending, true)
            .setContentIntent(pending)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.notify(AlarmScheduler.NOTIF_ALARM, notification)
        }
        runCatching { context.startActivity(full) }
    }
}
