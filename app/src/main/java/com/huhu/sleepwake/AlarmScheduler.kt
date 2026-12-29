package com.huhu.sleepwake

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build

object AlarmScheduler {
    const val REQ_DETECT = 1000
    const val REQ_SAFETY = 1001
    const val REQ_DIRECT = 1002 // phone alarm at the target time when the band write fails
    const val REQ_SNOOZE = 1003
    const val REQ_AUTO_ARM = 1004
    const val KIND_AUTO_ARM = "auto_arm"
    const val KIND_DETECT = "detect"
    const val KIND_SAFETY = "safety"
    const val KIND_DIRECT = "direct"
    const val KIND_SNOOZE = "snooze"
    const val EXTRA_KIND = "kind"
    const val EXTRA_LABEL = "label"
    const val EXTRA_TARGET = "target"
    const val CHANNEL_ALARM = "sleepwake_alarm"
    const val NOTIF_ALARM = 2001

    fun canScheduleExact(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    fun schedule(ctx: Context, requestCode: Int, triggerAt: Long, kind: String, label: String) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(ctx, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_KIND, kind)
            putExtra(EXTRA_LABEL, label)
            putExtra(EXTRA_TARGET, triggerAt)
        }
        val operation = PendingIntent.getBroadcast(
            ctx, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val show = PendingIntent.getActivity(
            ctx, requestCode + 100, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, show), operation)
    }

    /** Exact, doze-safe wakeup for the receiver that starts sleep detection at the earliest time. */
    fun scheduleDetectionStart(ctx: Context, triggerAt: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(ctx, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_KIND, KIND_DETECT)
            putExtra(EXTRA_TARGET, triggerAt)
        }
        val operation = PendingIntent.getBroadcast(
            ctx, REQ_DETECT, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
    }

    /** Exact, doze-safe wakeup for the nightly auto-arm receiver (30 minutes before earliest). */
    fun scheduleAutoArm(ctx: Context, triggerAt: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(ctx, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_KIND, KIND_AUTO_ARM)
            putExtra(EXTRA_TARGET, triggerAt)
        }
        val operation = PendingIntent.getBroadcast(
            ctx, REQ_AUTO_ARM, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
    }

    fun cancel(ctx: Context, requestCode: Int) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(ctx, AlarmReceiver::class.java)
        val operation = PendingIntent.getBroadcast(
            ctx, requestCode, intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        am.cancel(operation)
        operation.cancel()
    }

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ALARM) == null) {
            val channel = NotificationChannel(CHANNEL_ALARM, "起床闹钟", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "手环备份闹钟和保底闹钟"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                // One alarm sound from the notification guarantees an audible alert even if the
                // system blocks AlarmActivity from opening; AlarmActivity then takes over looping.
                setSound(
                    RingtoneUri.defaultAlarmUri(ctx),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
                )
                enableVibration(false)
            }
            nm.createNotificationChannel(channel)
        }
    }
}

object RingtoneUri {
    fun defaultAlarmUri(ctx: Context): Uri {
        val alarm = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
        return alarm ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
            ?: android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI
    }
}
