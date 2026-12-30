package com.huhu.sleepwake

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Owns the actual ringing: looping alarm sound on the alarm stream, vibration and a wake lock.
 * It runs independently of AlarmActivity, so an alarm is audible even when the system refuses to
 * launch the activity from the background (it only shows a heads-up notification instead) or the
 * phone is in silent mode (notification channel sounds get muted, direct alarm-stream playback
 * does not).
 */
class AlarmRingService : Service() {
    companion object {
        const val ACTION_RING = "com.huhu.sleepwake.RING"
        const val ACTION_STOP = "com.huhu.sleepwake.RING_STOP"
        const val ACTION_SNOOZE = "com.huhu.sleepwake.RING_SNOOZE"
        private const val NOTIF_RING = AlarmScheduler.NOTIF_ALARM

        fun start(ctx: Context, kind: String, label: String, target: Long) {
            val i = Intent(ctx, AlarmRingService::class.java).setAction(ACTION_RING)
                .putExtra(AlarmScheduler.EXTRA_KIND, kind)
                .putExtra(AlarmScheduler.EXTRA_LABEL, label)
                .putExtra(AlarmScheduler.EXTRA_TARGET, target)
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, AlarmRingService::class.java)) }
        }
    }

    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var kind: String = AlarmScheduler.KIND_SAFETY
    private var label: String = "起床时间到了"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val realAlarm = kind != AlarmScheduler.KIND_TEST_RING
            stopRinging()
            // Dismissing a real alarm ends tonight's session and cancels its remaining alarms.
            if (realAlarm) SleepWakeService.requestStop(this)
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SNOOZE) {
            val realAlarm = kind != AlarmScheduler.KIND_TEST_RING
            stopRinging()
            if (realAlarm && AlarmScheduler.canScheduleExact(this)) {
                runCatching {
                    AlarmScheduler.schedule(
                        this, AlarmScheduler.REQ_SNOOZE, System.currentTimeMillis() + 10 * 60_000L,
                        AlarmScheduler.KIND_SNOOZE, "贪睡结束：$label"
                    )
                }
            }
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }
        kind = intent?.getStringExtra(AlarmScheduler.EXTRA_KIND) ?: AlarmScheduler.KIND_SAFETY
        label = intent?.getStringExtra(AlarmScheduler.EXTRA_LABEL) ?: "起床时间到了"
        val target = intent?.getLongExtra(AlarmScheduler.EXTRA_TARGET, System.currentTimeMillis())
            ?: System.currentTimeMillis()
        AlarmScheduler.ensureChannels(this)
        val notification = buildNotification(kind, label, target)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_RING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_RING, notification)
        }
        if (player == null) startRinging()
        return START_NOT_STICKY
    }

    private fun buildNotification(kind: String, label: String, target: Long): Notification {
        val full = Intent(this, AlarmActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(AlarmScheduler.EXTRA_KIND, kind)
            putExtra(AlarmScheduler.EXTRA_LABEL, label)
            putExtra(AlarmScheduler.EXTRA_TARGET, target)
        }
        val pending = PendingIntent.getActivity(
            this, 9000 + kind.hashCode(), full,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, AlarmRingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snooze = PendingIntent.getService(
            this, 3, Intent(this, AlarmRingService::class.java).setAction(ACTION_SNOOZE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val icon = android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat_moon)
        val b = Notification.Builder(this, AlarmScheduler.CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_moon)
            .setContentTitle(if (kind == AlarmScheduler.KIND_TEST_RING) "闹钟自检" else "该起床了")
            .setContentText(label)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setFullScreenIntent(pending, true)
            .setContentIntent(pending)
            .setOngoing(true)
            .setAutoCancel(false)
        // Dismiss / snooze straight from the notification shade, no need to open the app.
        if (kind != AlarmScheduler.KIND_TEST_RING) {
            b.addAction(Notification.Action.Builder(icon, "再睡 10 分钟", snooze).build())
        }
        b.addAction(Notification.Action.Builder(icon, "我醒了，关闭", stop).build())
        return b.build()
    }

    private fun startRinging() {
        runCatching {
            val am = getSystemService(AudioManager::class.java)
            am?.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            val p = MediaPlayer()
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            p.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            p.setDataSource(this, RingtoneUri.defaultAlarmUri(this))
            p.isLooping = true
            p.prepare()
            p.start()
            player = p
        }
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SleepWake:ring")?.apply {
                acquire(15 * 60_000L)
            }
        }
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 500, 700, 500, 1200), 0))
            vibrator = vib
        }
    }

    private fun stopRinging() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        stopRinging()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }
}
