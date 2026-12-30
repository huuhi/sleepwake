package com.huhu.sleepwake

import android.content.Context

sealed interface ArmResult {
    /** Tonight is in its detection window right now; start the foreground detection service. */
    data object DetectNow : ArmResult

    /** Detection + safety alarms are scheduled (or the window only allows a safety alarm). */
    data object Armed : ArmResult

    data class Failed(val message: String) : ArmResult
}

/**
 * Schedules tonight's safety alarm and detection alarm. Pure scheduling work (SharedPreferences +
 * AlarmManager), so it runs directly inside a BroadcastReceiver without starting a foreground
 * service — ColorOS frequently refuses background foreground-service starts from a broadcast, which
 * used to leave the whole night unarmed.
 */
object Nightly {
    fun arm(ctx: Context, fromAuto: Boolean): ArmResult {
        AppState.init(ctx)
        val cfg = AppState.config.value
        val now = System.currentTimeMillis()
        if (!AlarmScheduler.canScheduleExact(ctx)) {
            return fail(ctx, "系统未允许精确闹钟，请先在系统设置里允许“闹钟和提醒”")
        }
        val pairing = PairingStore.load(ctx) ?: return fail(ctx, "还没有导入手环配对资料")
        pairing.key.fill(0)
        val minUseful = (cfg.durationMin + cfg.latencyMin) * 60_000L
        val w = TimeLogic.computeWindow(
            now, cfg.earliestHour, cfg.earliestMinute, cfg.latestHour, cfg.latestMinute, minUseful
        )
        AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_DETECT)
        AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_DIRECT)
        AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_SNOOZE)
        val safetyOk = runCatching {
            AlarmScheduler.schedule(
                ctx, AlarmScheduler.REQ_SAFETY, w.latestWakeAt, AlarmScheduler.KIND_SAFETY,
                "最晚起床时间 ${TimeLogic.formatClock(w.latestWakeAt)} 到了（保底）"
            )
        }.isSuccess
        if (!safetyOk) return fail(ctx, "手机保底闹钟设定失败，请检查“闹钟和提醒”权限后重试")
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
            AutoArm.scheduleNext(ctx, skipUpcoming = !fromAuto)
            return ArmResult.Armed
        }
        AppState.saveSession(snap)
        AutoArm.scheduleNext(ctx, skipUpcoming = !fromAuto)
        AppState.log("手机保底闹钟已设：${TimeLogic.formatDateTime(w.latestWakeAt)}")
        if (w.detectStartAt > now + 2_000) {
            val ok = runCatching { AlarmScheduler.scheduleDetectionStart(ctx, w.detectStartAt) }.isSuccess
            if (!ok) {
                AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_SAFETY)
                return fail(ctx, "无法安排开始检测的闹钟，请检查“闹钟和提醒”权限")
            }
            AppState.log("已安排：${TimeLogic.formatDateTime(w.detectStartAt)} 开始检测；现在不需要后台运行")
            return ArmResult.Armed
        }
        AppState.log("现在就在可检测时段内，立即开始检测")
        return ArmResult.DetectNow
    }

    private fun fail(ctx: Context, message: String): ArmResult.Failed {
        AppState.log("启动失败：$message")
        AppState.saveSession(
            SessionSnapshot(
                running = false, phase = Phase.ERROR,
                finishedAt = System.currentTimeMillis(), endNote = message,
            )
        )
        AutoArm.scheduleNext(ctx)
        return ArmResult.Failed(message)
    }
}
