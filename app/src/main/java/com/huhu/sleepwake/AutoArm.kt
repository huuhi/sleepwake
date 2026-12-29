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

    /**
     * Idempotently schedules the next auto-arm alarm. Call after pairing, permission changes,
     * toggling the switch, or finishing a manual session.
     */
    fun scheduleNext(ctx: Context, skipUpcoming: Boolean = false) {
        val cfg = AppState.config.value
        if (!cfg.autoNightly) {
            AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_AUTO_ARM)
            return
        }
        if (PairingStore.summary(ctx) == null || !AlarmScheduler.canScheduleExact(ctx)) {
            AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_AUTO_ARM)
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
        runCatching { AlarmScheduler.scheduleAutoArm(ctx, at) }
    }

    fun cancel(ctx: Context) = AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_AUTO_ARM)

    /** True while tonight's session is still relevant; yesterday's finished session is stale. */
    fun isActiveSession(s: SessionSnapshot, now: Long): Boolean {
        if (!s.running) return false
        val end = s.wakeAt ?: s.latestWakeAt
        return end > 0 && now <= end + 15 * 60_000L
    }
}
