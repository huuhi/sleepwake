package com.huhu.sleepwake

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build

object AlarmScheduler {
    const val REQ_DETECT = 1000
    const val REQ_SAFETY = 1001
    const val REQ_DIRECT = 1002 // phone alarm at the target time when the band write fails
    const val REQ_SNOOZE = 1003
    const val REQ_AUTO_ARM = 1004
    const val REQ_TEST_ARM = 1005
    const val REQ_TEST_RING = 1006
    const val KIND_AUTO_ARM = "auto_arm"
    const val KIND_DETECT = "detect"
    const val KIND_SAFETY = "safety"
    const val KIND_DIRECT = "direct"
    const val KIND_SNOOZE = "snooze"
    const val KIND_TEST_ARM = "test_arm"
    const val KIND_TEST_RING = "test_ring"
    const val EXTRA_KIND = "kind"
    const val EXTRA_LABEL = "label"
    const val EXTRA_TARGET = "target"
    // New id on purpose: old "sleepwake_alarm" channels kept their first-created settings forever.
    const val CHANNEL_ALARM = "sleepwake_ringing"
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
        am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent(ctx, requestCode)), operation)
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
        am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent(ctx, REQ_DETECT)), operation)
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
        am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent(ctx, REQ_AUTO_ARM)), operation)
    }

    /** Self-test step 1: background broadcast that must run without any foreground service. */
    fun scheduleTestArm(ctx: Context, triggerAt: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(ctx, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_KIND, KIND_TEST_ARM)
            putExtra(EXTRA_TARGET, triggerAt)
        }
        val operation = PendingIntent.getBroadcast(
            ctx, REQ_TEST_ARM, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent(ctx, REQ_TEST_ARM)), operation)
    }

    /** Self-test step 2: the same alarm-clock path the phone safety alarm uses. */
    fun scheduleTestRing(ctx: Context, triggerAt: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(ctx, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_KIND, KIND_TEST_RING)
            putExtra(EXTRA_LABEL, "闹钟自检：手环与手机同时提醒，点“我醒了”关闭")
            putExtra(EXTRA_TARGET, triggerAt)
        }
        val operation = PendingIntent.getBroadcast(
            ctx, REQ_TEST_RING, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent(ctx, REQ_TEST_RING)), operation)
    }

    private fun showIntent(ctx: Context, requestCode: Int): PendingIntent = PendingIntent.getActivity(
        ctx, requestCode + 100, Intent(ctx, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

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
                description = "响铃时的全屏闹钟页；铃声和震动由响铃服务循环播放"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                // Silent on purpose: AlarmRingService plays the alarm stream directly, which also
                // keeps working when the phone is in silent mode (channel sounds get muted there).
                setSound(null, null)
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
