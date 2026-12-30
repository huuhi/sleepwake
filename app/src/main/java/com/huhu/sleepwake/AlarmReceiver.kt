package com.huhu.sleepwake

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val kind = intent.getStringExtra(AlarmScheduler.EXTRA_KIND) ?: AlarmScheduler.KIND_SAFETY
        if (kind == AlarmScheduler.KIND_AUTO_ARM) {
            AppState.init(context)
            AppState.log("每晚自动：到点开始安排今晚")
            if (Nightly.arm(context, fromAuto = true) is ArmResult.DetectNow) {
                startDetection(context)
            }
            return
        }
        if (kind == AlarmScheduler.KIND_TEST_ARM) {
            AppState.init(context)
            AppState.log("闹钟自检：后台广播已触发（闹钟能叫醒 App）")
            val ringAt = TimeLogic.ceilMinute(System.currentTimeMillis() + AlarmSelfTest.BAND_LEAD_MS)
            val clock = TimeLogic.formatClock(ringAt)
            val phoneOk = runCatching { AlarmScheduler.scheduleTestRing(context, ringAt) }.isSuccess
            AppState.log(
                if (phoneOk) "闹钟自检：手机测试闹钟已预约 $clock"
                else "闹钟自检：手机测试闹钟预约失败"
            )
            val bandOk = runCatching { SleepWakeService.startTestBand(context, ringAt) }.isSuccess
            AppState.log(
                if (bandOk) "闹钟自检：正在后台连接手环写 $clock 的测试闹钟…"
                else "闹钟自检：手环测试服务启动失败（系统拒绝后台前台服务），只测手机响铃"
            )
            return
        }
        if (kind == AlarmScheduler.KIND_DETECT) {
            // The earliest-time alarm: only starts the short phone-sensor detection window.
            startDetection(context)
            return
        }
        val label = intent.getStringExtra(AlarmScheduler.EXTRA_LABEL) ?: "保底起床时间到了"
        val target = intent.getLongExtra(AlarmScheduler.EXTRA_TARGET, System.currentTimeMillis())
        AppState.init(context)
        // Sound + vibration run in a foreground service, so the alarm is audible even if the system
        // only shows a heads-up notification instead of opening AlarmActivity from the background.
        val started = runCatching { AlarmRingService.start(context, kind, label, target) }.isSuccess
        AppState.log(
            if (started) "闹钟触发：$label"
            else "响铃服务启动失败（系统拒绝后台前台服务）：$label"
        )
        if (started) {
            val full = Intent(context, AlarmActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(AlarmScheduler.EXTRA_KIND, kind)
                putExtra(AlarmScheduler.EXTRA_LABEL, label)
                putExtra(AlarmScheduler.EXTRA_TARGET, target)
            }
            runCatching { context.startActivity(full) }
        }
    }

    private fun startDetection(context: Context) {
        AppState.init(context)
        val ok = runCatching { SleepWakeService.startDetection(context) }.isSuccess
        if (!ok) AppState.log("检测服务启动失败：系统拒绝后台前台服务，今晚只能靠手机保底")
    }
}
