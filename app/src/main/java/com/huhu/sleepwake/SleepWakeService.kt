package com.huhu.sleepwake

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

class SleepWakeService : Service() {
    companion object {
        const val ACTION_START = "com.huhu.sleepwake.START"
        const val ACTION_STOP = "com.huhu.sleepwake.STOP"
        const val ACTION_TEST = "com.huhu.sleepwake.TEST"
        const val ACTION_DETECT = "com.huhu.sleepwake.DETECT"
        const val ACTION_AUTO_ARM = "com.huhu.sleepwake.AUTO_ARM"
        private const val CHANNEL_SERVICE = "sleepwake_service_v2"
        private const val NOTIF_SERVICE = 1001

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, SleepWakeService::class.java).setAction(ACTION_START))
        }

        fun startDetection(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, SleepWakeService::class.java).setAction(ACTION_DETECT))
        }

        fun startAutoArm(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, SleepWakeService::class.java).setAction(ACTION_AUTO_ARM))
        }

        fun test(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, SleepWakeService::class.java).setAction(ACTION_TEST))
        }

        fun requestStop(ctx: Context) {
            val i = Intent(ctx, SleepWakeService::class.java).setAction(ACTION_STOP)
            runCatching { ctx.startService(i) }.onFailure {
                AppState.init(ctx)
                AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_DETECT)
                AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_SAFETY)
                AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_DIRECT)
                AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_SNOOZE)
                AppState.patchSession { s -> s.copy(running = false, phase = Phase.DONE, endNote = "已结束") }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var mainJob: Job? = null
    @Volatile private var activeBand: BandSession? = null
    @Volatile private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        AppState.init(this)
        AlarmScheduler.ensureChannels(this)
        val nm = getSystemService(NotificationManager::class.java)
        if (nm?.getNotificationChannel(CHANNEL_SERVICE) == null) {
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL_SERVICE, "入睡检测状态", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "只在夜间检测入睡的十几分钟里出现；静音、锁屏隐藏"
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_SECRET
                }
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AppState.init(this)
        when (intent?.action) {
            ACTION_START -> {
                promote("准备今晚…")
                mainJob?.cancel()
                mainJob = scope.launch { beginSession(fromAuto = false) }
            }
            ACTION_AUTO_ARM -> {
                promote("自动安排今晚…")
                mainJob?.cancel()
                mainJob = scope.launch { autoArmSession() }
            }
            ACTION_DETECT -> {
                promote("正在检测入睡…")
                mainJob?.cancel()
                mainJob = scope.launch { beginDetection() }
            }
            ACTION_TEST -> {
                if (AppState.session.value.running) {
                    AppState.log("今晚会话已安排，不重复测试连接")
                    stopSelfSafely()
                    return START_NOT_STICKY
                }
                promote("正在测试手环连接…")
                mainJob?.cancel()
                mainJob = scope.launch { testConnection() }
            }
            ACTION_STOP -> {
                val previous = mainJob
                previous?.cancel()
                mainJob = scope.launch {
                    withTimeoutOrNull(1_200) { previous?.join() }
                    stopSessionCleanup()
                    stopSelfSafely()
                }
            }
            null -> {
                val s = AppState.session.value
                val now = System.currentTimeMillis()
                if (s.running && (s.phase == Phase.WAITING || s.phase == Phase.CONFIRMING) && now >= s.detectStartAt - 5_000) {
                    promote("正在检测入睡…")
                    mainJob?.cancel()
                    mainJob = scope.launch { beginDetection() }
                } else {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun promote(initial: String) {
        if (foregroundStarted) {
            updateNotification()
            return
        }
        val notification = buildServiceNotification(initial)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIF_SERVICE, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_SERVICE, notification)
        }
        foregroundStarted = true
    }

    private fun stopSelfSafely() {
        foregroundStarted = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun updateNotification() {
        if (!foregroundStarted) return
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIF_SERVICE, buildServiceNotification(null)) }
    }

    private fun buildServiceNotification(overrideText: String?): Notification {
        val s = AppState.session.value
        val title = StatusText.headline(s)
        val text = overrideText ?: StatusText.detail(s)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, SleepWakeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_moon)
            .setContentTitle("睡够闹钟 · $title")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setContentIntent(open)
        if (s.running) {
            b.addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat_moon), "停止检测", stop
                ).build()
            )
        }
        return b.build()
    }

    private fun friendly(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    // ------------------------------------------------------------------ arm tonight

    /** Entry point for the nightly 30-min-before-earliest alarm. */
    private suspend fun autoArmSession() {
        val cfg = AppState.config.value
        if (!cfg.autoNightly) {
            AppState.log("每晚自动已关闭，跳过")
            AutoArm.cancel(this)
            stopSelfSafely()
            return
        }
        val now = System.currentTimeMillis()
        if (AutoArm.isActiveSession(AppState.session.value, now)) {
            AppState.log("每晚自动：今晚已经安排过，跳过")
            AutoArm.scheduleNext(this)
            stopSelfSafely()
            return
        }
        AppState.log("每晚自动：开始安排今晚")
        beginSession(fromAuto = true)
    }

    private suspend fun beginSession(fromAuto: Boolean) {
        val cfg = AppState.config.value
        val now = System.currentTimeMillis()
        if (!AlarmScheduler.canScheduleExact(this)) {
            failStart("系统未允许精确闹钟，请先在系统设置里允许“闹钟和提醒”")
            return
        }
        val pairing = PairingStore.load(this)
        if (pairing == null) {
            failStart("还没有导入手环配对资料")
            return
        }
        pairing.key.fill(0)
        val minUseful = (cfg.durationMin + cfg.latencyMin) * 60_000L
        val w = TimeLogic.computeWindow(
            now, cfg.earliestHour, cfg.earliestMinute, cfg.latestHour, cfg.latestMinute, minUseful
        )
        AlarmScheduler.cancel(this, AlarmScheduler.REQ_DETECT)
        AlarmScheduler.cancel(this, AlarmScheduler.REQ_DIRECT)
        AlarmScheduler.cancel(this, AlarmScheduler.REQ_SNOOZE)
        val safetyOk = runCatching {
            AlarmScheduler.schedule(
                this, AlarmScheduler.REQ_SAFETY, w.latestWakeAt, AlarmScheduler.KIND_SAFETY,
                "最晚起床时间 ${TimeLogic.formatClock(w.latestWakeAt)} 到了（保底）"
            )
        }.isSuccess
        if (!safetyOk) {
            failStart("手机保底闹钟设定失败，请检查“闹钟和提醒”权限后重试")
            return
        }
        val snap = SessionSnapshot(
            running = true, phase = Phase.WAITING, armedAt = now, detectStartAt = w.detectStartAt,
            latestWakeAt = w.latestWakeAt, durationMin = cfg.durationMin, confirmMin = cfg.confirmMin,
            latencyMin = cfg.latencyMin, safetyScheduled = true,
        )
        val useful = w.latestWakeAt - w.detectStartAt >= minUseful
        if (!useful) {
            AppState.saveSession(
                snap.copy(
                    running = false, phase = Phase.DONE, finishedAt = now,
                    endNote = "时间窗不够睡满 ${StatusText.formatHours(cfg.durationMin)}，只设了 ${TimeLogic.formatClock(w.latestWakeAt)} 的保底闹钟",
                )
            )
            AppState.log("时间窗不足：${TimeLogic.formatClock(w.detectStartAt)}–${TimeLogic.formatClock(w.latestWakeAt)} 装不下 ${StatusText.formatHours(cfg.durationMin)}，不再检测；保底 ${TimeLogic.formatClock(w.latestWakeAt)}")
            AppState.log("手机保底闹钟已设：${TimeLogic.formatDateTime(w.latestWakeAt)}")
            AutoArm.scheduleNext(this, skipUpcoming = !fromAuto)
            updateNotification()
            stopSelfSafely()
            return
        }
        AppState.saveSession(snap)
        AutoArm.scheduleNext(this, skipUpcoming = !fromAuto)
        AppState.log("手机保底闹钟已设：${TimeLogic.formatDateTime(w.latestWakeAt)}")
        if (w.detectStartAt > now + 2_000) {
            val ok = runCatching { AlarmScheduler.scheduleDetectionStart(this, w.detectStartAt) }.isSuccess
            if (!ok) {
                AlarmScheduler.cancel(this, AlarmScheduler.REQ_SAFETY)
                failStart("无法安排开始检测的闹钟，请检查“闹钟和提醒”权限")
                return
            }
            AppState.log("已安排：${TimeLogic.formatDateTime(w.detectStartAt)} 开始检测；现在不需要后台运行")
            updateNotification()
            stopSelfSafely()
        } else {
            AppState.log("现在就在可检测时段内，立即开始检测")
            beginDetection()
        }
    }

    private suspend fun beginDetection() {
        val now = System.currentTimeMillis()
        var s = AppState.session.value
        if (!s.running || (s.phase != Phase.WAITING && s.phase != Phase.CONFIRMING)) {
            AppState.log("没有待检测的会话")
            stopSelfSafely()
            return
        }
        if (now < s.detectStartAt - 5_000) {
            stopSelfSafely()
            return
        }
        val cutoff = s.latestWakeAt - (s.durationMin + s.latencyMin) * 60_000L
        if (now >= cutoff) {
            AppState.patchSession {
                it.copy(
                    running = false, phase = Phase.DONE, finishedAt = now,
                    endNote = "已过有效检测时段，直接等 ${TimeLogic.formatClock(s.latestWakeAt)} 的手机保底",
                )
            }
            AppState.log("现在才开始检测也只能按保底起，停止检测；手机保底 ${TimeLogic.formatClock(s.latestWakeAt)} 仍然有效")
            stopSelfSafely()
            return
        }
        if (s.phase == Phase.CONFIRMING) {
            AppState.patchSession { it.copy(phase = Phase.WAITING, candidateAt = null) }
            s = AppState.session.value
        }
        val tracker = SleepTracker(
            PlanConfig(s.durationMin, s.latestWakeAt, s.confirmMin, s.latencyMin), s.armedAt
        )
        val pm = getSystemService(PowerManager::class.java)
        val am = getSystemService(android.media.AudioManager::class.java)
        val wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SleepWake:detect")
        val detector = PhoneSleepDetector(this)
        val text = "不要打开本应用；请熄灭屏幕、别放音乐。连续静止 ${s.confirmMin} 分钟即确认入睡，最晚检测到 ${TimeLogic.formatClock(cutoff)}。"
        AppState.log("开始检测：${TimeLogic.formatClock(now)}；$text")
        promote("正在检测入睡…")
        try {
            runCatching { wakeLock?.acquire((cutoff - now + 5 * 60_000L).coerceAtLeast(10 * 60_000L)) }
            detector.start()
            if (!detector.available) AppState.log("没有可用的加速度传感器，只能按“熄屏且无音频”判断入睡")
            while (currentCoroutineContext().isActive) {
                delay(5_000)
                val t = System.currentTimeMillis()
                val cur = AppState.session.value
                if (!cur.running) break
                if (t >= cutoff && cur.candidateAt == null) {
                    AppState.patchSession {
                        it.copy(
                            running = false, phase = Phase.DONE, finishedAt = t,
                            endNote = "再检测也只会落到保底时间，已停止检测；${TimeLogic.formatClock(cur.latestWakeAt)} 手机保底会响",
                        )
                    }
                    AppState.log("到检测截止时间 ${TimeLogic.formatClock(cutoff)} 还没确认入睡，停止检测；等 ${TimeLogic.formatClock(cur.latestWakeAt)} 手机保底")
                    break
                }
                val interactive = pm?.isInteractive ?: false
                val music = am?.isMusicActive ?: false
                val motion = detector.drain()
                val observed: Observation
                val reason: String?
                when {
                    interactive -> { observed = Observation.AWAKE; reason = "屏幕亮着" }
                    music -> { observed = Observation.AWAKE; reason = "正在播放音频" }
                    !detector.available -> { observed = Observation.ASLEEP; reason = null }
                    motion.samples < 3 -> { observed = Observation.UNKNOWN; reason = "加速度计没有数据" }
                    motion.moved -> { observed = Observation.AWAKE; reason = "检测到明显移动" }
                    else -> { observed = Observation.ASLEEP; reason = null }
                }
                val previousCandidate = AppState.session.value.candidateAt
                val result = tracker.onObservation(observed, t)
                when (val u = result.update) {
                    is TrackerUpdate.Waiting -> {
                        if (previousCandidate != null) AppState.log("确认清零：${reason ?: "状态中断"}")
                        AppState.patchSession { it.copy(phase = Phase.WAITING, candidateAt = null) }
                    }
                    is TrackerUpdate.Confirming -> {
                        if (previousCandidate == null) {
                            AppState.log("开始确认：${TimeLogic.formatClock(u.candidateAt)} 起保持息屏静止，连续 ${cur.confirmMin} 分钟")
                        }
                        AppState.patchSession { it.copy(phase = Phase.CONFIRMING, candidateAt = u.candidateAt) }
                    }
                    is TrackerUpdate.Confirmed -> {
                        if (result.newlyConfirmed) {
                            handleConfirmed(u)
                            return
                        }
                    }
                }
                updateNotification()
            }
        } finally {
            detector.stop()
            runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
        }
    }

    private suspend fun handleConfirmed(c: TrackerUpdate.Confirmed) {
        val s = AppState.session.value
        val wakeClock = TimeLogic.formatClock(c.wakeAt)
        AppState.patchSession {
            it.copy(phase = c.phase, candidateAt = null, onsetAt = c.onsetAt, wakeAt = c.wakeAt, capped = c.capped)
        }
        AppState.log(
            "确认入睡：静止起点 ${TimeLogic.formatClock(c.candidateAt)} + 延迟校正 ${s.latencyMin} 分钟 = ${TimeLogic.formatClock(c.onsetAt)}；目标 $wakeClock" +
                if (c.capped) "（被最晚保底 ${TimeLogic.formatClock(s.latestWakeAt)} 截断）" else ""
        )
        if (c.noRoom) {
            AppState.log("距最晚保底不足 2 分钟，不再写手环；手机保底 ${TimeLogic.formatClock(s.latestWakeAt)} 会响")
            updateNotification()
            stopSelfSafely()
            return
        }
        val (scheduled, error) = tryScheduleBand(c.wakeAt)
        if (scheduled != null) {
            AppState.patchSession {
                it.copy(
                    phase = Phase.SCHEDULED, bandKind = scheduled.kind, bandId = scheduled.id,
                    bandDetail = scheduled.detail, backupAt = null, backupScheduled = false,
                )
            }
            AppState.log("手环排程成功：${scheduled.detail}；手环到点自己震动，之后不用再开后台")
            AppState.log("手机保底仍保留：${TimeLogic.formatClock(s.latestWakeAt)}")
        } else {
            val msg = error ?: "手环连接失败"
            if (c.wakeAt >= s.latestWakeAt) {
                AppState.patchSession {
                    it.copy(phase = Phase.SCHEDULED, bandKind = null, bandId = null, bandDetail = "手环写入失败：$msg", backupAt = null, backupScheduled = false)
                }
                AppState.log("手环排程失败：$msg；目标就是最晚保底 ${TimeLogic.formatClock(s.latestWakeAt)}，由手机保底叫你")
            } else {
                val directOk = runCatching {
                    AlarmScheduler.schedule(
                        this, AlarmScheduler.REQ_DIRECT, c.wakeAt, AlarmScheduler.KIND_DIRECT,
                        "手环排程失败，手机 $wakeClock 直接叫你"
                    )
                }.isSuccess
                AppState.patchSession {
                    it.copy(
                        phase = Phase.SCHEDULED, bandKind = null, bandId = null, bandDetail = "手环写入失败：$msg",
                        backupAt = if (directOk) c.wakeAt else null, backupScheduled = directOk,
                    )
                }
                AppState.log(
                    if (directOk) "手环排程失败：$msg；已改设手机 $wakeClock 直接响，最晚保底 ${TimeLogic.formatClock(s.latestWakeAt)} 仍在"
                    else "手环排程失败：$msg；手机直接闹钟也没设上，只剩 ${TimeLogic.formatClock(s.latestWakeAt)} 的保底"
                )
            }
        }
        updateNotification()
        stopSelfSafely()
    }

    /** Connects only when writing the alarm, then closes the SPP connection immediately. */
    private suspend fun tryScheduleBand(wakeAt: Long): Pair<BandSchedule?, String?> {
        val pairing = PairingStore.load(this) ?: return null to "配对资料丢失"
        var lastError = "手环连接超时"
        try {
            repeat(2) { attempt ->
                val session = BandSession(
                    applicationContext, scope,
                    BandPairing(pairing.model, pairing.address, pairing.key.copyOf())
                )
                activeBand = session
                try {
                    withTimeout(35_000) { session.connect() }
                    cleanupLeftover(session)
                    val sched = withTimeout(25_000) { session.scheduleWake(Instant.ofEpochMilli(wakeAt)) }
                    return sched to null
                } catch (e: TimeoutCancellationException) {
                    lastError = "手环无响应"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = friendly(e)
                } finally {
                    activeBand = null
                    withContext(NonCancellable) { runCatching { session.close() } }
                }
                if (attempt == 0) delay(2_000)
            }
        } finally {
            pairing.key.fill(0)
        }
        return null to lastError
    }

    // ------------------------------------------------------------------ finish / stop

    private suspend fun stopSessionCleanup() {
        val snap = AppState.session.value
        AlarmScheduler.cancel(this, AlarmScheduler.REQ_DETECT)
        AlarmScheduler.cancel(this, AlarmScheduler.REQ_SAFETY)
        AlarmScheduler.cancel(this, AlarmScheduler.REQ_DIRECT)
        AlarmScheduler.cancel(this, AlarmScheduler.REQ_SNOOZE)
        val kind = snap.bandKind
        val id = snap.bandId
        if (kind != null && id != null) {
            AppState.addPendingCleanup(kind, id)
            val cleaned = cleanupBandFresh(kind, id)
            if (cleaned) {
                AppState.removePendingCleanup(kind, id)
                AppState.log("已删除手环上的本次 ${if (kind == "REMINDER") "起床日程" else "一次闹钟"} #$id")
            } else {
                AppState.log("暂时连不上手环，未删除 #$id；下次连接成功时会自动清理")
            }
        }
        if (snap.running || snap.phase == Phase.CONFIRMING || snap.phase == Phase.SCHEDULED) {
            AppState.patchSession {
                it.copy(
                    running = false, phase = Phase.DONE, finishedAt = System.currentTimeMillis(),
                    endNote = "已手动结束；检测、手环闹钟和手机闹钟都已取消",
                    bandKind = null, bandId = null, backupScheduled = false, safetyScheduled = false,
                    backupAt = null, candidateAt = null,
                )
            }
            AppState.log("已结束今晚会话")
        }
        // Ended before the next auto-arm time -> do not immediately re-arm for the same night.
        AutoArm.scheduleNext(this, skipUpcoming = true)
    }

    private suspend fun cleanupBandFresh(kind: String, id: Int): Boolean {
        val pairing = PairingStore.load(this) ?: return false
        val session = BandSession(applicationContext, scope, pairing)
        return try {
            withTimeoutOrNull(28_000) {
                session.connect()
                session.removeSchedule(kind, id)
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        } finally {
            withContext(NonCancellable) { runCatching { session.close() } }
        }
    }

    private suspend fun cleanupLeftover(session: BandSession) {
        for ((kind, id) in AppState.pendingCleanup()) {
            val ok = runCatching { withTimeoutOrNull(5_000) { session.removeSchedule(kind, id) } ?: false }.getOrDefault(false)
            if (ok) {
                AppState.removePendingCleanup(kind, id)
                AppState.log("已清理上次遗留的 ${if (kind == "REMINDER") "起床日程" else "一次闹钟"} #$id")
            }
        }
    }

    private fun failStart(message: String) {
        AppState.log("启动失败：$message")
        AppState.saveSession(SessionSnapshot(running = false, phase = Phase.ERROR, finishedAt = System.currentTimeMillis(), endNote = message))
        AutoArm.scheduleNext(this)
        updateNotification()
        stopSelfSafely()
    }

    // ------------------------------------------------------------------ test connection

    private suspend fun testConnection() {
        val pairing = PairingStore.load(this)
        if (pairing == null) {
            AppState.setConnection("未导入配对资料", false)
            AppState.log("测试连接失败：尚未导入配对资料")
            stopSelfSafely()
            return
        }
        val session = BandSession(applicationContext, scope, pairing)
        activeBand = session
        try {
            session.connect { stage -> AppState.setConnection("测试中：$stage", false) }
            val battery = session.readBattery()
            AppState.setBand(
                AppState.band.value.copy(
                    paired = true, address = pairing.address, connected = true, connection = "连接正常（测试后已断开）",
                    battery = battery, model = session.model, firmware = session.firmware, lastSeenAt = System.currentTimeMillis(),
                )
            )
            AppState.log("测试连接成功：${session.model} / ${session.firmware}，电量 ${battery ?: "?"}%")
            runCatching { session.buzz(1) }
            cleanupLeftover(session)
        } catch (e: TimeoutCancellationException) {
            AppState.setConnection("测试失败：手环无响应", false)
            AppState.log("测试连接失败：手环在约定时间内没有回应")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppState.setConnection("测试失败：${friendly(e)}", false)
            AppState.log("测试连接失败：${friendly(e)}")
        } finally {
            activeBand = null
            withContext(NonCancellable) { runCatching { session.close() } }
            AppState.setBand(AppState.band.value.copy(connected = false))
            stopSelfSafely()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
