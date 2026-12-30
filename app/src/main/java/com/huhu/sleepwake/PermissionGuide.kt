package com.huhu.sleepwake

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

enum class GuideStep { NEARBY, NOTIFY, BATTERY, EXACT, FULLSCREEN, MANUAL }

enum class GuideStatus { OK, MISSING, MANUAL_PENDING }

data class GuideItem(
    val step: GuideStep,
    val title: String,
    val hint: String,
    val status: GuideStatus,
)

/** Shared permission checks + settings shortcuts used by the main screen and the guide page. */
object PermissionGuide {
    private const val PREFS = "sleepwake_guide"
    private const val KEY_MANUAL = "manual_done"

    fun items(ctx: Context): List<GuideItem> {
        val pm = ctx.packageManager
        fun granted(p: String) = pm.checkPermission(p, ctx.packageName) == PackageManager.PERMISSION_GRANTED
        val nearbyOk = granted(Manifest.permission.BLUETOOTH_CONNECT)
        val notifyOk = (Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)) &&
            notificationsEnabled(ctx) && alarmChannelEnabled(ctx)
        val power = ctx.getSystemService(PowerManager::class.java)
        val batteryOk = power?.isIgnoringBatteryOptimizations(ctx.packageName) == true
        return listOf(
            GuideItem(GuideStep.NEARBY, "附近设备", "用来连接手环", if (nearbyOk) GuideStatus.OK else GuideStatus.MISSING),
            GuideItem(GuideStep.NOTIFY, "通知", "响铃通知与检测提示（含“起床闹钟”渠道）", if (notifyOk) GuideStatus.OK else GuideStatus.MISSING),
            GuideItem(GuideStep.BATTERY, "忽略电池优化", "避免夜间被系统限制", if (batteryOk) GuideStatus.OK else GuideStatus.MISSING),
            GuideItem(GuideStep.EXACT, "精确闹钟", "到点拉起检测与保底", if (canScheduleExact(ctx)) GuideStatus.OK else GuideStatus.MISSING),
            GuideItem(GuideStep.FULLSCREEN, "全屏闹钟通知", "锁屏时弹出响铃页", if (canUseFullScreen(ctx)) GuideStatus.OK else GuideStatus.MISSING),
            GuideItem(
                GuideStep.MANUAL, "自启动 / 后台弹出界面", "ColorOS 应用详情里手动允许",
                if (isManualDone(ctx)) GuideStatus.OK else GuideStatus.MANUAL_PENDING,
            ),
        )
    }

    fun pendingCount(ctx: Context): Int = items(ctx).count { it.status != GuideStatus.OK }

    fun runtimePermissionsToRequest(ctx: Context): Array<String> {
        val missing = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            if (ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.BLUETOOTH_CONNECT)
                missing.add(Manifest.permission.BLUETOOTH_SCAN)
            }
        }
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return missing.toTypedArray()
    }

    fun notificationsEnabled(ctx: Context): Boolean =
        ctx.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true

    /** The alarm notification channel must exist and not be blocked by the user. */
    fun alarmChannelEnabled(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
        val ch = nm.getNotificationChannel(AlarmScheduler.CHANNEL_ALARM) ?: return true
        return ch.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun canScheduleExact(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    fun canUseFullScreen(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        return ctx.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
    }

    fun isManualDone(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_MANUAL, false)

    fun setManualDone(ctx: Context, done: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_MANUAL, done).apply()
    }

    fun openBattery(ctx: Context): Boolean {
        val power = ctx.getSystemService(PowerManager::class.java)
        if (power?.isIgnoringBatteryOptimizations(ctx.packageName) == true) return true
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { ctx.startActivity(direct) }.isSuccess) return true
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { ctx.startActivity(list) }.isSuccess
    }

    fun openExact(ctx: Context): Boolean {
        val i = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { ctx.startActivity(i) }.isSuccess) return true
        return openAppDetails(ctx)
    }

    fun openFullScreen(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 34) {
            val i = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { ctx.startActivity(i) }.isSuccess) return true
        }
        return openAppDetails(ctx)
    }

    fun openAppDetails(ctx: Context): Boolean {
        val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { ctx.startActivity(i) }.isSuccess
    }

    fun openNotifySettings(ctx: Context): Boolean {
        val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { ctx.startActivity(i) }.isSuccess) return true
        return openAppDetails(ctx)
    }

    fun openAlarmChannel(ctx: Context): Boolean {
        val i = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, AlarmScheduler.CHANNEL_ALARM)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { ctx.startActivity(i) }.isSuccess) return true
        return openNotifySettings(ctx)
    }
}
