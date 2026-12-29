package com.huhu.sleepwake

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

object Palette {
    val bgTop = Color.parseColor("#0B1020")
    val bgBottom = Color.parseColor("#131528")
    val card = Color.parseColor("#99161C2E")
    val cardStroke = Color.parseColor("#26FFFFFF")
    val text = Color.parseColor("#F8FAFC")
    val muted = Color.parseColor("#9AA3B8")
    val faint = Color.parseColor("#6B748C")
    val gold = Color.parseColor("#FFE4A8")
    val lavender = Color.parseColor("#C4B5FD")
    val green = Color.parseColor("#5EEAD4")
    val red = Color.parseColor("#FDA4AF")
    val ink = Color.parseColor("#221806")
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

fun Context.roundedBg(color: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 1): GradientDrawable =
    GradientDrawable().apply {
        cornerRadius = this@roundedBg.dp(radiusDp).toFloat()
        setColor(color)
        if (strokeColor != null) setStroke(this@roundedBg.dp(strokeDp), strokeColor)
    }

fun Context.label(text: String, size: Float = 12f, color: Int = Palette.muted, spacing: Float = 0f, bold: Boolean = false): TextView =
    TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        letterSpacing = spacing
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        includeFontPadding = false
    }

fun Context.title(text: String, size: Float = 18f, color: Int = Palette.text): TextView =
    TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
    }

fun Context.body(text: String, size: Float = 14f, color: Int = Palette.muted, lineSpacing: Float = 1.35f): TextView =
    TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        setLineSpacing(0f, lineSpacing)
        includeFontPadding = false
    }

fun Context.button(text: String, primary: Boolean = false, danger: Boolean = false, compact: Boolean = false): TextView =
    TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = if (compact) 13f else 16f
        setTextColor(
            when {
                primary -> Palette.ink
                danger -> Palette.red
                else -> Palette.text
            }
        )
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
        setPadding(dp(if (compact) 10 else 18), dp(if (compact) 9 else 15), dp(if (compact) 10 else 18), dp(if (compact) 9 else 15))
        background = when {
            primary -> roundedBg(Palette.gold, 16)
            danger -> roundedBg(Color.parseColor("#1AFDA4AF"), 16, Color.parseColor("#55FDA4AF"))
            else -> roundedBg(Color.parseColor("#14FFFFFF"), 14, Color.parseColor("#33FFFFFF"))
        }
        isClickable = true
        isFocusable = true
    }

fun Context.card(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(18), dp(18), dp(18), dp(18))
    background = roundedBg(Palette.card, 24, Palette.cardStroke)
    elevation = dp(2).toFloat()
}

fun Context.divider(): View = View(this).apply {
    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, this@divider.dp(1)).apply {
        topMargin = this@divider.dp(14)
        bottomMargin = this@divider.dp(14)
    }
    setBackgroundColor(Color.parseColor("#14FFFFFF"))
}

fun Context.selectablePill(text: String, selected: Boolean, sub: String = ""): TextView =
    TextView(this).apply {
        this.text = if (sub.isBlank()) text else "$text\n$sub"
        gravity = Gravity.CENTER
        textSize = 16f
        setTextColor(if (selected) Palette.ink else Palette.text)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(dp(8), dp(12), dp(8), dp(12))
        background = if (selected) roundedBg(Palette.gold, 18) else roundedBg(Color.parseColor("#12FFFFFF"), 18, Color.parseColor("#2EFFFFFF"))
        isClickable = true
        isFocusable = true
    }
