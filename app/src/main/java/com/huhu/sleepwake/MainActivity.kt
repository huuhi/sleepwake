package com.huhu.sleepwake

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

class MainActivity : Activity() {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ticker = Handler(Looper.getMainLooper())
    private var resumed = false
    private var pendingAction: (() -> Unit)? = null

    private lateinit var dot: View
    private lateinit var tvBandStatus: TextView
    private lateinit var tvBattery: TextView
    private lateinit var tvPermBtn: TextView
    private lateinit var cardSetup: LinearLayout
    private lateinit var cardRunning: LinearLayout
    private lateinit var tvDuration: TextView
    private lateinit var tvAutoNightly: TextView
    private lateinit var tvEarliest: TextView
    private lateinit var tvLatest: TextView
    private lateinit var tvDetectLatency: TextView
    private lateinit var tvLastNote: TextView
    private lateinit var tvHeadline: TextView
    private lateinit var tvDetail: TextView
    private lateinit var tvSchedule: TextView
    private lateinit var tvStatStart: TextView
    private lateinit var tvStatWake: TextView
    private lateinit var tvStatLatest: TextView

    private val tick = object : Runnable {
        override fun run() {
            if (!resumed) return
            autoFinishStale()
            renderLive()
            ticker.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppState.init(this)
        if (AppState.legacyAlarmToCancel > 0L) {
            AlarmScheduler.cancel(this, AlarmScheduler.REQ_DETECT)
            AlarmScheduler.cancel(this, AlarmScheduler.REQ_SAFETY)
            AlarmScheduler.cancel(this, AlarmScheduler.REQ_DIRECT)
            AppState.log("已清理 0.1.0 遗留的保底闹钟安排")
            AppState.legacyAlarmToCancel = 0L
        }
        AlarmScheduler.ensureChannels(this)
        window.statusBarColor = Palette.bgTop
        window.navigationBarColor = Palette.bgBottom
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        setContentView(buildRoot())

        uiScope.launch { AppState.session.collect { render() } }
        uiScope.launch { AppState.config.collect { render() } }
        uiScope.launch { AppState.band.collect { render() } }
        render()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        autoFinishStale()
        AutoArm.catchUpOrSchedule(this)
        render()
        ticker.post(tick)
    }

    override fun onPause() {
        resumed = false
        ticker.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ main screen

    private fun buildRoot(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Palette.bgTop)
            isFillViewport = true
            clipToPadding = false
        }
        val baseTop = dp(18)
        val baseBottom = dp(28)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), baseTop, dp(20), baseBottom)
        }
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            content.setPadding(dp(20), baseTop + bars.top, dp(20), baseBottom + bars.bottom)
            insets
        }
        scroll.addView(content, android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))

        content.addView(buildHeader())
        content.addView(space(18))
        content.addView(buildDeviceBar())
        content.addView(space(14))
        content.addView(buildRunningCard())
        content.addView(buildSetupCard())
        return scroll
    }

    private fun space(heightDp: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(heightDp)) }

    private fun row(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun compactCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(15), dp(16), dp(15))
        background = roundedBg(Palette.card, 22, Palette.cardStroke)
    }

    private fun buildHeader(): View {
        val r = row()
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(label("SLEEPWAKE · BAND 9 PRO", 10.5f, Palette.gold, 0.14f, bold = true))
        left.addView(space(6))
        left.addView(title("睡够闹钟", 29f, Palette.text))
        r.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val selfTest = button("自检", compact = true)
        selfTest.setOnClickListener { runAlarmSelfTest() }
        r.addView(selfTest, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        tvPermBtn = button("权限", compact = true)
        tvPermBtn.setOnClickListener { openGuide() }
        val help = button("说明", compact = true)
        help.setOnClickListener { showHelpDialog() }
        r.addView(tvPermBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        r.addView(help, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return r
    }

    private fun buildDeviceBar(): View {
        val card = compactCard()
        val r = row()
        dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) }
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Palette.faint) }
        }
        r.addView(dot)
        tvBandStatus = title("手环未配对", 14.5f)
        r.addView(tvBandStatus)
        tvBattery = label("--%", 12f, Palette.green, bold = true).apply {
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = roundedBg(Color.parseColor("#1A5EEAD4"), 99)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) }
        }
        r.addView(tvBattery)
        r.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val test = label("测试", 13f, Palette.muted, bold = true).apply {
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener { testConnection() }
        }
        val pair = label("配对 ›", 13f, Palette.gold, bold = true).apply {
            setPadding(dp(8), dp(8), 0, dp(8))
            setOnClickListener { showPairingMenu() }
        }
        r.addView(test)
        r.addView(pair)
        card.addView(r)
        return card
    }

    private fun buildSetupCard(): View {
        cardSetup = compactCard()
        cardSetup.addView(title("今晚", 16f))
        cardSetup.addView(space(6))

        val durationRow = row().apply { setPadding(0, dp(10), 0, dp(10)) }
        durationRow.addView(body("睡够", 15f, Palette.text))
        durationRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val minus = stepButton("−")
        minus.setOnClickListener { updateConfig { it.copy(durationMin = (it.durationMin - 15).coerceIn(360, 600)) } }
        tvDuration = title("7 小时 30 分钟", 18f, Palette.gold).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(122), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val plus = stepButton("+")
        plus.setOnClickListener { updateConfig { it.copy(durationMin = (it.durationMin + 15).coerceIn(360, 600)) } }
        durationRow.addView(minus)
        durationRow.addView(tvDuration)
        durationRow.addView(plus)
        cardSetup.addView(durationRow)
        cardSetup.addView(divider())

        val (earliestRow, earliestValue) = settingRow("最早检测") { pickEarliestTime() }
        tvEarliest = earliestValue
        cardSetup.addView(earliestRow)

        val (autoRow, autoValue) = settingRow("每晚自动") { toggleAutoNightly() }
        tvAutoNightly = autoValue
        cardSetup.addView(autoRow)

        val (latestRow, latestValue) = settingRow("最晚起床") { pickLatestTime() }
        tvLatest = latestValue
        cardSetup.addView(latestRow)

        val (advancedRow, advancedValue) = settingRow("确认 / 延迟") { showAdvancedDialog() }
        tvDetectLatency = advancedValue
        cardSetup.addView(advancedRow)

        cardSetup.addView(space(12))
        val start = button("开始今晚", primary = true)
        start.textSize = 17f
        start.setOnClickListener { startSession() }
        cardSetup.addView(start, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56)))

        tvLastNote = body("", 12f, Palette.faint, 1.3f).apply {
            setPadding(0, dp(10), 0, 0)
            visibility = View.GONE
        }
        cardSetup.addView(tvLastNote)
        return cardSetup
    }

    private fun stepButton(text: String): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 20f
        setTextColor(Palette.text)
        includeFontPadding = false
        background = roundedBg(Color.parseColor("#14FFFFFF"), 12, Color.parseColor("#33FFFFFF"))
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(36))
        isClickable = true
        isFocusable = true
    }

    private fun settingRow(labelText: String, onClick: () -> Unit): Pair<View, TextView> {
        val r = row().apply {
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener { onClick() }
        }
        r.addView(body(labelText, 15f, Palette.text))
        r.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val value = title("", 16f, Palette.gold)
        r.addView(value)
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(r, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(divider().apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            })
        }
        return wrapper to value
    }

    private fun buildRunningCard(): View {
        cardRunning = compactCard()
        cardRunning.addView(label("今晚进行中", 11f, Palette.gold, 0.1f, bold = true))
        cardRunning.addView(space(8))
        tvHeadline = title("", 23f)
        cardRunning.addView(tvHeadline)
        cardRunning.addView(space(6))
        tvDetail = body("", 13.5f, Palette.muted, 1.35f)
        cardRunning.addView(tvDetail)
        cardRunning.addView(space(12))

        val stats = row()
        fun stat(caption: String): TextView {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(label(caption, 11f, Palette.faint, bold = true))
            col.addView(space(5))
            val v = title("--:--", 20f, Palette.text)
            col.addView(v)
            stats.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            return v
        }
        tvStatStart = stat("开始检测")
        tvStatWake = stat("目标起床")
        tvStatLatest = stat("最晚保底")
        cardRunning.addView(stats)
        cardRunning.addView(space(10))
        tvSchedule = label("", 12f, Palette.lavender).apply { setLineSpacing(dp(3).toFloat(), 1.25f) }
        cardRunning.addView(tvSchedule)
        cardRunning.addView(space(12))
        val stop = button("结束今晚", danger = true)
        stop.setOnClickListener { confirmStop() }
        cardRunning.addView(stop, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))
        return cardRunning
    }

    // ------------------------------------------------------------------ rendering

    private fun render() {
        val cfg = AppState.config.value
        val band = AppState.band.value
        val s = AppState.session.value

        dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(when { band.connected -> Palette.green; band.paired -> Palette.gold; else -> Palette.faint })
        }
        tvBandStatus.text = when {
            !band.paired -> "手环未配对"
            band.connected -> "手环已连接"
            band.connection == "未连接" -> "手环已配对"
            else -> band.connection
        }
        val showBattery = band.connected && band.battery != null
        tvBattery.visibility = if (showBattery) View.VISIBLE else View.GONE
        tvBattery.text = "${band.battery ?: 0}%"

        val pending = PermissionGuide.pendingCount(this)
        tvPermBtn.text = if (pending > 0) "权限 $pending" else "权限"
        tvPermBtn.setTextColor(if (pending > 0) Palette.gold else Palette.green)

        tvDuration.text = StatusText.formatHours(cfg.durationMin)
        tvEarliest.text = "%02d:%02d  ›".format(cfg.earliestHour, cfg.earliestMinute)
        tvAutoNightly.text = if (cfg.autoNightly) "已开启 · ${AutoArm.clock(cfg)}  ›" else "已关闭  ›"
        tvAutoNightly.setTextColor(if (cfg.autoNightly) Palette.gold else Palette.faint)
        tvLatest.text = "%02d:%02d  ›".format(cfg.latestHour, cfg.latestMinute)
        tvDetectLatency.text = "${cfg.confirmMin} 分 / +${cfg.latencyMin} 分  ›"

        cardSetup.visibility = if (s.running) View.GONE else View.VISIBLE
        cardRunning.visibility = if (s.running) View.VISIBLE else View.GONE
        val showNote = !s.running && s.phase != null && (s.phase == Phase.ERROR || s.phase == Phase.DONE) && !s.endNote.isNullOrBlank()
        tvLastNote.visibility = if (showNote) View.VISIBLE else View.GONE
        tvLastNote.text = if (showNote) "上次：${s.endNote}" else ""
        renderLive()
    }

    private fun renderLive() {
        val s = AppState.session.value
        if (!s.running) return
        val now = System.currentTimeMillis()
        tvHeadline.text = StatusText.headline(s, now)
        tvDetail.text = compactDetail(s, now)
        tvStatStart.text = if (s.detectStartAt > 0) TimeLogic.formatClock(s.detectStartAt) else "--:--"
        tvStatWake.text = s.wakeAt?.let { TimeLogic.formatClock(it) } ?: "--:--"
        tvStatLatest.text = TimeLogic.formatClock(s.latestWakeAt)
        tvSchedule.text = compactSchedule(s, now)
    }

    private fun compactDetail(s: SessionSnapshot, now: Long): String = when {
        s.phase == Phase.WAITING && s.detectStartAt > now + 1_500 -> "现在不用后台，到点自动开始"
        s.phase == Phase.WAITING -> "请熄屏、别放音乐、别动手机"
        s.phase == Phase.CONFIRMING -> {
            val c = s.candidateAt ?: now
            val elapsed = (now - c).coerceAtLeast(0)
            "已连续安静 ${TimeLogic.formatDuration(elapsed)} / ${s.confirmMin}:00"
        }
        s.phase == Phase.SCHEDULED && s.bandKind != null -> "手环到点自己震，之后不用后台"
        s.phase == Phase.SCHEDULED && s.backupScheduled -> "手环没写成，手机在 ${TimeLogic.formatClock(s.wakeAt ?: 0)} 直接响"
        s.phase == Phase.SCHEDULED -> "手环没写成，手机保底 ${TimeLogic.formatClock(s.latestWakeAt)} 会响"
        s.phase == Phase.LATE -> "不再写手环，手机保底 ${TimeLogic.formatClock(s.latestWakeAt)} 会响"
        else -> StatusText.detail(s, now)
    }

    private fun compactSchedule(s: SessionSnapshot, now: Long): String {
        val cutoff = s.latestWakeAt - (s.durationMin + s.latencyMin) * 60_000L
        return when {
            s.phase == Phase.WAITING && s.detectStartAt > now + 1_500 ->
                "最早 ${TimeLogic.formatClock(s.detectStartAt)} 开始 · 最晚 ${TimeLogic.formatClock(s.latestWakeAt)} 保底"
            s.phase == Phase.WAITING || s.phase == Phase.CONFIRMING ->
                "检测截止 ${TimeLogic.formatClock(cutoff)} · 保底 ${TimeLogic.formatClock(s.latestWakeAt)}"
            s.phase == Phase.SCHEDULED && s.bandKind != null ->
                (s.bandDetail ?: "手环已写入") + " · 保底 ${TimeLogic.formatClock(s.latestWakeAt)}"
            s.phase == Phase.SCHEDULED && s.backupScheduled ->
                "手环：${s.bandDetail ?: "未写入"} · 手机目标闹钟 ${TimeLogic.formatClock(s.backupAt ?: 0)}"
            s.phase == Phase.SCHEDULED ->
                "手环：${s.bandDetail ?: "未写入"} · 保底 ${TimeLogic.formatClock(s.latestWakeAt)}"
            s.phase == Phase.LATE -> "手机保底 ${TimeLogic.formatClock(s.latestWakeAt)}"
            else -> ""
        }
    }

    private fun autoFinishStale() {
        val s = AppState.session.value
        if (!s.running) return
        val now = System.currentTimeMillis()
        val end = s.wakeAt ?: s.latestWakeAt
        if (s.phase == Phase.WAITING && s.detectStartAt > now) return
        if (now > end + 15 * 60_000L) {
            AppState.patchSession {
                it.copy(
                    running = false, phase = Phase.DONE, finishedAt = now,
                    endNote = "今晚已结束（目标 ${TimeLogic.formatClock(end)}）",
                    candidateAt = null,
                )
            }
        }
    }

    private fun updateConfig(transform: (AppConfig) -> AppConfig) {
        if (AppState.session.value.running) return
        AppState.saveConfig(transform(AppState.config.value))
    }

    private fun toggleAutoNightly() {
        if (AppState.session.value.running) {
            toast("今晚进行中，先结束再改每晚自动")
            return
        }
        val turnOn = !AppState.config.value.autoNightly
        updateConfig { it.copy(autoNightly = turnOn) }
        if (turnOn) {
            val armedNow = AutoArm.catchUpOrSchedule(this)
            AppState.log("每晚自动已开启：每天 ${AutoArm.clock(AppState.config.value)} 自动安排")
            toast(if (armedNow) "已开启，今晚已自动排好" else "已开启：每天 ${AutoArm.clock(AppState.config.value)} 自动安排，不用每天点")
        } else {
            AutoArm.cancel(this)
            AppState.log("每晚自动已关闭")
            toast("已关闭每晚自动")
        }
    }

    private fun openGuide() {
        startActivity(Intent(this, PermissionGuideActivity::class.java))
    }

    private fun runAlarmSelfTest() {
        if (AlarmSelfTest.start(this)) {
            toast("30 秒后触发后台广播，约 1 分 30 秒后响铃；请熄屏等待")
        } else {
            toast("自检预约失败：请先允许精确闹钟和通知")
        }
    }

    // ------------------------------------------------------------------ dialogs

    private fun showAdvancedDialog() {
        val cfg = AppState.config.value
        val confirmOptions = arrayOf("连续安静 5 分钟才确认", "连续安静 10 分钟才确认（推荐）", "连续安静 15 分钟才确认")
        val confirmValues = intArrayOf(5, 10, 15)
        AlertDialog.Builder(this)
            .setTitle("连续安静多久确认入睡")
            .setSingleChoiceItems(confirmOptions, confirmValues.indexOf(cfg.confirmMin).coerceAtLeast(1)) { dialog, which ->
                updateConfig { it.copy(confirmMin = confirmValues[which]) }
                dialog.dismiss()
                showLatencyDialog()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showLatencyDialog() {
        val cfg = AppState.config.value
        val latencyOptions = arrayOf("0 分钟（放下就睡着）", "5 分钟", "10 分钟（推荐）", "15 分钟", "20 分钟", "25 分钟", "30 分钟（躺很久才睡着）")
        val latencyValues = intArrayOf(0, 5, 10, 15, 20, 25, 30)
        AlertDialog.Builder(this)
            .setTitle("入睡延迟校正")
            .setSingleChoiceItems(latencyOptions, latencyValues.indexOf(cfg.latencyMin).coerceAtLeast(2)) { dialog, which ->
                updateConfig { it.copy(latencyMin = latencyValues[which]) }
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showPairingMenu() {
        val items = arrayOf("导入配对文件", "手动填写 MAC + authKey", "清除配对资料")
        AlertDialog.Builder(this)
            .setTitle("手环配对")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> pickPairingFile()
                    1 -> showManualDialog()
                    else -> confirmClearPairing()
                }
            }
            .show()
    }

    private fun showHelpDialog() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(8))
        }
        fun section(title: String, text: String) {
            box.addView(label(title, 12.5f, Palette.gold, bold = true))
            box.addView(space(5))
            box.addView(body(text, 13f, Palette.muted, 1.45f))
            box.addView(space(14))
        }
        section("怎么用", "1. “每晚自动”开启后，每天会在最早检测前 30 分钟自动排好，不需要每天点“开始今晚”。\n2. 想跳过某晚：在检测开始前打开 App 点“结束今晚”，或临时关掉“每晚自动”。\n3. 到最早检测时间后熄屏、别放音乐、别动手机，连续安静 10 分钟确认入睡。\n4. 确认后自动写手环闹钟并退出；手环到点震动，最晚时间手机保底。手环写入失败时自动改成手机在目标时间直接响。")
        section("后台和通知", "不需要整晚后台。只有最早时间之后检测的 10–20 分钟会运行服务并写手环；写完即退出。\n检测期间的通知已静音、不振动、锁屏隐藏；Android 不允许前台服务完全没有通知。\n响铃时通知栏直接有“再睡 10 分钟”和“我醒了，关闭”，不用进 App 就能关掉；点通知只是打开同一个界面。")
        section("误差", "相对放下手机的时刻约晚 0–1.2 分钟（5 秒采样 + 分钟向上取整）。\n真正误差取决于放下手机后多久睡着：默认按 +10 分钟估算，可在“确认 / 延迟”里改。")
        section("自检", "右上角“自检”：30 秒后由系统闹钟触发后台广播（和每晚自动同一通道），随后后台连手环写入一个真实的测试闹钟，并在同一分钟让手机也响一次（和手机保底同一通道）。约 2–3 分钟后手环和手机同时提醒，不用睡觉、不用等熄屏 10 分钟，也不影响今晚已排的会话。铃声和震动由响铃服务直接循环播放，即使系统不弹全屏页、手机处于静音模式也会响。")
        section("限制", "• 熄屏放床头、你在床上看书不动，也会被当成安静。\n• 亮屏、放音乐、明显移动会让确认清零重来。\n• 小米运动健康占用蓝牙时手环会写失败，自动退回手机直接响。\n• 第一晚请另留一个普通闹钟。0.3.5 还没有真机整晚验证。")

        val logHeader = row()
        logHeader.addView(label("运行日志", 12.5f, Palette.gold, bold = true))
        logHeader.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val logsView = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#B9C2D6"))
            typeface = Typeface.MONOSPACE
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextIsSelectable(true)
        }
        fun fillLogs() {
            val list = AppState.logs.value
            if (list.isEmpty()) {
                logsView.text = "还没有日志。"
            } else {
                val zone = ZoneId.systemDefault()
                logsView.text = list.take(20).joinToString("\n") { e ->
                    val t = Instant.ofEpochMilli(e.at).atZone(zone)
                    "%02d:%02d:%02d  %s".format(t.hour, t.minute, t.second, e.text)
                }
            }
        }
        fillLogs()
        val clear = label("清空", 12.5f, Palette.muted, bold = true).apply {
            setPadding(dp(10), dp(4), 0, dp(4))
            setOnClickListener { AppState.clearLogs(); fillLogs() }
        }
        logHeader.addView(clear)
        box.addView(logHeader)
        box.addView(space(6))
        box.addView(logsView)

        scroll.addView(box, android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        AlertDialog.Builder(this)
            .setTitle("说明")
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .show()
    }

    // ------------------------------------------------------------------ interactions

    private fun pickEarliestTime() {
        val cfg = AppState.config.value
        TimePickerDialog(this, { _, h, m ->
            updateConfig { it.copy(earliestHour = h, earliestMinute = m) }
            AutoArm.catchUpOrSchedule(this)
        }, cfg.earliestHour, cfg.earliestMinute, true).show()
    }

    private fun pickLatestTime() {
        val cfg = AppState.config.value
        TimePickerDialog(this, { _, h, m ->
            updateConfig { it.copy(latestHour = h, latestMinute = m) }
            AutoArm.catchUpOrSchedule(this)
        }, cfg.latestHour, cfg.latestMinute, true).show()
    }

    private fun ensurePermissions(action: () -> Unit) {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) action() else {
            pendingAction = action
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSIONS) return
        val bt = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val action = pendingAction
        pendingAction = null
        if (bt) action?.invoke() else {
            toast("需要“附近设备”权限才能连接手环")
            AppState.log("未授予附近设备权限，无法连接手环")
        }
    }

    private fun startSession() {
        if (AppState.session.value.running) return
        if (PairingStore.summary(this) == null) {
            toast("先配对")
            showPairingMenu()
            return
        }
        if (!AlarmScheduler.canScheduleExact(this)) {
            toast("先在权限检查里允许精确闹钟")
            openGuide()
            return
        }
        ensurePermissions {
            SleepWakeService.start(this)
            val e = AppState.config.value
            toast("已安排，${"%02d:%02d".format(e.earliestHour, e.earliestMinute)} 前不用后台")
        }
    }

    private fun confirmStop() {
        AlertDialog.Builder(this)
            .setTitle("结束今晚？")
            .setMessage("会取消检测、手机闹钟，并尝试删除手环上的本次闹钟。")
            .setNegativeButton("继续", null)
            .setPositiveButton("结束") { _, _ ->
                SleepWakeService.requestStop(this)
                toast("正在结束")
            }
            .show()
    }

    private fun testConnection() {
        if (AppState.session.value.running) {
            toast("今晚已安排，先结束再测试")
            return
        }
        if (PairingStore.summary(this) == null) {
            showPairingMenu()
            return
        }
        ensurePermissions {
            SleepWakeService.test(this)
            toast("正在测试，成功会短震一下")
        }
    }

    private fun pickPairingFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        runCatching { startActivityForResult(intent, REQ_IMPORT) }.onFailure { toast("没有可用的文件选择器") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        runCatching {
            val text = contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(8193)
                var len = 0
                while (len < buf.size) {
                    val n = input.read(buf, len, buf.size - len)
                    if (n < 0) break
                    len += n
                }
                require(len in 1..8192) { "配对文件过大" }
                String(buf, 0, len, Charsets.UTF_8)
            } ?: error("无法读取文件")
            PairingStore.saveJson(this, text)
            AppState.refreshPairing(this)
            AppState.log("配对资料已导入：${AppState.band.value.address}")
            toast("配对资料已保存")
        }.onFailure { e ->
            toast("导入失败：${e.message ?: "格式不对"}")
            AppState.log("导入配对文件失败：${e.message ?: "格式不对"}")
        }
    }

    private fun showManualDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), 0)
        }
        val existing = PairingStore.summary(this)
        val mac = EditText(this).apply {
            hint = "蓝牙地址  AA:BB:CC:DD:EE:FF"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(existing?.first.orEmpty())
            textSize = 14f
        }
        val key = EditText(this).apply {
            hint = "authKey（32 位十六进制）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            textSize = 14f
        }
        box.addView(mac)
        box.addView(key)
        val dialog = AlertDialog.Builder(this)
            .setTitle("手动填写配对")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                runCatching {
                    PairingStore.saveManual(this, mac.text.toString(), key.text.toString())
                    AppState.refreshPairing(this)
                    AutoArm.catchUpOrSchedule(this)
                    AppState.log("已手动保存配对资料：${AppState.band.value.address}")
                    toast("配对资料已保存")
                    dialog.dismiss()
                }.onFailure { e -> toast(e.message ?: "格式不对") }
            }
        }
        dialog.show()
    }

    private fun confirmClearPairing() {
        if (PairingStore.summary(this) == null) {
            toast("还没有配对资料")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("清除配对资料？")
            .setMessage("只删除本机保存的 authKey，不会解绑手环。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清除") { _, _ ->
                PairingStore.clear(this)
                AppState.refreshPairing(this)
                AutoArm.cancel(this)
                AppState.setBand(AppState.band.value.copy(connected = false, connection = "未连接", battery = null, model = "", firmware = ""))
                AppState.log("已清除本机保存的配对资料")
            }
            .show()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val REQ_PERMISSIONS = 100
        private const val REQ_IMPORT = 101
    }
}
