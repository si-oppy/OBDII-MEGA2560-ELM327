package io.binnacle.obd.ui

import android.content.Context
import android.graphics.*
import android.view.View
import io.binnacle.obd.core.Units
import io.binnacle.obd.obd.Channel
import kotlin.math.*

class GaugeView(ctx: Context) : View(ctx) {
    enum class Style { DIAL, DIGITAL }

    var channel: Channel? = null
    var style = Style.DIAL
    var imperial = true
    var value: Double? = null
        set(v) { field = v; invalidate() }
    /** Above this (display units) the gauge turns red. */
    var redFrom: Double? = null

    private val d = resources.displayMetrics.density
    private val arcBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = C.CARD2 }
    private val arcFg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.DIM; strokeWidth = 1.5f * d }
    private val needle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.TEXT; strokeWidth = 3f * d; strokeCap = Paint.Cap.ROUND }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.DIM; textAlign = Paint.Align.CENTER }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.CARD }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d; color = C.LINE }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = if (style == Style.DIAL) {
            min((w * 0.84f).toInt(), (240 * d).toInt()).coerceAtLeast((110 * d).toInt())
        } else {
            (w * 0.56f).toInt().coerceIn((96 * d).toInt(), (150 * d).toInt())
        }
        setMeasuredDimension(w, h)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        rect.set(0.5f * d, 0.5f * d, w - 0.5f * d, h - 0.5f * d)
        c.drawRoundRect(rect, 14 * d, 14 * d, bg)
        val ch = channel ?: run {
            c.drawRoundRect(rect, 14 * d, 14 * d, border)
            small.textSize = 14 * d; c.drawText("+ Add gauge", w / 2, h / 2, small); return
        }
        val raw = value
        val shown = raw?.takeIf { !it.isNaN() }?.let { Units.shown(ch, it, imperial) }
        val minMax = Units.shown(ch, ch.min, imperial)
        val text = Units.format(ch, raw, imperial)
        val unit = if (ch.fmt != null) "" else shown?.unit ?: Units.convert(ch.unit, 0.0, imperial).second
        val frac = shown?.let { ((it.value - minMax.min) / (minMax.max - minMax.min)).coerceIn(0.0, 1.0) } ?: 0.0
        val red = redFrom?.let { r -> shown != null && shown.value >= r } ?: false
        val col = if (red) C.BAD else C.ACCENT
        border.color = if (red) C.BAD else C.LINE
        c.drawRoundRect(rect, 14 * d, 14 * d, border)

        if (style == Style.DIGITAL) {
            small.textSize = 12 * d
            c.drawText(ch.short.uppercase(), w / 2, 20 * d, small)
            big.textSize = min(h * 0.42f, w / max(3f, text.length * 0.62f)); big.color = if (red) C.BAD else C.TEXT
            c.drawText(text, w / 2, h * 0.62f, big)
            small.textSize = 12 * d
            c.drawText(unit, w / 2, h * 0.84f, small)
            arcFg.color = col; arcFg.strokeWidth = 4 * d
            c.drawLine(12 * d, h - 7 * d, 12 * d + (w - 24 * d) * frac.toFloat(), h - 7 * d, arcFg)
            return
        }

        val cx = w / 2; val cy = h * 0.56f
        val r = min(w * 0.40f, h * 0.48f)
        val sw = r * 0.13f
        arcBg.strokeWidth = sw; arcFg.strokeWidth = sw; arcFg.color = col
        rect.set(cx - r, cy - r, cx + r, cy + r)
        val start = 150f; val sweep = 240f
        c.drawArc(rect, start, sweep, false, arcBg)
        if (shown != null) c.drawArc(rect, start, (sweep * frac).toFloat().coerceAtLeast(0.5f), false, arcFg)
        for (i in 0..10) {
            val a = Math.toRadians((start + sweep * i / 10f).toDouble())
            val r1 = r - sw * 0.9f; val r2 = r1 - (if (i % 5 == 0) r * 0.14f else r * 0.07f)
            c.drawLine(cx + r1 * cos(a).toFloat(), cy + r1 * sin(a).toFloat(), cx + r2 * cos(a).toFloat(), cy + r2 * sin(a).toFloat(), tick)
        }
        if (shown != null) {
            val a = Math.toRadians((start + sweep * frac).toDouble())
            val rn = r * 0.62f
            needle.color = if (red) C.BAD else C.TEXT
            c.drawLine(cx + rn * 0.35f * cos(a).toFloat(), cy + rn * 0.35f * sin(a).toFloat(), cx + rn * cos(a).toFloat(), cy + rn * sin(a).toFloat(), needle)
        }
        big.color = if (red) C.BAD else C.TEXT
        big.textSize = min(r * 0.42f, r * 1.6f / max(2.5f, text.length * 0.6f))
        c.drawText(text, cx, cy + big.textSize * 0.35f, big)
        small.textSize = max(10 * d, r * 0.16f)
        c.drawText(unit, cx, cy + r * 0.48f, small)
        small.textSize = max(11 * d, r * 0.17f)
        c.drawText(ch.short, cx, h - 8 * d, small)
        small.textSize = 9 * d
        c.drawText(Units.num(minMax.min), cx - r * 0.72f, cy + r * 0.86f, small)
        c.drawText(Units.num(minMax.max), cx + r * 0.72f, cy + r * 0.86f, small)
    }
}
