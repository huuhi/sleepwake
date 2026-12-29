package com.huhu.sleepwake

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.min

/** Pure timing logic, kept free of Android APIs so it can be unit tested on the JVM. */
enum class Observation { ASLEEP, AWAKE, NOT_WORN, UNKNOWN }

enum class Phase { WAITING, CONFIRMING, SCHEDULED, LATE, DONE, ERROR }

data class PlanConfig(
    val durationMin: Int,
    val latestWakeAt: Long,
    val confirmMin: Int,
    /** Added to the first "still + screen off" sample to approximate real sleep latency. */
    val latencyMin: Int = 0,
)

sealed interface TrackerUpdate {
    val phase: Phase

    data class Waiting(val candidateAt: Long?) : TrackerUpdate {
        override val phase = Phase.WAITING
    }

    data class Confirming(val candidateAt: Long, val elapsedMs: Long, val remainingMs: Long) : TrackerUpdate {
        override val phase = Phase.CONFIRMING
    }

    data class Confirmed(
        /** First still sample. */
        val candidateAt: Long,
        /** candidateAt + latency correction; this is what the wake time is based on. */
        val onsetAt: Long,
        val wakeAt: Long,
        val capped: Boolean,
        /** Too little time remains for a watch alarm; the phone safety alarm already covers it. */
        val noRoom: Boolean,
    ) : TrackerUpdate {
        override val phase = if (noRoom) Phase.LATE else Phase.SCHEDULED
    }
}

/** Result of evaluating one observation. */
data class TrackerResult(
    val update: TrackerUpdate,
    /** True only on the single call where sustained stillness becomes confirmed. */
    val newlyConfirmed: Boolean,
)

/**
 * Counts from the first still/off sample, requires it to stay that way for [PlanConfig.confirmMin],
 * then fixes the wake time at min(asleep + latency + target duration, latest wake time).
 */
class SleepTracker(private val config: PlanConfig, private val armedAt: Long) {
    var candidateAt: Long? = null
        private set
    var confirmed: TrackerUpdate.Confirmed? = null
        private set

    fun onObservation(observed: Observation, now: Long): TrackerResult {
        confirmed?.let { return TrackerResult(it, false) }
        when (observed) {
            Observation.NOT_WORN, Observation.AWAKE, Observation.UNKNOWN -> {
                candidateAt = null
                return TrackerResult(TrackerUpdate.Waiting(null), false)
            }
            Observation.ASLEEP -> {
                val c = candidateAt ?: now.also { candidateAt = it }
                val elapsed = (now - c).coerceAtLeast(0)
                val need = config.confirmMin * 60_000L
                if (elapsed >= need) return confirm(c, now)
                return TrackerResult(TrackerUpdate.Confirming(c, elapsed, need - elapsed), false)
            }
        }
    }

    private fun confirm(candidateAt: Long, now: Long): TrackerResult {
        val onsetAt = candidateAt + config.latencyMin * 60_000L
        val raw = onsetAt + config.durationMin * 60_000L
        val capped = raw > config.latestWakeAt
        // Watch alarms have minute resolution: never ring earlier than the target duration.
        val wakeAt = min(TimeLogic.ceilMinute(min(raw, config.latestWakeAt)), config.latestWakeAt)
        val noRoom = wakeAt <= now + 2 * 60_000L
        val result = TrackerUpdate.Confirmed(candidateAt, onsetAt, wakeAt, capped, noRoom)
        confirmed = result
        return TrackerResult(result, true)
    }
}

data class NightWindow(
    val detectStartAt: Long,
    val latestWakeAt: Long,
    /** True when [detectStartAt] is "now" because tonight's window is already open. */
    val startsNow: Boolean,
)

object TimeLogic {
    /** Round up to the next whole minute (used for minute-resolution watch alarms). */
    fun ceilMinute(epochMs: Long): Long {
        val rem = epochMs % 60_000L
        return if (rem == 0L) epochMs else epochMs + (60_000L - rem)
    }

    /** Next occurrence of local [hour]:[minute] strictly after [now]. */
    fun nextLatestWake(now: Long, hour: Int, minute: Int, zone: ZoneId = ZoneId.systemDefault()): Long {
        val zdt = Instant.ofEpochMilli(now).atZone(zone)
        var target: ZonedDateTime = zdt.toLocalDate().atTime(LocalTime.of(hour, minute)).atZone(zone)
        if (!target.toInstant().isAfter(zdt.toInstant())) {
            target = zdt.toLocalDate().plusDays(1).atTime(LocalTime.of(hour, minute)).atZone(zone)
        }
        return target.toInstant().toEpochMilli()
    }

    /**
     * Finds tonight's [earliest, latest] window. A night window starts at earliest and ends at the
     * next occurrence of latest (so 23:00 -> 09:20 crosses midnight, 00:30 -> 09:00 does not).
     * If tonight's window is already open but has less than [minUsefulMs] left, the next night's
     * window is returned instead so pressing "start" at 08:00 plans tonight, not a useless hour.
     */
    fun computeWindow(
        now: Long,
        earliestHour: Int,
        earliestMinute: Int,
        latestHour: Int,
        latestMinute: Int,
        minUsefulMs: Long = 0L,
        zone: ZoneId = ZoneId.systemDefault(),
    ): NightWindow {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        data class W(val start: Long, val end: Long)
        val windows = (-1..1).map { offset ->
            val date = today.plusDays(offset.toLong())
            val start = date.atTime(earliestHour, earliestMinute).atZone(zone).toInstant().toEpochMilli()
            W(start, nextLatestWake(start, latestHour, latestMinute, zone))
        }
        val active = windows.firstOrNull { now >= it.start && now < it.end }
        if (active != null && active.end - now >= minUsefulMs) {
            return NightWindow(now, active.end, startsNow = true)
        }
        val next = windows.firstOrNull { it.start > now }
            ?: error("no upcoming night window")
        return NightWindow(next.start, next.end, startsNow = false)
    }

    fun formatClock(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli(epochMs).atZone(zone)
        return "%02d:%02d".format(t.hour, t.minute)
    }

    fun formatDateTime(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = Instant.ofEpochMilli(epochMs).atZone(zone)
        val week = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[t.dayOfWeek.value - 1]
        return "%d月%d日 %s %02d:%02d".format(t.monthValue, t.dayOfMonth, week, t.hour, t.minute)
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val m = totalSec / 60
        val s = totalSec % 60
        return "%02d:%02d".format(m, s)
    }
}
