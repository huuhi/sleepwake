package com.huhu.sleepwake

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.ZoneId

class AlarmActivity : Activity() {
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val startPlayer = Runnable { startPlayerLoop() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        val kind = intent.getStringExtra(AlarmScheduler.EXTRA_KIND) ?: AlarmScheduler.KIND_SAFETY
        val label = intent.getStringExtra(AlarmScheduler.EXTRA_LABEL) ?: "起床时间到了"
        val target = intent.getLongExtra(AlarmScheduler.EXTRA_TARGET, System.currentTimeMillis())
        setContentView(buildView(kind, label, target))
        startRinging()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun pill(text: String, bg: Int, fg: Int): TextView = TextView(this).apply {
        this.text = text
        setTextColor(fg)
        textSize = 13f
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(7), dp(14), dp(7))
        background = GradientDrawable().apply { cornerRadius = dp(99).toFloat(); setColor(bg) }
    }

    private fun actionButton(text: String, bg: Int, fg: Int, stroke: Int? = null): Button = Button(this).apply {
        this.text = text
        setTextColor(fg)
        textSize = 17f
        isAllCaps = false
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(bg)
            if (stroke != null) setStroke(dp(1), stroke)
        }
        stateListAnimator = null
    }

    private fun buildView(kind: String, label: String, target: Long): View {
        val root = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor("#0B1020"), Color.parseColor("#1B1535"), Color.parseColor("#2A1B3D")))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(48), dp(28), dp(34))
        }
        root.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val tagText = when (kind) {
            AlarmScheduler.KIND_DIRECT -> "手机直接闹钟"
            AlarmScheduler.KIND_SNOOZE -> "再睡 10 分钟"
            else -> "最晚起床保底闹钟"
        }
        box.addView(pill("睡够闹钟 · $tagText", Color.parseColor("#33FFFFFF"), Color.parseColor("#E9D5FF")))
        box.addView(View(this), LinearLayout.LayoutParams(1, dp(54)))

        val time = TimeLogic.formatClock(target, ZoneId.systemDefault())
        box.addView(TextView(this).apply {
            text = time
            setTextColor(Color.WHITE)
            textSize = 74f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.CENTER
        })
        box.addView(TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#F5D0FE"))
            textSize = 19f
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        })
        box.addView(TextView(this).apply {
            text = if (kind == AlarmScheduler.KIND_DIRECT) "手环闹钟没写成，手机在目标时间直接叫你。"
            else "到点了。起床后点下面按钮关闭铃声。"
            setTextColor(Color.parseColor("#B8B5C9"))
            textSize = 14f
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(dp(8), dp(16), dp(8), 0)
        })

        box.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        val dismiss = actionButton("我醒了，关闭闹钟", Color.parseColor("#FFE4A8"), Color.parseColor("#2A1B0A"))
        box.addView(dismiss, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(60)))
        dismiss.setOnClickListener { dismissAlarm() }

        val snooze = actionButton("再睡 10 分钟", Color.TRANSPARENT, Color.WHITE, Color.parseColor("#66FFFFFF"))
        box.addView(snooze, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54)).apply { topMargin = dp(12) })
        snooze.setOnClickListener { snoozeAlarm(label) }
        return root
    }

    private fun startRinging() {
        // Vibrate immediately. The notification channel already played one alarm sound; wait a
        // moment so the looping player takes over instead of doubling the first seconds.
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 500, 700, 500, 1200), 0))
            vibrator = vib
        }
        handler.removeCallbacks(startPlayer)
        handler.postDelayed(startPlayer, 2_200)
    }

    private fun startPlayerLoop() {
        if (isFinishing || isDestroyed) return
        runCatching {
            val am = getSystemService(AudioManager::class.java)
            am?.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            val player = MediaPlayer()
            player.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            )
            player.setDataSource(this, RingtoneUri.defaultAlarmUri(this))
            player.isLooping = true
            player.prepare()
            player.start()
            this.player = player
        }
    }

    private fun stopRinging() {
        handler.removeCallbacks(startPlayer)
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(AlarmScheduler.NOTIF_ALARM) }
    }

    private fun dismissAlarm() {
        stopRinging()
        SleepWakeService.requestStop(this)
        finish()
    }

    private fun snoozeAlarm(label: String) {
        stopRinging()
        val at = System.currentTimeMillis() + 10 * 60_000L
        if (AlarmScheduler.canScheduleExact(this)) {
            runCatching {
                AlarmScheduler.schedule(this, AlarmScheduler.REQ_SNOOZE, at, AlarmScheduler.KIND_SNOOZE, "贪睡结束：$label")
            }.onFailure { android.widget.Toast.makeText(this, "贪睡闹钟设定失败", android.widget.Toast.LENGTH_LONG).show() }
        } else {
            android.widget.Toast.makeText(this, "没有精确闹钟权限，贪睡未设定", android.widget.Toast.LENGTH_LONG).show()
        }
        finish()
    }

    override fun onDestroy() {
        stopRinging()
        super.onDestroy()
    }
}
