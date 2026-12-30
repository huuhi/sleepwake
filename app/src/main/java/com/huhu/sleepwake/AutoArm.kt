package com.huhu.sleepwake

import android.content.Context
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Nightly auto-arming. 30 minutes before the "earliest detection" time, a system alarm wakes the
 * app just long enough to schedule tonight's detection alarm + phone safety alarm, then exit.
 */
object AutoArm {
    private const val LEAD_MS = 30 * 60_000L
    private const val SKIP_WINDOW_MS = 2 * 60 * 60_000L
    private const val PREFS = "sleepwake_autoarm"
    private const val KEY_SKIPPED_NIGHT = "skipped_night"
    private const val KEY_LAST_LOGGED = "last_logged_at"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun clock(cfg: AppConfig): String {
        val t = LocalTime.of(cfg.earliestHour, cfg.earliestMinute).minusMinutes(30)
        return "%02d:%02d".format(t.hour, t.minute)
    }

    private fun autoArmOn(date: java.time.LocalDate, cfg: AppConfig, zone: ZoneId): Long =
        date.atTime(cfg.earliestHour, cfg.earliestMinute).atZone(zone).toInstant().toEpochMilli() - LEAD_MS

    fun nextAutoArmAt(now: Long, cfg: AppConfig, zone: ZoneId = ZoneId.systemDefault()): Long {
        var date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        var at = autoArmOn(date, cfg, zone)
        while (at <= now) {
            date = date.plusDays(1)
            at = autoArmOn(date, cfg, zone)
        }
        return at
    }

    /** Night key (that night's latest wake time) the user ended manually; catch-up skips it. */
    fun skipNight(ctx: Context, latestWakeAt: Long) {
        if (latestWakeAt > 0) prefs(ctx).edit().putLong(KEY_SKIPPED_NIGHT, latestWakeAt).apply()
    }

    private fun skippedNight(ctx: Context): Long = prefs(ctx).getLong(KEY_SKIPPED_NIGHT, 0L)

    /**
     * Idempotently schedules the next auto-arm alarm. Call after pairing, permission changes,
     * toggling the switch, or finishing a manual session.
     */
    fun scheduleNext(ctx: Context, skipUpcoming: Boolean = false) {
        val cfg = AppState.config.value
        if (!cfg.autoNightly || PairingStore.summary(ctx) == null || !AlarmScheduler.canScheduleExact(ctx)) {
            AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_AUTO_ARM)
            logSchedule(ctx, 0L)
            return
        }
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        var at = nextAutoArmAt(now, cfg, zone)
        if (skipUpcoming && at - now <= SKIP_WINDOW_MS) {
            var date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            var cand = autoArmOn(date, cfg, zone)
            while (cand <= at) {
                date = date.plusDays(1)
                cand = autoArmOn(date, cfg, zone)
            }
            at = cand
        }
        val ok = runCatching { AlarmScheduler.scheduleAutoArm(ctx, at) }.isSuccess
        logSchedule(ctx, if (ok) at else -1L)
    }

    private fun logSchedule(ctx: Context, at: Long) {
        val p = prefs(ctx)
        if (p.getLong(KEY_LAST_LOGGED, Long.MIN_VALUE) == at) return
        p.edit().putLong(KEY_LAST_LOGGED, at).apply()
        when {
            at > 0 -> AppState.log("每晚自动已预约：${TimeLogic.formatDateTime(at)}")
            at == 0L -> AppState.log("每晚自动未预约：开关关闭、未配对或缺少精确闹钟权限")
            else -> AppState.log("每晚自动预约失败")
        }
    }

    /**
     * Schedules the next auto-arm; if the auto-arm moment has already passed tonight but tonight's
     * window is still usable (app opened late, switch turned on after 22:30, times changed, app
     * updated or phone rebooted), arms tonight right away instead of silently skipping to tomorrow.
     * Returns true when tonight was armed immediately.
     */
    fun catchUpOrSchedule(ctx: Context): Boolean {
        AppState.init(ctx)
        val cfg = AppState.config.value
        if (!cfg.autoNightly || PairingStore.summary(ctx) == null || !AlarmScheduler.canScheduleExact(ctx)) {
            AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_AUTO_ARM)
            return false
        }
        val now = System.currentTimeMillis()
        if (isActiveSession(AppState.session.value, now)) {
            scheduleNext(ctx)
            return false
        }
        val minUseful = (cfg.durationMin + cfg.latencyMin) * 60_000L
        val w = TimeLogic.computeWindow(
            now, cfg.earliestHour, cfg.earliestMinute, cfg.latestHour, cfg.latestMinute, minUseful
        )
        val armAt = w.detectStartAt - LEAD_MS
        if (now < armAt) {
            scheduleNext(ctx)
            return false
        }
        if (skippedNight(ctx) == w.latestWakeAt) {
            AppState.log("今晚已手动结束，不再自动补排")
            scheduleNext(ctx, skipUpcoming = true)
            return false
        }
        AppState.log("每晚自动：已过 ${TimeLogic.formatClock(armAt)} 还没安排，现在补排今晚")
        val result = Nightly.arm(ctx, fromAuto = true)
        if (result is ArmResult.DetectNow) {
            SleepWakeService.startDetection(ctx)
        }
        return result !is ArmResult.Failed
    }

    fun cancel(ctx: Context) = AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_AUTO_ARM)

    /** True while tonight's session is still relevant; yesterday's finished session is stale. */
    fun isActiveSession(s: SessionSnapshot, now: Long): Boolean {
        if (!s.running) return false
        val end = s.wakeAt ?: s.latestWakeAt
        return end > 0 && now <= end + 15 * 60_000L
    }
}
