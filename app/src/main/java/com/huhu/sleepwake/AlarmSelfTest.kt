package com.huhu.sleepwake

import android.content.Context

/**
 * Full-chain check without waiting for 22:30:
 * T+30s a plain broadcast fires (no foreground service, same as the nightly auto-arm) while the
 * app is in the background; it then schedules the phone test ring and starts a short foreground
 * service that connects to the band and writes a real one-shot band alarm for the same minute.
 * Both the band and the phone ring about 2-3 minutes after tapping, no sleeping required.
 */
object AlarmSelfTest {
    const val ARM_DELAY_MS = 30_000L
    /** Lead time from the broadcast to the band/phone ring; rounded up to a whole minute for the band. */
    const val BAND_LEAD_MS = 105_000L

    fun start(ctx: Context): Boolean {
        AppState.init(ctx)
        AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_TEST_ARM)
        AlarmScheduler.cancel(ctx, AlarmScheduler.REQ_TEST_RING)
        AlarmRingService.stop(ctx)
        val armAt = System.currentTimeMillis() + ARM_DELAY_MS
        val ok = runCatching { AlarmScheduler.scheduleTestArm(ctx, armAt) }.isSuccess
        if (ok) {
            AppState.log("闹钟自检：已预约 30 秒后触发后台广播；随后写手环测试闹钟，约 2–3 分钟后手环+手机同时提醒（请熄屏等待）")
        } else {
            AppState.log("闹钟自检：预约失败，请检查精确闹钟权限")
        }
        return ok
    }
}
