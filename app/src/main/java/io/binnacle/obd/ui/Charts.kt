package io.binnacle.obd.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import kotlin.math.*

/**
 * Lightweight single-series charts (one axis, recessive grid, thin marks).
 * Touch and drag to inspect a value (the mobile equivalent of hover).
 */
abstract class BaseChart(ctx: Context) : View(ctx) {
    protected val d = resources.displayMetrics.density
    var color = C.ACCENT
    var valueFmt: (Double) -> String = { if (abs(it) >= 100) "%.0f".format(it) else "%.1f".format(it) }
    protected var touchX = -1f
    protected val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.LINE; strokeWidth = 1f }
    protected val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.DIM; textSize = 10 * resources.displayMetrics.density }
    protected val tipBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.CARD2 }
    protected val tipText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.TEXT; textSize = 12 * resources.displayMetrics.density; typeface = Typeface.DEFAULT_BOLD }
    protected val padL get() = 36 * d
    protected val padB get() = 18 * d
    protected val padT get() = 8 * d
    protected val padR get() = 8 * d

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (170 * d).toInt())

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> { parent?.requestDisallowInterceptTouchEvent(true); touchX = e.x }
            else -> touchX = -1f
        }
        invalidate(); return true
    }

    protected fun niceMax(v: Double): Double {
        if (v <= 0) return 1.0
        val p = 10.0.pow(floor(log10(v)))
        return listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * p }.first { it >= v }
    }

    protected fun drawGrid(c: Canvas, lo: Double, hi: Double) {
        val h = height - padB - padT
        for (i in 0..4) {
            val y = padT + h * (1 - i / 4f)
            c.drawLine(padL, y, width - padR, y, grid)
            c.drawText(valueFmt(lo + (hi - lo) * i / 4), 2 * d, y + 4 * d, label)
        }
    }

    protected fun tip(c: Canvas, x: Float, y: Float, s: String) {
        val tw = tipText.measureText(s) + 16 * d
        val tx = (x - tw / 2).coerceIn(0f, width - tw)
        val ty = (y - 34 * d).coerceAtLeast(0f)
        c.drawRoundRect(tx, ty, tx + tw, ty + 24 * d, 6 * d, 6 * d, tipBg)
        c.drawText(s, tx + 8 * d, ty + 16 * d, tipText)
    }

    protected fun empty(c: Canvas) {
        label.textAlign = Paint.Align.CENTER
        c.drawText("No data yet", width / 2f, height / 2f, label)
        label.textAlign = Paint.Align.LEFT
    }
}

class BarChart(ctx: Context) : BaseChart(ctx) {
    var bars: List<Pair<String, Double>> = emptyList()
        set(v) { field = v; invalidate() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        if (bars.isEmpty() || bars.all { it.second == 0.0 }) { empty(c); return }
        val hi = niceMax(bars.maxOf { it.second })
        drawGrid(c, 0.0, hi)
        val w = width - padL - padR; val h = height - padB - padT
        val slot = w / bars.size
        val gap = max(2 * d, slot * 0.18f)
        fill.color = color
        val every = ceil(bars.size / 8.0).toInt().coerceAtLeast(1)
        var sel = -1
        bars.forEachIndexed { i, (lab, v) ->
            val x0 = padL + i * slot + gap / 2; val x1 = padL + (i + 1) * slot - gap / 2
            val top = padT + h * (1 - (v / hi).toFloat())
            val base = padT + h
            if (v > 0) {
                val r = min(4 * d, (x1 - x0) / 2)
                val path = Path().apply { addRoundRect(x0, top, x1, base, floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f), Path.Direction.CW) }
                c.drawPath(path, fill)
            }
            if (i % every == 0) c.drawText(lab, x0, height - 4 * d, label)
            if (touchX in (padL + i * slot)..(padL + (i + 1) * slot)) sel = i
        }
        if (sel >= 0) {
            val (lab, v) = bars[sel]
            tip(c, padL + (sel + 0.5f) * slot, padT + h * (1 - (v / hi).toFloat()), "$lab: ${valueFmt(v)}")
        }
    }
}

class LineChart(ctx: Context) : BaseChart(ctx) {
    /** x is arbitrary (index or time); xFmt labels it. */
    var points: List<Pair<Double, Double>> = emptyList()
        set(v) { field = v.filter { !it.second.isNaN() }; invalidate() }
    var xFmt: (Double) -> String = { "%.0f".format(it) }
    var fixedMin: Double? = null
    var fixedMax: Double? = null
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.CARD; style = Paint.Style.STROKE }
    private val cross = Paint().apply { color = C.DIM; strokeWidth = 1f }

    override fun onDraw(c: Canvas) {
        if (points.size < 2) { empty(c); return }
        val xs = points.map { it.first }; val ys = points.map { it.second }
        val lo = fixedMin ?: min(0.0, ys.min()); val hi = fixedMax ?: niceMax(ys.max())
        drawGrid(c, lo, hi)
        val w = width - padL - padR; val h = height - padB - padT
        val x0 = xs.min(); val x1 = xs.max().let { if (it == x0) x0 + 1 else it }
        fun px(x: Double) = padL + ((x - x0) / (x1 - x0) * w).toFloat()
        fun py(y: Double) = padT + h * (1 - ((y - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f))
        line.color = color; line.strokeWidth = 2 * d
        val path = Path()
        points.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(px(x), py(y)) else path.lineTo(px(x), py(y)) }
        c.drawPath(path, line)
        if (points.size <= 40) {
            dot.color = color; ring.strokeWidth = 2 * d
            points.forEach { (x, y) -> c.drawCircle(px(x), py(y), 4 * d, dot); c.drawCircle(px(x), py(y), 5 * d, ring) }
        }
        c.drawText(xFmt(x0), padL, height - 4 * d, label)
        label.textAlign = Paint.Align.RIGHT
        c.drawText(xFmt(x1), width - padR, height - 4 * d, label)
        label.textAlign = Paint.Align.LEFT
        if (touchX >= 0) {
            val near = points.minByOrNull { abs(px(it.first) - touchX) }!!
            val x = px(near.first)
            c.drawLine(x, padT, x, padT + h, cross)
            dot.color = color; c.drawCircle(x, py(near.second), 5 * d, dot)
            tip(c, x, py(near.second), "${xFmt(near.first)}: ${valueFmt(near.second)}")
        }
    }
}

/** GPS track drawn on a plain equirectangular projection, coloured by speed, with event markers. */
class TrackView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    var points: List<Triple<Double, Double, Double>> = emptyList() // lat, lon, speedKph
        set(v) { field = v.filter { !it.first.isNaN() && !it.second.isNaN() && it.first != 0.0 }; invalidate() }
    var events: List<Triple<Double, Double, Int>> = emptyList() // lat, lon, color
        set(v) { field = v; invalidate() }
    private val seg = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 3f * resources.displayMetrics.density; strokeCap = Paint.Cap.ROUND }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.BG; style = Paint.Style.STROKE; strokeWidth = 2f * resources.displayMetrics.density }
    private val bg = Paint().apply { color = C.CARD }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.DIM; textSize = 11 * resources.displayMetrics.density }

    override fun onMeasure(w: Int, h: Int) { val ww = MeasureSpec.getSize(w); setMeasuredDimension(ww, (ww * 0.75f).toInt()) }

    private fun speedColor(f: Double): Int {
        // Single-hue sequential ramp: dim -> accent as speed rises.
        val t = f.coerceIn(0.0, 1.0).toFloat()
        val a = Color.valueOf(0xFF3A4A5E.toInt()); val b = Color.valueOf(C.ACCENT)
        return Color.rgb(a.red() + (b.red() - a.red()) * t, a.green() + (b.green() - a.green()) * t, a.blue() + (b.blue() - a.blue()) * t)
    }

    override fun onDraw(c: Canvas) {
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 14 * d, 14 * d, bg)
        if (points.size < 2) { txt.textAlign = Paint.Align.CENTER; c.drawText("No GPS track for this trip", width / 2f, height / 2f, txt); return }
        val lat0 = points.minOf { it.first }; val lat1 = points.maxOf { it.first }
        val lon0 = points.minOf { it.second }; val lon1 = points.maxOf { it.second }
        val k = cos(Math.toRadians((lat0 + lat1) / 2))
        val spanX = max((lon1 - lon0) * k, 1e-5); val spanY = max(lat1 - lat0, 1e-5)
        val pad = 16 * d
        val scale = min((width - 2 * pad) / spanX, (height - 2 * pad) / spanY)
        val ox = (width - spanX * scale) / 2; val oy = (height - spanY * scale) / 2
        fun x(lon: Double) = (ox + (lon - lon0) * k * scale).toFloat()
        fun y(lat: Double) = (height - oy - (lat - lat0) * scale).toFloat()
        val vmax = max(points.maxOf { if (it.third.isNaN()) 0.0 else it.third }, 1.0)
        for (i in 1 until points.size) {
            val p = points[i - 1]; val q = points[i]
            seg.color = speedColor((if (q.third.isNaN()) 0.0 else q.third) / vmax)
            c.drawLine(x(p.second), y(p.first), x(q.second), y(q.first), seg)
        }
        mark.color = C.GOOD; c.drawCircle(x(points.first().second), y(points.first().first), 6 * d, mark)
        mark.color = C.TEXT; c.drawCircle(x(points.last().second), y(points.last().first), 6 * d, mark)
        for ((la, lo, col) in events) {
            if (la.isNaN() || la == 0.0) continue
            mark.color = col
            c.drawCircle(x(lo), y(la), 5 * d, mark); c.drawCircle(x(lo), y(la), 6 * d, ringP)
        }
        txt.textAlign = Paint.Align.LEFT
        c.drawText("● start  ○ end  · color = speed", 10 * d, height - 8 * d, txt)
    }
}
