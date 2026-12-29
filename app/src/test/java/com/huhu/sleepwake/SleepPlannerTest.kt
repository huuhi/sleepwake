package com.huhu.sleepwake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class SleepPlannerTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val minute = 60_000L
    private val t0 = 1_800_000_000_000L // minute-aligned arbitrary instant

    private fun config(duration: Int = 450, confirm: Int = 10, latestAfter: Long = 600 * minute, latency: Int = 0) =
        PlanConfig(duration, t0 + latestAfter, confirm, latency)

    @Test fun asleepForFullConfirmationConfirmsFromFirstAsleep() {
        val tracker = SleepTracker(config(), t0)
        val first = tracker.onObservation(Observation.ASLEEP, t0 + minute)
        assertEquals(Phase.CONFIRMING, first.update.phase)
        assertFalse(first.newlyConfirmed)

        val mid = tracker.onObservation(Observation.ASLEEP, t0 + 6 * minute)
        assertEquals(Phase.CONFIRMING, mid.update.phase)
        assertEquals(5 * minute, (mid.update as TrackerUpdate.Confirming).remainingMs)

        val done = tracker.onObservation(Observation.ASLEEP, t0 + 11 * minute)
        assertTrue(done.newlyConfirmed)
        val c = done.update as TrackerUpdate.Confirmed
        assertEquals(t0 + minute, c.candidateAt)
        assertEquals(t0 + minute, c.onsetAt)
        assertEquals(t0 + 451 * minute, c.wakeAt)
        assertFalse(c.capped)
        assertFalse(c.noRoom)
    }

    @Test fun briefAwakeningResetsCandidate() {
        val tracker = SleepTracker(config(), t0)
        tracker.onObservation(Observation.ASLEEP, t0)
        tracker.onObservation(Observation.ASLEEP, t0 + 5 * minute)
        val awake = tracker.onObservation(Observation.AWAKE, t0 + 8 * minute)
        assertEquals(Phase.WAITING, awake.update.phase)
        assertNull(tracker.candidateAt)

        val again = tracker.onObservation(Observation.ASLEEP, t0 + 9 * minute)
        assertFalse(again.newlyConfirmed)
        assertEquals(Phase.CONFIRMING, again.update.phase)
    }

    @Test fun unknownOrNotWornResetsBecauseContinuousProofIsRequired() {
        for (bad in listOf(Observation.UNKNOWN, Observation.NOT_WORN)) {
            val tracker = SleepTracker(config(), t0)
            tracker.onObservation(Observation.ASLEEP, t0)
            val reset = tracker.onObservation(bad, t0 + 3 * minute)
            assertEquals(Phase.WAITING, reset.update.phase)
            assertNull(tracker.candidateAt)
            val again = tracker.onObservation(Observation.ASLEEP, t0 + 4 * minute)
            assertFalse(again.newlyConfirmed)
            assertEquals(Phase.CONFIRMING, again.update.phase)
            assertNull(tracker.confirmed)
        }
    }

    @Test fun latencyCorrectionMovesOnsetAndWakeLater() {
        val tracker = SleepTracker(config(latency = 10), t0)
        tracker.onObservation(Observation.ASLEEP, t0 + minute)
        val c = tracker.onObservation(Observation.ASLEEP, t0 + 11 * minute).update as TrackerUpdate.Confirmed
        assertEquals(t0 + minute, c.candidateAt)
        assertEquals(t0 + 11 * minute, c.onsetAt)
        assertEquals(t0 + 11 * minute + 450 * minute, c.wakeAt)
    }

    @Test fun lateSleepIsCappedAtLatestWake() {
        val tracker = SleepTracker(config(duration = 450, latestAfter = 60 * minute), t0)
        tracker.onObservation(Observation.ASLEEP, t0 + 30 * minute)
        val done = tracker.onObservation(Observation.ASLEEP, t0 + 40 * minute)
        val c = done.update as TrackerUpdate.Confirmed
        assertTrue(c.capped)
        assertEquals(t0 + 60 * minute, c.wakeAt)
        assertFalse(c.noRoom)
    }

    @Test fun sleepTooLateForAnyWatchAlarmIsMarkedLate() {
        val tracker = SleepTracker(config(duration = 450, latestAfter = 15 * minute), t0)
        tracker.onObservation(Observation.ASLEEP, t0 + 8 * minute)
        val done = tracker.onObservation(Observation.ASLEEP, t0 + 19 * minute)
        val c = done.update as TrackerUpdate.Confirmed
        assertEquals(t0 + 15 * minute, c.wakeAt)
        assertTrue(c.capped)
        assertTrue(c.noRoom)
        assertEquals(Phase.LATE, done.update.phase)
    }

    @Test fun eightHoursUsesConfiguredDuration() {
        val tracker = SleepTracker(config(duration = 480, latestAfter = 600 * minute), t0)
        tracker.onObservation(Observation.ASLEEP, t0)
        val c = tracker.onObservation(Observation.ASLEEP, t0 + 10 * minute).update as TrackerUpdate.Confirmed
        assertEquals(t0 + 480 * minute, c.wakeAt)
    }

    @Test fun onsetWithSecondsRoundsWakeUpToNextMinute() {
        val onset = t0 + 20_000L // hh:mm:20
        val tracker = SleepTracker(config(), t0)
        tracker.onObservation(Observation.ASLEEP, onset)
        val c = tracker.onObservation(Observation.ASLEEP, onset + 10 * minute).update as TrackerUpdate.Confirmed
        assertEquals(0L, c.wakeAt % minute)
        assertEquals(t0 + 451 * minute, c.wakeAt)
        assertTrue(c.wakeAt - onset >= 450 * minute)
        assertTrue(c.wakeAt - onset < 451 * minute)
    }

    @Test fun nextLatestWakeRollsToTomorrowWhenTimePassed() {
        val now = java.time.ZonedDateTime.of(2026, 12, 29, 23, 30, 0, 0, zone).toInstant().toEpochMilli()
        val next = TimeLogic.nextLatestWake(now, 8, 0, zone)
        val z = java.time.Instant.ofEpochMilli(next).atZone(zone)
        assertEquals(30, z.dayOfMonth)
        assertEquals(8, z.hour)
        assertEquals(0, z.minute)
    }

    @Test fun nextLatestWakeStaysTodayWhenTimeAhead() {
        val now = java.time.ZonedDateTime.of(2026, 12, 29, 6, 0, 0, 0, zone).toInstant().toEpochMilli()
        val next = TimeLogic.nextLatestWake(now, 8, 0, zone)
        val z = java.time.Instant.ofEpochMilli(next).atZone(zone)
        assertEquals(29, z.dayOfMonth)
        assertEquals(8, z.hour)
    }

    @Test fun windowBeforeEarliestSchedulesTonight() {
        val now = java.time.ZonedDateTime.of(2026, 12, 29, 10, 54, 0, 0, zone).toInstant().toEpochMilli()
        val w = TimeLogic.computeWindow(now, 23, 0, 9, 20, zone = zone)
        assertFalse(w.startsNow)
        val s = java.time.Instant.ofEpochMilli(w.detectStartAt).atZone(zone)
        val e = java.time.Instant.ofEpochMilli(w.latestWakeAt).atZone(zone)
        assertEquals(29, s.dayOfMonth)
        assertEquals(23, s.hour)
        assertEquals(30, e.dayOfMonth)
        assertEquals(9, e.hour)
        assertEquals(20, e.minute)
    }

    @Test fun windowAfterMidnightIsAlreadyOpen() {
        val now = java.time.ZonedDateTime.of(2026, 12, 30, 1, 0, 0, 0, zone).toInstant().toEpochMilli()
        val w = TimeLogic.computeWindow(now, 23, 0, 9, 20, zone = zone)
        assertTrue(w.startsNow)
        assertEquals(now, w.detectStartAt)
        val e = java.time.Instant.ofEpochMilli(w.latestWakeAt).atZone(zone)
        assertEquals(30, e.dayOfMonth)
        assertEquals(9, e.hour)
    }

    @Test fun windowWhenActiveRemainderTooShortPlansTonightInstead() {
        // 08:00 with 23:00-09:20 window: only 80 minutes left, less than 8h, so plan tonight.
        val now = java.time.ZonedDateTime.of(2026, 12, 29, 8, 0, 0, 0, zone).toInstant().toEpochMilli()
        val w = TimeLogic.computeWindow(now, 23, 0, 9, 20, minUsefulMs = 480 * minute, zone = zone)
        assertFalse(w.startsNow)
        val s = java.time.Instant.ofEpochMilli(w.detectStartAt).atZone(zone)
        assertEquals(29, s.dayOfMonth)
        assertEquals(23, s.hour)
    }

    @Test fun autoArmIsThirtyMinutesBeforeEarliestTonight() {
        val cfg = AppConfig(earliestHour = 23, earliestMinute = 0, autoNightly = true)
        val now = java.time.ZonedDateTime.of(2026, 12, 29, 22, 0, 0, 0, zone).toInstant().toEpochMilli()
        val at = AutoArm.nextAutoArmAt(now, cfg, zone)
        val z = java.time.Instant.ofEpochMilli(at).atZone(zone)
        assertEquals(29, z.dayOfMonth)
        assertEquals(22, z.hour)
        assertEquals(30, z.minute)
        assertEquals("22:30", AutoArm.clock(cfg))
    }

    @Test fun autoArmRollsToTomorrowAfterAutoArmTime() {
        val cfg = AppConfig(earliestHour = 23, earliestMinute = 0, autoNightly = true)
        val now = java.time.ZonedDateTime.of(2026, 12, 29, 22, 31, 0, 0, zone).toInstant().toEpochMilli()
        val z = java.time.Instant.ofEpochMilli(AutoArm.nextAutoArmAt(now, cfg, zone)).atZone(zone)
        assertEquals(30, z.dayOfMonth)
        assertEquals(22, z.hour)
        assertEquals(30, z.minute)
    }

    @Test fun autoArmHandlesEarliestAfterMidnight() {
        // earliest 00:10 -> auto-arm 23:40 of the previous calendar day.
        val cfg = AppConfig(earliestHour = 0, earliestMinute = 10, autoNightly = true)
        val noon = java.time.ZonedDateTime.of(2026, 12, 29, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val z1 = java.time.Instant.ofEpochMilli(AutoArm.nextAutoArmAt(noon, cfg, zone)).atZone(zone)
        assertEquals(29, z1.dayOfMonth)
        assertEquals(23, z1.hour)
        assertEquals(40, z1.minute)
        // 23:50 is already past today's 23:40 auto-arm -> tomorrow 23:40.
        val late = java.time.ZonedDateTime.of(2026, 12, 29, 23, 50, 0, 0, zone).toInstant().toEpochMilli()
        val z2 = java.time.Instant.ofEpochMilli(AutoArm.nextAutoArmAt(late, cfg, zone)).atZone(zone)
        assertEquals(30, z2.dayOfMonth)
        assertEquals(23, z2.hour)
        assertEquals(40, z2.minute)
    }

    @Test fun windowWithEarliestAfterMidnightStaysSameMorning() {
        // 00:30 -> 09:00 same day, armed at 00:10.
        val now = java.time.ZonedDateTime.of(2026, 12, 29, 0, 10, 0, 0, zone).toInstant().toEpochMilli()
        val w = TimeLogic.computeWindow(now, 0, 30, 9, 0, zone = zone)
        assertFalse(w.startsNow)
        val s = java.time.Instant.ofEpochMilli(w.detectStartAt).atZone(zone)
        val e = java.time.Instant.ofEpochMilli(w.latestWakeAt).atZone(zone)
        assertEquals(29, s.dayOfMonth)
        assertEquals(0, s.hour)
        assertEquals(30, s.minute)
        assertEquals(29, e.dayOfMonth)
        assertEquals(9, e.hour)
    }
}
