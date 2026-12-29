package com.huhu.sleepwake

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

data class AppConfig(
    val durationMin: Int = 450,
    val earliestHour: Int = 23,
    val earliestMinute: Int = 0,
    val latestHour: Int = 8,
    val latestMinute: Int = 0,
    val confirmMin: Int = 10,
    val latencyMin: Int = 10,
    val autoNightly: Boolean = true,
)

data class BandInfo(
    val paired: Boolean = false,
    val address: String = "",
    val connection: String = "未连接",
    val connected: Boolean = false,
    val battery: Int? = null,
    val model: String = "",
    val firmware: String = "",
    val lastSeenAt: Long = 0L,
)

data class LogEntry(val at: Long, val text: String)

data class SessionSnapshot(
    val running: Boolean = false,
    val phase: Phase? = null,
    val armedAt: Long = 0L,
    val detectStartAt: Long = 0L,
    val latestWakeAt: Long = 0L,
    val durationMin: Int = 450,
    val confirmMin: Int = 10,
    val latencyMin: Int = 10,
    val candidateAt: Long? = null,
    val onsetAt: Long? = null,
    val wakeAt: Long? = null,
    val capped: Boolean = false,
    val backupAt: Long? = null,
    val bandKind: String? = null,
    val bandId: Int? = null,
    val bandDetail: String? = null,
    val safetyScheduled: Boolean = false,
    val backupScheduled: Boolean = false,
    val finishedAt: Long = 0L,
    val endNote: String? = null,
)

/** In-process observable state, mirrored to SharedPreferences so a restarted service can resume. */
object AppState {
    private const val PREFS = "sleepwake_state"
    private const val TAG = "SleepWake"

    val config = MutableStateFlow(AppConfig())
    val band = MutableStateFlow(BandInfo())
    val session = MutableStateFlow(SessionSnapshot())
    val logs = MutableStateFlow<List<LogEntry>>(emptyList())

    /** Set when a 0.1.x running session is migrated; the activity cancels its leftover system alarm once. */
    @Volatile var legacyAlarmToCancel: Long = 0L

    private lateinit var appContext: Context
    private val lock = Any()
    @Volatile private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            appContext = context.applicationContext
            val p = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            config.value = readConfig(p.getString("config", null))
            session.value = readSession(p.getString("session", null))
            logs.value = readLogs(p.getString("logs", null))
            val pairing = PairingStore.summary(appContext)
            band.value = BandInfo(paired = pairing != null, address = pairing?.first.orEmpty())
            initialized = true
        }
    }

    fun saveConfig(newConfig: AppConfig) {
        config.value = newConfig
        prefs().edit().putString("config", configJson(newConfig).toString()).apply()
    }

    fun saveSession(snapshot: SessionSnapshot) {
        session.value = snapshot
        prefs().edit().putString("session", sessionJson(snapshot).toString()).apply()
    }

    fun patchSession(block: (SessionSnapshot) -> SessionSnapshot) {
        synchronized(lock) {
            saveSession(block(session.value))
        }
    }

    fun setBand(info: BandInfo) {
        band.value = info
    }

    fun setConnection(text: String, connected: Boolean = false) {
        band.value = band.value.copy(connection = text, connected = connected, lastSeenAt = if (connected) System.currentTimeMillis() else band.value.lastSeenAt)
    }

    fun refreshPairing(ctx: Context) {
        val pairing = PairingStore.summary(ctx)
        band.value = band.value.copy(paired = pairing != null, address = pairing?.first.orEmpty())
    }

    fun log(text: String) {
        val entry = LogEntry(System.currentTimeMillis(), text)
        Log.i(TAG, text)
        synchronized(lock) {
            val list = (listOf(entry) + logs.value).take(100)
            logs.value = list
            prefs().edit().putString("logs", logsJson(list).toString()).apply()
        }
    }

    fun clearLogs() {
        synchronized(lock) {
            logs.value = emptyList()
            prefs().edit().remove("logs").apply()
        }
    }

    fun resetSessionToIdle() {
        val s = session.value
        saveSession(SessionSnapshot(running = false, finishedAt = System.currentTimeMillis(), endNote = s.endNote))
    }

    /** Alarm slots/reminders that should be deleted from the band on the next successful connection. */
    fun pendingCleanup(): List<Pair<String, Int>> = runCatching {
        val a = JSONArray(prefs().getString("pending_cleanup", "[]") ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            o.getString("kind") to o.getInt("id")
        }
    }.getOrDefault(emptyList())

    fun addPendingCleanup(kind: String, id: Int) {
        val items = (pendingCleanup() + (kind to id)).distinct()
        savePending(items)
    }

    fun removePendingCleanup(kind: String, id: Int) {
        savePending(pendingCleanup().filterNot { it.first == kind && it.second == id })
    }

    private fun savePending(items: List<Pair<String, Int>>) {
        val a = JSONArray()
        items.forEach { a.put(JSONObject().put("kind", it.first).put("id", it.second)) }
        prefs().edit().putString("pending_cleanup", a.toString()).apply()
    }

    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun configJson(c: AppConfig) = JSONObject()
        .put("durationMin", c.durationMin)
        .put("earliestHour", c.earliestHour).put("earliestMinute", c.earliestMinute)
        .put("latestHour", c.latestHour).put("latestMinute", c.latestMinute)
        .put("confirmMin", c.confirmMin).put("latencyMin", c.latencyMin).put("autoNightly", c.autoNightly)

    private fun readConfig(raw: String?): AppConfig = runCatching {
        val o = JSONObject(raw ?: return@runCatching AppConfig())
        AppConfig(
            durationMin = o.optInt("durationMin", 450).coerceIn(360, 600),
            earliestHour = o.optInt("earliestHour", 23).coerceIn(0, 23),
            earliestMinute = o.optInt("earliestMinute", 0).coerceIn(0, 59),
            latestHour = o.optInt("latestHour", 8).coerceIn(0, 23),
            latestMinute = o.optInt("latestMinute", 0).coerceIn(0, 59),
            confirmMin = o.optInt("confirmMin", 10).coerceIn(3, 30),
            latencyMin = o.optInt("latencyMin", 10).coerceIn(0, 30),
            autoNightly = o.optBoolean("autoNightly", true),
        )
    }.getOrDefault(AppConfig())

    private fun sessionJson(s: SessionSnapshot) = JSONObject()
        .put("running", s.running)
        .put("phase", s.phase?.name ?: JSONObject.NULL)
        .put("armedAt", s.armedAt).put("detectStartAt", s.detectStartAt).put("latestWakeAt", s.latestWakeAt)
        .put("durationMin", s.durationMin).put("confirmMin", s.confirmMin).put("latencyMin", s.latencyMin)
        .put("candidateAt", s.candidateAt ?: JSONObject.NULL)
        .put("onsetAt", s.onsetAt ?: JSONObject.NULL)
        .put("wakeAt", s.wakeAt ?: JSONObject.NULL)
        .put("capped", s.capped)
        .put("backupAt", s.backupAt ?: JSONObject.NULL)
        .put("bandKind", s.bandKind ?: JSONObject.NULL)
        .put("bandId", s.bandId ?: JSONObject.NULL)
        .put("bandDetail", s.bandDetail ?: JSONObject.NULL)
        .put("safetyScheduled", s.safetyScheduled).put("backupScheduled", s.backupScheduled)
        .put("finishedAt", s.finishedAt).put("endNote", s.endNote ?: JSONObject.NULL)

    private fun readSession(raw: String?): SessionSnapshot = runCatching {
        val o = JSONObject(raw ?: return@runCatching SessionSnapshot())
        fun optLong(k: String): Long? = if (o.isNull(k)) null else o.optLong(k)
        fun optInt(k: String): Int? = if (o.isNull(k)) null else o.optInt(k)
        val snap = SessionSnapshot(
            running = o.optBoolean("running", false),
            phase = o.optString("phase").takeIf { it.isNotEmpty() && it != "null" }?.let { runCatching { Phase.valueOf(it) }.getOrNull() },
            armedAt = o.optLong("armedAt", 0),
            detectStartAt = o.optLong("detectStartAt", 0),
            latestWakeAt = o.optLong("latestWakeAt", 0),
            durationMin = o.optInt("durationMin", 450),
            confirmMin = o.optInt("confirmMin", 10),
            latencyMin = o.optInt("latencyMin", 10),
            candidateAt = optLong("candidateAt"),
            onsetAt = optLong("onsetAt"),
            wakeAt = optLong("wakeAt"),
            capped = o.optBoolean("capped", false),
            backupAt = optLong("backupAt"),
            bandKind = o.optString("bandKind").takeIf { it.isNotEmpty() && it != "null" },
            bandId = optInt("bandId"),
            bandDetail = o.optString("bandDetail").takeIf { it.isNotEmpty() && it != "null" },
            safetyScheduled = o.optBoolean("safetyScheduled", false),
            backupScheduled = o.optBoolean("backupScheduled", false),
            finishedAt = o.optLong("finishedAt", 0),
            endNote = o.optString("endNote").takeIf { it.isNotEmpty() && it != "null" },
        )
        // 0.1.x sessions had no detectStartAt and kept a long-lived band polling service.
        if (snap.running && snap.detectStartAt == 0L) {
            legacyAlarmToCancel = snap.latestWakeAt
            SessionSnapshot(
                running = false, phase = Phase.DONE, finishedAt = snap.armedAt,
                endNote = "旧版本会话已失效，已清理旧闹钟，请重新开始今晚",
            )
        } else snap
    }.getOrDefault(SessionSnapshot())

    private fun logsJson(list: List<LogEntry>) = JSONArray().also { a ->
        list.forEach { a.put(JSONObject().put("at", it.at).put("text", it.text)) }
    }

    private fun readLogs(raw: String?): List<LogEntry> = runCatching {
        val a = JSONArray(raw ?: return@runCatching emptyList<LogEntry>())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            LogEntry(o.optLong("at"), o.optString("text"))
        }
    }.getOrDefault(emptyList())
}
