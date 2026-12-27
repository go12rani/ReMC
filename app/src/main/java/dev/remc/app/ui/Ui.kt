package dev.remc.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Colors for the dashboards (same tokens as assets/web/app.css). Chart chrome and status colors follow the dataviz
 * reference palette; one accent hue (validated in both modes) for all sparklines — every chart here is single-series.
 */
class Palette(
    val night: Boolean,
    val page: Int, val surface: Int, val ink: Int, val ink2: Int, val grid: Int, val border: Int,
    val accent: Int, val track: Int,
) {
    // status colors are fixed (never themed) and always shown with an icon + label
    val good = 0xFF0AAC23.toInt(); val warning = 0xFFFBB315.toInt(); val serious = 0xFFF18A59.toInt(); val critical = 0xFFDC3C3D.toInt()

    companion object {
        fun of(ctx: Context): Palette {
            val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            return if (night) Palette(true, 0xFF0B0B0B.toInt(), 0xFF191919.toInt(), 0xFFEFEFEF.toInt(), 0xFF9C9C9C.toInt(),
                0xFF303030.toInt(), 0x1AFFFFFF, 0xFF338CED.toInt(), 0xFF0E3D7E.toInt())
            else Palette(false, 0xFFF9F9F9.toInt(), 0xFFFFFFFF.toInt(), 0xFF191919.toInt(), 0xFF666666.toInt(),
                0xFFE7E7E7.toInt(), 0x1A0B0B0B, 0xFF257DE0.toInt(), 0xFFCCE3FD.toInt())
        }
    }
}

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()

fun Context.label(text: CharSequence = "", size: Float = 14f, color: Int, bold: Boolean = false) = TextView(this).apply {
    this.text = text; textSize = size; setTextColor(color)
    if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
}

/** Rounded surface with a hairline ring. */
fun Context.card(p: Palette, pad: Int = 14): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = GradientDrawable().apply { setColor(p.surface); cornerRadius = dp(12).toFloat(); setStroke(dp(1), p.border) }
    setPadding(dp(pad), dp(pad - 2), dp(pad), dp(pad))
}

fun LinearLayout.gap(dp: Int) = addView(View(context), LinearLayout.LayoutParams(1, context.dp(dp)))

/** Small filled circle used as the "icon" half of a status (status color never carries meaning alone). */
class Dot(ctx: Context) : View(ctx) {
    var color = 0; set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) { paint.color = color; c.drawCircle(width / 2f, height / 2f, minOf(width, height) / 2f, paint) }
}

/**
 * Single-series sparkline: 2dp line in the accent, hairline baseline, 8dp end marker. Touch and drag to read a
 * point (crosshair + value), since a phone has no hover.
 */
class Sparkline(ctx: Context, private val p: Palette) : View(ctx) {
    private var times: List<Long> = emptyList()
    private var values: List<Float> = emptyList()
    /** Max of the y scale; null = auto (max of data, at least [minMax]). */
    var fixedMax: Float? = null
    var minMax = 1f
    var format: (Float) -> String = { "%.0f".format(it) }
    /** The x axis is time: the last [windowMs] end at the right edge, so a fresh server draws a short line, not a fake trend. */
    var windowMs = dev.remc.app.server.Metrics.PERIOD_MS * dev.remc.app.server.Metrics.HISTORY
    private var touchX = -1f
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(2).toFloat(); color = p.accent; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val base = Paint().apply { strokeWidth = ctx.dp(1).toFloat(); color = p.grid }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.accent }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.surface }
    private val cross = Paint().apply { strokeWidth = ctx.dp(1).toFloat(); color = p.ink2 }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.ink; textSize = ctx.dp(11).toFloat() }
    private val path = Path()

    /** [t] in epoch ms (oldest first), same length as [v]. */
    fun set(t: List<Long>, v: List<Float>) {
        if (t == times && v == values) return
        times = t; values = v; invalidate()
    }

    private fun x(i: Int): Float {
        val pad = context.dp(5).toFloat(); val w = width - 2 * pad
        val age = (times.last() - times[i]).toFloat() / windowMs
        return pad + w * (1f - age.coerceIn(0f, 1f))
    }

    private fun y(v: Float, max: Float): Float {
        val pad = context.dp(5).toFloat(); val h = height - 2 * pad
        return pad + h - h * (v / max).coerceIn(0f, 1f)
    }

    override fun onDraw(c: Canvas) {
        val y0 = height - context.dp(5).toFloat()
        c.drawLine(0f, y0, width.toFloat(), y0, base)
        if (values.isEmpty() || times.size != values.size) return
        val max = fixedMax ?: maxOf(values.max(), minMax)
        path.reset()
        values.forEachIndexed { i, v -> if (i == 0) path.moveTo(x(i), y(v, max)) else path.lineTo(x(i), y(v, max)) }
        c.drawPath(path, line)
        val last = values.size - 1
        c.drawCircle(x(last), y(values[last], max), context.dp(5).toFloat(), ring)
        c.drawCircle(x(last), y(values[last], max), context.dp(4).toFloat(), dot)
        if (touchX >= 0) {
            val i = values.indices.minBy { kotlin.math.abs(x(it) - touchX) }
            val px = x(i); val py = y(values[i], max)
            c.drawLine(px, 0f, px, height.toFloat(), cross)
            c.drawCircle(px, py, context.dp(4).toFloat(), dot)
            val ago = ((times.last() - times[i]) / 1000).toInt()
            val s = format(values[i]) + if (ago < 3) " · 지금" else " · ${if (ago >= 60) "${ago / 60}분" else "${ago}초"} 전"
            val tw = txt.measureText(s)
            c.drawText(s, (px + context.dp(6)).let { if (it + tw > width) px - tw - context.dp(6) else it }, txt.textSize, txt)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> { parent?.requestDisallowInterceptTouchEvent(true); touchX = e.x }
            else -> touchX = -1f
        }
        invalidate(); return true
    }
}

/** Ratio against a limit: same-ramp track, fill colored by severity (accent → warning → critical). */
class Meter(ctx: Context, private val p: Palette) : View(ctx) {
    var fraction = 0f; set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var warnAt = 0.75f; var critAt = 0.9f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    override fun onDraw(c: Canvas) {
        val rad = height / 2f
        paint.color = p.track; r.set(0f, 0f, width.toFloat(), height.toFloat()); c.drawRoundRect(r, rad, rad, paint)
        if (fraction <= 0f) return
        paint.color = when { fraction >= critAt -> p.critical; fraction >= warnAt -> p.warning; else -> p.accent }
        r.set(0f, 0f, maxOf(height.toFloat(), width * fraction), height.toFloat()); c.drawRoundRect(r, rad, rad, paint)
    }
}

/** Stat tile: label · value · sub line · optional figure (sparkline or meter). */
class StatTile(ctx: Context, p: Palette, labelText: String) : LinearLayout(ctx) {
    val value: TextView = ctx.label("—", 20f, p.ink, bold = true)
    val sub: TextView = ctx.label("", 12f, p.ink2)
    init {
        orientation = VERTICAL
        background = GradientDrawable().apply { setColor(p.surface); cornerRadius = ctx.dp(12).toFloat(); setStroke(ctx.dp(1), p.border) }
        setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(10))
        addView(ctx.label(labelText, 12f, p.ink2))
        addView(value); addView(sub)
    }
    fun figure(v: View, heightDp: Int) { addView(v, LayoutParams(-1, context.dp(heightDp)).apply { topMargin = context.dp(6) }) }
}

/** Rows of [cols] equal-width tiles. Fillers must be match_parent too: one fixed-height child collapses the row to it. */
fun Context.grid(views: List<View>, cols: Int = 2, gapDp: Int = 8): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    views.chunked(cols).forEachIndexed { r, row ->
        addView(LinearLayout(context).apply {
            row.forEachIndexed { i, v ->
                addView(v, LinearLayout.LayoutParams(0, -1, 1f).apply { if (i > 0) leftMargin = dp(gapDp) })
            }
            repeat(cols - row.size) { addView(View(context), LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(gapDp) }) }
        }, LinearLayout.LayoutParams(-1, -2).apply { if (r > 0) topMargin = dp(gapDp) })
    }
}

object Fmt {
    fun mb(mb: Long): String = if (mb >= 1024) "%.1fGB".format(mb / 1024.0) else "${mb}MB"
    fun bytes(b: Long): String = when {
        b >= 1L shl 30 -> "%.1fGB".format(b / 1073741824.0)
        b >= 1L shl 20 -> "%.1fMB".format(b / 1048576.0)
        else -> "${(b + 1023) / 1024}KB"
    }
    fun duration(sec: Long): String = when {
        sec < 60 -> "${sec}초"
        sec < 3600 -> "${sec / 60}분"
        sec < 86400 -> "${sec / 3600}시간 ${sec % 3600 / 60}분"
        else -> "${sec / 86400}일 ${sec % 86400 / 3600}시간"
    }
}
