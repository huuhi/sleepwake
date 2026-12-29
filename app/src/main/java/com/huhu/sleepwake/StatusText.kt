package com.huhu.sleepwake

object StatusText {
    fun headline(s: SessionSnapshot, now: Long = System.currentTimeMillis()): String = when {
        !s.running && s.phase == Phase.ERROR -> "启动失败"
        !s.running -> "今晚未开启"
        s.phase == Phase.WAITING && s.detectStartAt > now + 1_500 -> "已安排 ${TimeLogic.formatClock(s.detectStartAt)} 开始检测"
        s.phase == Phase.WAITING -> "正在检测入睡"
        s.phase == Phase.CONFIRMING -> "安静确认中"
        s.phase == Phase.SCHEDULED && s.bandKind != null -> "已排程 · ${TimeLogic.formatClock(s.wakeAt ?: 0)} 手环震动"
        s.phase == Phase.SCHEDULED && s.backupScheduled -> "已排程 · ${TimeLogic.formatClock(s.wakeAt ?: 0)} 手机直接叫你"
        s.phase == Phase.SCHEDULED -> "已排程 · ${TimeLogic.formatClock(s.latestWakeAt)} 手机保底"
        s.phase == Phase.LATE -> "睡得太晚，按保底 ${TimeLogic.formatClock(s.wakeAt ?: s.latestWakeAt)} 起"
        s.phase == Phase.DONE -> "今晚已结束"
        else -> "准备中"
    }

    fun detail(s: SessionSnapshot, now: Long = System.currentTimeMillis()): String = when {
        !s.running && s.phase == Phase.ERROR -> s.endNote ?: "请检查权限和配对"
        !s.running -> "点“开始今晚”。最早时间之前不会检测，也不需要后台常驻"
        s.phase == Phase.WAITING && s.detectStartAt > now + 1_500 ->
            "现在不用后台。${TimeLogic.formatClock(s.detectStartAt)} 起检测手机“熄屏 + 静止”，最晚手机保底 ${TimeLogic.formatClock(s.latestWakeAt)}"
        s.phase == Phase.WAITING -> {
            val cutoff = s.latestWakeAt - (s.durationMin + s.latencyMin) * 60_000L
            "请熄屏、别放音乐。连续静止 ${s.confirmMin} 分钟才确认入睡，最晚检测到 ${TimeLogic.formatClock(cutoff)}"
        }
        s.phase == Phase.CONFIRMING -> {
            val c = s.candidateAt ?: now
            val elapsed = (now - c).coerceAtLeast(0)
            "已连续安静 ${TimeLogic.formatDuration(elapsed)} / ${s.confirmMin}:00；确认后按 +${s.latencyMin} 分钟估算入睡"
        }
        s.phase == Phase.SCHEDULED && s.bandKind != null -> {
            val wake = s.wakeAt ?: 0
            val cappedNote = if (s.capped) "（已截断到最晚时间）" else ""
            "目标 ${TimeLogic.formatClock(wake)}$cappedNote；手环已写入，到点自己震，不需要后台；手机保底 ${TimeLogic.formatClock(s.latestWakeAt)}"
        }
        s.phase == Phase.SCHEDULED && s.backupScheduled -> {
            val wake = s.wakeAt ?: 0
            "手环没写成，手机在 ${TimeLogic.formatClock(wake)} 直接响；最晚保底 ${TimeLogic.formatClock(s.latestWakeAt)} 仍在"
        }
        s.phase == Phase.SCHEDULED -> "手环没写成，目标就是最晚保底 ${TimeLogic.formatClock(s.latestWakeAt)}，由手机保底叫你"
        s.phase == Phase.LATE -> "不再写手环；手机保底会在 ${TimeLogic.formatClock(s.latestWakeAt)} 响"
        s.phase == Phase.DONE -> s.endNote ?: "已结束"
        else -> "正在准备"
    }

    fun formatHours(min: Int): String {
        val h = min / 60
        val m = min % 60
        return when {
            m == 0 -> if (h == 0) "0 小时" else "$h 小时"
            m == 30 -> if (h == 0) "30 分钟" else "$h.5 小时"
            h == 0 -> "$m 分钟"
            else -> "$h 小时 $m 分钟"
        }
    }
}
