package com.huhu.sleepwake

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** A one-button onboarding page: checks every required permission and opens the next missing one. */
class PermissionGuideActivity : Activity() {
    private lateinit var tvProgress: TextView
    private lateinit var tvSub: TextView
    private lateinit var listBox: LinearLayout
    private lateinit var btnAction: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Palette.bgTop
        window.navigationBarColor = Palette.bgBottom
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        setContentView(buildRoot())
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.bgTop)
        }
        val baseTop = dp(14)
        val baseBottom = dp(22)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), baseTop, dp(18), dp(8))
        }
        val back = label("‹ 返回", 14f, Palette.muted, bold = true).apply {
            setPadding(0, dp(8), dp(14), dp(8))
            setOnClickListener { finish() }
        }
        top.addView(back)
        top.addView(title("权限检查", 21f))

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        tvProgress = title("", 26f)
        content.addView(tvProgress)
        content.addView(space(6))
        tvSub = body("", 13f, Palette.muted, 1.4f)
        content.addView(tvSub)
        content.addView(space(16))
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(listBox)
        content.addView(space(6))
        content.addView(label("ColorOS 还需要在应用详情里允许“自启动”和“后台弹出界面”。", 12f, Palette.faint))
        scroll.addView(content, android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), baseBottom)
        }
        btnAction = button("", primary = true)
        btnAction.textSize = 17f
        btnAction.setOnClickListener { goNext() }
        bottom.addView(btnAction, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56)))
        root.addView(bottom, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            top.setPadding(dp(18), baseTop + bars.top, dp(18), dp(8))
            bottom.setPadding(dp(20), dp(10), dp(20), baseBottom + bars.bottom)
            insets
        }
        return root
    }

    private fun space(h: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }

    private fun render() {
        val items = PermissionGuide.items(this)
        val pending = items.count { it.status != GuideStatus.OK }
        if (pending == 0) {
            tvProgress.text = "全部就绪"
            tvProgress.setTextColor(Palette.green)
            tvSub.text = "所需权限都已允许。点下面按钮返回。"
        } else {
            tvProgress.text = "还差 $pending 项"
            tvProgress.setTextColor(Palette.text)
            tvSub.text = "点下面按钮，按顺序逐项允许；从系统设置返回后会自动检查下一项。"
        }

        listBox.removeAllViews()
        items.forEach { item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = roundedBg(Palette.card, 16, Palette.cardStroke)
            }
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(title(item.title, 15f))
            left.addView(space(3))
            left.addView(label(item.hint, 11.5f, Palette.faint))
            row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val (text, color) = when (item.status) {
                GuideStatus.OK -> "已允许" to Palette.green
                GuideStatus.MISSING -> "未允许" to Palette.gold
                GuideStatus.MANUAL_PENDING -> "待开启" to Palette.lavender
            }
            row.addView(label(text, 13f, color, bold = true))
            listBox.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            })
        }

        btnAction.text = when {
            pending == 0 -> "完成，返回"
            items.any { (it.step == GuideStep.NEARBY || it.step == GuideStep.NOTIFY) && it.status == GuideStatus.MISSING } -> "允许附近设备 / 通知"
            items.any { it.step == GuideStep.BATTERY && it.status == GuideStatus.MISSING } -> "允许忽略电池优化"
            items.any { it.step == GuideStep.EXACT && it.status == GuideStatus.MISSING } -> "允许精确闹钟"
            items.any { it.step == GuideStep.FULLSCREEN && it.status == GuideStatus.MISSING } -> "允许全屏闹钟通知"
            items.any { it.step == GuideStep.MANUAL && it.status == GuideStatus.MANUAL_PENDING } -> "去开启自启动 / 后台弹出界面"
            else -> "完成，返回"
        }
        btnAction.background = roundedBg(Palette.gold, 16)
    }

    private fun goNext() {
        val items = PermissionGuide.items(this)
        if (items.all { it.status == GuideStatus.OK }) {
            finish()
            return
        }
        val runtime = PermissionGuide.runtimePermissionsToRequest(this)
        if (runtime.isNotEmpty()) {
            requestPermissions(runtime, REQ_RUNTIME)
            return
        }
        val next = items.firstOrNull { it.status != GuideStatus.OK } ?: run { finish(); return }
        when (next.step) {
            GuideStep.BATTERY -> if (!PermissionGuide.openBattery(this)) toast("没有找到电池优化设置，请到应用详情手动允许")
            GuideStep.EXACT -> if (!PermissionGuide.openExact(this)) toast("没有找到闹钟权限页，请到应用详情手动允许")
            GuideStep.FULLSCREEN -> if (!PermissionGuide.openFullScreen(this)) toast("没有找到全屏通知页，请到应用详情手动允许")
            GuideStep.MANUAL -> {
                PermissionGuide.setManualDone(this, true)
                if (!PermissionGuide.openAppDetails(this)) toast("请手动打开系统应用设置")
            }
            else -> Unit
        }
        render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_RUNTIME) return
        render()
        if (PermissionGuide.runtimePermissionsToRequest(this).isNotEmpty()) {
            toast("还有系统弹窗权限没允许，可以再点一次，或到应用详情手动开启")
        }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val REQ_RUNTIME = 200
    }
}
