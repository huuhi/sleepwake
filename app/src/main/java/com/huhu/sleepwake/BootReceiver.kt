package com.huhu.sleepwake

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Exact alarms do not survive a reboot; restore tonight's pending work and the nightly auto-arm chain. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> Unit
            else -> return
        }
        AppState.init(context)
        val now = System.currentTimeMillis()
        val s = AppState.session.value
        if (AutoArm.isActiveSession(s, now)) {
            if (s.safetyScheduled && s.latestWakeAt > now + 10_000) {
                runCatching {
                    AlarmScheduler.schedule(
                        context, AlarmScheduler.REQ_SAFETY, s.latestWakeAt, AlarmScheduler.KIND_SAFETY,
                        "最晚起床时间 ${TimeLogic.formatClock(s.latestWakeAt)} 到了（保底）"
                    )
                }
            }
            if (s.backupScheduled && s.backupAt != null && s.backupAt > now + 10_000) {
                runCatching {
                    AlarmScheduler.schedule(
                        context, AlarmScheduler.REQ_DIRECT, s.backupAt, AlarmScheduler.KIND_DIRECT,
                        "手环排程失败，手机 ${TimeLogic.formatClock(s.backupAt)} 直接叫你"
                    )
                }
            }
            if (s.phase == Phase.WAITING || s.phase == Phase.CONFIRMING) {
                val cutoff = s.latestWakeAt - (s.durationMin + s.latencyMin) * 60_000L
                if (now < cutoff) {
                    val at = maxOf(s.detectStartAt, now + 3_000L)
                    runCatching { AlarmScheduler.scheduleDetectionStart(context, at) }
                }
            }
        }
        AutoArm.catchUpOrSchedule(context)
    }
}
