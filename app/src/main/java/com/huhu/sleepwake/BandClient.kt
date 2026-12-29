package com.huhu.sleepwake

import android.content.Context
import com.example.healthapp.data.protocol.WearPacketChannel
import com.example.healthapp.data.protocol.auth.AuthHandshake
import com.example.healthapp.data.protocol.proto.BandControls as Wire
import com.example.healthapp.data.protocol.proto.SleepStatus
import com.example.healthapp.data.protocol.proto.WearPacket
import com.example.healthapp.data.protocol.system.DeviceInfoRequest
import com.example.healthapp.data.transport.SppTransportFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class BandSchedule(
    val kind: String, // ALARM or REMINDER
    val id: Int?,
    val detail: String,
) {
    val isReminder: Boolean get() = kind == "REMINDER"
}

/**
 * Direct Classic-Bluetooth session with Xiaomi Smart Band 9 Pro.
 *
 * Protocol layer adapted from Hibi's hibi-band / healthapp-core (AGPL-3.0-only), which in turn
 * follows Gadgetbridge 2026.11.1's Xiaomi implementation. See THIRD_PARTY_NOTICES.md.
 */
class BandSession(
    context: Context,
    private val scope: CoroutineScope,
    private val pairing: BandPairing,
) {
    private val appContext = context.applicationContext
    private var channel: WearPacketChannel? = null
    private val statusSession = SleepStatus.Session()
    private var reportJob: Job? = null

    var model: String = ""
        private set
    var firmware: String = ""
        private set
    var battery: Int? = null
        private set

    suspend fun connect(onStage: (String) -> Unit = {}) {
        onStage("连接手环蓝牙")
        val transport = SppTransportFactory(appContext).create()
        transport.connect(pairing.address)
        val ch = WearPacketChannel(transport, scope)
        channel = ch
        try {
            ch.start()
            onStage("建立数据通道")
            ch.handshake(10_000)
            onStage("验证配对密钥")
            AuthHandshake(ch, pairing.key).run()
            onStage("确认手环型号")
            val info = withTimeout(8_000) { DeviceInfoRequest(ch).fetchInfo(7_500) }
            check(info.model == "M2401B1") { "连接到的设备不是小米手环 9 Pro（型号 ${info.model}）" }
            model = info.model
            firmware = info.firmwareVersion
            reportJob = scope.launch {
                ch.incoming.collect { packet ->
                    if (packet.type == WearPacket.TYPE_SYSTEM && packet.id == SleepStatus.REPORT) {
                        synchronized(statusSession) { statusSession.observe(packet) }
                    }
                }
            }
        } catch (e: Exception) {
            runCatching { ch.stop() }
            channel = null
            throw e
        }
    }

    suspend fun readBattery(): Int? {
        val ch = channel ?: return null
        val status = runCatching { withTimeout(6_000) { DeviceInfoRequest(ch).fetchStatus(5_500) } }.getOrNull()
        battery = status?.battery?.capacity
        return battery
    }

    suspend fun pollSleep(): Observation {
        val ch = channel ?: return Observation.UNKNOWN
        val query = Wire.get("wear-state")
        synchronized(statusSession) { statusSession.requestStarted() }
        val reply = withTimeout(6_000) {
            ch.request(query, 5_800) { it.type == query.type && it.id == query.id }
        }
        val observed = synchronized(statusSession) { statusSession.observe(reply) }
        return when (observed) {
            SleepStatus.Observed.ASLEEP -> Observation.ASLEEP
            SleepStatus.Observed.AWAKE -> Observation.AWAKE
            SleepStatus.Observed.NOT_WORN -> Observation.NOT_WORN
            null -> Observation.UNKNOWN
        }
    }

    private suspend fun readAlarms(): Wire.AlarmList? {
        val ch = channel ?: return null
        val query = Wire.get("alarms")
        val reply = withTimeoutOrNull(3_500) {
            ch.request(query, 3_300) { it.type == query.type && it.id == query.id }
        } ?: return null
        if ((reply.errorCode ?: 0) != 0) return null
        return reply.scheduleRaw?.let(Wire::alarmList)
    }

    private fun canSetOneShot(target: Instant, zone: ZoneId, now: Instant): Boolean {
        val local = target.atZone(zone)
        val nowZ = now.atZone(zone)
        val hm = local.toLocalTime()
        var date = nowZ.toLocalDate()
        if (!hm.isAfter(nowZ.toLocalTime())) date = date.plusDays(1)
        val next = date.atTime(hm)
        return local.second == 0 && local.nano == 0 && zone.rules.getValidOffsets(next).size == 1 &&
            next.atZone(zone).toInstant() == target && target.isAfter(now.plusSeconds(10))
    }

    /**
     * Writes a one-shot alarm into a free slot, or a dated reminder when all 10 alarm slots are used.
     * Mirrors the approach verified on a real 9 Pro by the Hibi project.
     */
    suspend fun scheduleWake(target: Instant): BandSchedule {
        val ch = channel ?: error("手环未连接")
        val zone = ZoneId.systemDefault()
        val local = target.atZone(zone)
        val now = Instant.now()
        require(target.epochSecond % 60 == 0L && target.nano == 0) { "起床时间必须精确到分钟" }
        check(canSetOneShot(target, zone, now)) { "这个时间无法作为下一次手环闹钟写入" }
        val before = readAlarms() ?: error("无法读取手环闹钟列表")
        val label = local.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
        fun matches(slot: Wire.AlarmSlot) = slot.hour == local.hour && slot.minute == local.minute &&
            slot.enabled && slot.repeat == 0 && !slot.smart
        before.slots.firstOrNull(::matches)?.let { slot ->
            return BandSchedule("ALARM", slot.id, "$label 已有启用的一次闹钟 #${slot.id}，直接复用")
        }

        val max = before.max
        if (max != null && before.slots.size >= max) {
            return setReminder(target)
        }
        val create = Wire.alarm(local.hour, local.minute, 0)
        val ack = withTimeoutOrNull(2_500) {
            ch.request(create, 2_300) { it.type == create.type && it.id == create.id }
        }
        if ((ack?.errorCode ?: 0) != 0) error("手环拒绝写入闹钟")
        val oldIds = before.slots.map { it.id }.toSet()
        repeat(3) { attempt ->
            val created = readAlarms()?.slots?.lastOrNull { it.id !in oldIds && matches(it) }
            if (created != null) return BandSchedule("ALARM", created.id, "$label 已写入一次闹钟 #${created.id}")
            if (attempt < 2) delay(350)
        }
        error("手环未回读刚写入的闹钟")
    }

    private suspend fun setReminder(target: Instant): BandSchedule {
        val ch = channel ?: error("手环未连接")
        val title = REMINDER_TITLE
        val packet = Wire.reminder(target, title)
        val ack = withTimeoutOrNull(2_500) {
            ch.request(packet, 2_300) { it.type == packet.type && it.id == packet.id }
        }
        if ((ack?.errorCode ?: 0) != 0) error("手环闹钟已满，起床日程也被拒绝")
        repeat(3) { attempt ->
            val query = Wire.get("reminders")
            val reply = withTimeoutOrNull(2_500) {
                ch.request(query, 2_300) { it.type == query.type && it.id == query.id }
            }
            val reminder = reply?.takeIf { (it.errorCode ?: 0) == 0 }?.scheduleRaw?.let(Wire::reminders)
                ?.firstOrNull { it.time == target && it.title == title && it.once }
            if (reminder != null) {
                val time = target.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                return BandSchedule("REMINDER", reminder.id, "闹钟位已满，已写入 $time 起床日程 #${reminder.id}")
            }
            if (attempt < 2) delay(350)
        }
        error("闹钟位已满，起床日程未回读成功")
    }

    suspend fun removeSchedule(kind: String, id: Int): Boolean {
        val ch = channel ?: error("手环未连接")
        val reminder = kind == "REMINDER"
        val packet = Wire.remove(reminder, id)
        val ack = withTimeoutOrNull(3_000) {
            ch.request(packet, 2_800) { it.type == packet.type && it.id == packet.id }
        }
        if ((ack?.errorCode ?: 0) != 0) return false
        // If the gateway already fired and cleaned up the one-shot slot, treat it as removed.
        return withTimeoutOrNull(2_500) {
            if (reminder) {
                val q = Wire.get("reminders")
                val r = ch.request(q, 2_300) { it.type == q.type && it.id == q.id }
                r.scheduleRaw?.let(Wire::reminders)?.none { it.id == id } ?: true
            } else {
                val q = Wire.get("alarms")
                val r = ch.request(q, 2_300) { it.type == q.type && it.id == q.id }
                r.scheduleRaw?.let(Wire::alarmList)?.slots?.none { it.id == id } ?: true
            }
        } ?: false
    }

    suspend fun buzz(seconds: Int = 2) {
        val ch = channel ?: error("手环未连接")
        ch.send(Wire.find(true))
        try {
            delay(seconds.coerceIn(1, 6) * 1000L)
        } finally {
            withTimeoutOrNull(2_000) { ch.send(Wire.find(false)) }
        }
    }

    suspend fun close() {
        reportJob?.cancel()
        reportJob = null
        val ch = channel
        channel = null
        if (ch != null) runCatching { ch.stop() }
        pairing.key.fill(0)
    }

    companion object {
        const val REMINDER_TITLE = "睡够闹钟"
        const val HARDWARE_MODEL = "M2401B1"
    }
}
