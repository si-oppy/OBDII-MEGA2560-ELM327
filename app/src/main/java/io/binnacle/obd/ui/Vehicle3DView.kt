package io.binnacle.obd.ui

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import kotlin.math.*

/**
 * Interactive 8-angle isometric pixel-art sprite-sheet vehicle renderer driven by live OBD/sensor data.
 * Uses pre-rendered Jeep Wrangler JK sprite strips from assets/jeep/:
 *   - base.png (parked)
 *   - idle_1..5.png (engine idling with exhaust puffs)
 *   - drive_1..5.png (driving with kicked-up dust & gravel debris)
 *   - doors_driver / doors_passenger / doors_both / doors_rear / doors_all (articulated doors & rear hatch)
 * Supports 360° touch-drag turntable orbit, camera presets, scrolling directional trail,
 * headlight beams, brake light glow, blinking hazard/turn indicators, and hue tinting.
 */
class Vehicle3DView(ctx: Context) : View(ctx) {

    enum class ModelType { JEEP_JK, GENERIC_SUV }

    // --- Live telemetry & state inputs ---
    var modelType: ModelType = ModelType.JEEP_JK
    var bodyColor: Int = 0 // 0 = Original sprite palette; non-zero = hue/tint shift
    var imperial: Boolean = true

    var speedKph: Double = 0.0
    var rpm: Double = 0.0
    var throttlePct: Double = 0.0
    var accelG: Double = 0.0
    var coolantC: Double = 85.0
    var gearText: String = "–"
    var steerTarget: Float = 0f

    var headlightsOn: Boolean = false
    var highBeamsOn: Boolean = false
    var brakeOn: Boolean = false
    var hazardsOn: Boolean = false
    var blinkLeftOn: Boolean = false
    var blinkRightOn: Boolean = false

    var doorFLOpen: Boolean = false
    var doorFROpen: Boolean = false
    var doorRLOpen: Boolean = false
    var doorRROpen: Boolean = false
    var tailgateOpen: Boolean = false

    var autoOrbit: Boolean = false

    // --- Turntable angle state (0..8 continuous; 0=Front, 1=FL 3/4, 2=Left, 3=RL 3/4, 4=Rear, 5=RR 3/4, 6=Right, 7=FR 3/4) ---
    var camYaw: Float = 1.0f
    var camPitch: Float = 0.35f
    private var targetAngle: Float? = null
    private var lastTouchX = 0f
    private var lastTapTs = 0L

    // --- Animation state ---
    private var animPhase = 0f
    private var roadOffset = 0f
    private var lastFrameNs = 0L
    private var running = false

    // --- Cached sprite strips (8 frames per strip) ---
    private val sheetCache = HashMap<String, Bitmap>()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val bgRect = RectF()
    private val clipPath = Path()
    private val beamPath = Path()

    private val d = resources.displayMetrics.density
    private val spritePaint = Paint().apply { isFilterBitmap = false; isAntiAlias = false; isDither = false }
    private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val hudBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB80E1116.toInt() }
    private val hudText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.TEXT; textSize = 12f * d; typeface = Typeface.DEFAULT_BOLD
    }
    private val hudDim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.DIM; textSize = 10f * d }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * d; color = C.LINE
    }
    private val skyPaint = Paint()

    // Forward direction vector in screen space for each of the 8 turntable angles
    // 0:Front(down), 1:FL3/4(down-left), 2:Left(left), 3:RL3/4(up-left),
    // 4:Rear(up), 5:RR3/4(up-right), 6:Right(right), 7:FR3/4(down-right)
    private val fwdX = floatArrayOf(0f, -0.82f, -1.0f, -0.82f, 0f, 0.82f, 1.0f, 0.82f)
    private val fwdY = floatArrayOf(0.58f, 0.42f, 0.0f, -0.42f, -0.58f, -0.42f, 0.0f, 0.42f)

    private var lastTintColor = Int.MIN_VALUE

    /** Sets turntable preset by angle index (0=Front, 1=FL 3/4, 2=Left, 4=Rear, 6=Right, 7=FR 3/4). */
    fun setCameraPreset(angleIndex: Float, pitch: Float = 0.35f) {
        autoOrbit = false
        targetAngle = ((angleIndex % 8f) + 8f) % 8f
        camPitch = pitch
    }

    fun startAnim() {
        if (running) return
        running = true
        lastFrameNs = System.nanoTime()
        postInvalidateOnAnimation()
    }

    fun stopAnim() {
        running = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnim()
    }

    override fun onDetachedFromWindow() {
        stopAnim()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = ev.x
                autoOrbit = false; targetAngle = null
                val now = System.currentTimeMillis()
                if (now - lastTapTs < 280) setCameraPreset(1.0f)
                lastTapTs = now
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - lastTouchX
                lastTouchX = ev.x
                // Smooth 360-degree drag across the 8 turntable views
                camYaw = ((camYaw - dx / (width.coerceAtLeast(1) * 0.14f)) % 8f + 8f) % 8f
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                // Gently snap to nearest clean angle
                targetAngle = (camYaw.roundToInt() % 8).toFloat()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xFF121924.toInt(), 0xFF1A222E.toInt(), 0xFF231F1B.toInt()),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun loadSheet(name: String): Bitmap? {
        sheetCache[name]?.let { return it }
        return runCatching {
            context.assets.open("jeep/$name").use { inp ->
                BitmapFactory.decodeStream(inp)?.also { sheetCache[name] = it }
            }
        }.getOrNull()
    }

    private fun pickSheetName(): String {
        val drv = doorFLOpen || doorRLOpen
        val pas = doorFROpen || doorRROpen
        val rear = tailgateOpen
        if (drv || pas || rear) {
            return when {
                drv && pas && rear -> "doors_all.png"
                drv && pas -> "doors_both.png"
                drv -> "doors_driver.png"
                pas -> "doors_passenger.png"
                else -> "doors_rear.png"
            }
        }
        return when {
            speedKph > 2.5 -> "drive_${(animPhase.toInt() % 3) + 1}.png"
            rpm > 350.0 -> if ((animPhase.toInt() and 1) == 0) "idle_1.png" else "base.png"
            else -> "base.png"
        }
    }

    private fun updateTintFilter() {
        if (lastTintColor == bodyColor) return
        lastTintColor = bodyColor
        if (bodyColor == 0) {
            spritePaint.colorFilter = null
            return
        }
        // Subtle hue-shift matrix so the original slate-blue Jeep can be tinted cleanly
        val hsv = FloatArray(3)
        Color.colorToHSV(bodyColor, hsv)
        val baseHue = 212f // original sprite sheet Jeep hue (slate blue)
        val deltaRad = Math.toRadians((hsv[0] - baseHue).toDouble())
        val cosA = cos(deltaRad).toFloat()
        val sinA = sin(deltaRad).toFloat()
        val m = floatArrayOf(
            0.213f + cosA * 0.787f - sinA * 0.213f, 0.715f - cosA * 0.715f - sinA * 0.715f, 0.072f - cosA * 0.072f + sinA * 0.928f, 0f, 0f,
            0.213f - cosA * 0.213f + sinA * 0.143f, 0.715f + cosA * 0.285f + sinA * 0.140f, 0.072f - cosA * 0.072f - sinA * 0.283f, 0f, 0f,
            0.213f - cosA * 0.213f - sinA * 0.787f, 0.715f - cosA * 0.715f + sinA * 0.715f, 0.072f + cosA * 0.928f + sinA * 0.072f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
        spritePaint.colorFilter = ColorMatrixColorFilter(ColorMatrix(m))
    }

    override fun onDraw(c: Canvas) {
        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1e9f).coerceIn(0.001f, 0.05f)
        lastFrameNs = nowNs

        stepSimulation(dt)
        updateTintFilter()

        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 1f || h <= 1f) return

        bgRect.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(bgRect, 14 * d, 14 * d, Path.Direction.CW)
        c.save()
        c.clipPath(clipPath)
        c.drawRect(bgRect, skyPaint)

        val angleIdx = ((camYaw.roundToInt() % 8) + 8) % 8
        val fx = fwdX[angleIdx]
        val fy = fwdY[angleIdx]

        // 1. Isometric scrolling ground stage beneath the Jeep
        drawGroundStage(c, w, h, fx, fy)

        // 2. Headlight ground beams (projected forward along current facing angle)
        if (headlightsOn || highBeamsOn) {
            drawHeadlightBeams(c, w, h, fx, fy)
        }

        // 3. Draw the active pixel-art sprite frame!
        val bmp = loadSheet(pickSheetName())
        if (bmp != null) {
            val cellW = bmp.width / 8
            val cellH = bmp.height
            srcRect.set(angleIdx * cellW, 0, (angleIdx + 1) * cellW, cellH)

            val scale = min((w * 0.88f) / cellW, (h * 0.78f) / cellH)
            val dw = cellW * scale
            val dh = cellH * scale
            val mps = (speedKph / 3.6).toFloat().coerceAtLeast(0f)
            val vibY = when {
                mps > 1.0f -> (sin(roadOffset * 0.45f) * 1.8f * d * (mps / 15f).coerceIn(0.3f, 1.3f))
                rpm > 350.0 -> (sin(nowNs / 1.8e7) * 0.8f * d).toFloat()
                else -> 0f
            }
            val cx = w * 0.5f
            val cy = h * 0.56f + vibY
            dstRect.set(cx - dw * 0.5f, cy - dh * 0.5f, cx + dw * 0.5f, cy + dh * 0.5f)
            c.drawBitmap(bmp, srcRect, dstRect, spritePaint)

            // 4. Dynamic light glows (headlights, brake lights, hazards, overheat)
            drawLightOverlays(c, cx, cy, dw, dh, angleIdx, fx, fy, nowNs)
        }

        // 5. Crisp native-res HUD overlay
        drawHud(c, w, h)

        c.restore()
        c.drawRoundRect(bgRect, 14 * d, 14 * d, borderPaint)

        if (running) postInvalidateOnAnimation()
    }

    private fun drawGroundStage(c: Canvas, w: Float, h: Float, fx: Float, fy: Float) {
        val cx = w * 0.5f
        val cy = h * 0.66f
        val rx = w * 0.46f
        val ry = h * 0.24f

        // Warm desert trail ellipse pad
        groundPaint.color = 0xFF2A241E.toInt()
        c.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, groundPaint)
        groundPaint.color = 0xFF221D18.toInt()
        c.drawOval(cx - rx * 0.82f, cy - ry * 0.82f, cx + rx * 0.82f, cy + ry * 0.82f, groundPaint)

        // Scrolling directional trail markers moving backward relative to Jeep heading
        val step = 28f * d
        val off = (roadOffset * 14f * d) % step
        linePaint.color = 0x30C8B589
        // Perpendicular vector for cross-dashes
        val px = -fy; val py = fx
        val len = sqrt(fx * fx + fy * fy).coerceAtLeast(0.01f)
        val ux = fx / len; val uy = fy / len
        val pnx = px / len; val pny = py / len

        for (k in -4..4) {
            val dist = k * step - off
            val mx = cx + ux * dist
            val my = cy + uy * dist * 0.6f
            val dashHalf = 18f * d
            c.drawLine(
                mx - pnx * dashHalf, my - pny * dashHalf * 0.6f,
                mx + pnx * dashHalf, my + pny * dashHalf * 0.6f,
                linePaint
            )
        }
    }

    private fun drawHeadlightBeams(c: Canvas, w: Float, h: Float, fx: Float, fy: Float) {
        val cx = w * 0.5f
        val cy = h * 0.60f
        val len = sqrt(fx * fx + fy * fy).coerceAtLeast(0.01f)
        val ux = fx / len; val uy = fy / len
        val px = -uy; val py = ux

        val startDist = min(w, h) * 0.20f
        val beamLen = min(w, h) * (if (highBeamsOn) 0.55f else 0.36f)
        val spread = min(w, h) * (if (highBeamsOn) 0.24f else 0.16f)

        val sx = cx + ux * startDist
        val sy = cy + uy * startDist * 0.72f
        val ex = cx + ux * (startDist + beamLen)
        val ey = cy + uy * (startDist + beamLen) * 0.72f

        beamPath.reset()
        beamPath.moveTo(sx - px * 16 * d, sy - py * 12 * d)
        beamPath.lineTo(sx + px * 16 * d, sy + py * 12 * d)
        beamPath.lineTo(ex + px * spread, ey + py * spread * 0.65f)
        beamPath.lineTo(ex - px * spread, ey - py * spread * 0.65f)
        beamPath.close()

        glowPaint.color = if (highBeamsOn) 0x4CEAF6FF else 0x38FFF1B8
        c.drawPath(beamPath, glowPaint)
    }

    private fun drawLightOverlays(
        c: Canvas, cx: Float, cy: Float, dw: Float, dh: Float,
        angleIdx: Int, fx: Float, fy: Float, nowNs: Long
    ) {
        val blinkOn = ((nowNs / 380_000_000L) % 2L == 0L)
        val braking = brakeOn || accelG < -0.08
        val frontVisible = angleIdx in listOf(0, 1, 7)
        val rearVisible = angleIdx in listOf(3, 4, 5)

        // Headlight lens glow
        if ((headlightsOn || highBeamsOn) && frontVisible) {
            val hx = cx + fx * dw * 0.22f
            val hy = cy + dh * 0.08f + fy * dh * 0.10f
            glowPaint.color = if (highBeamsOn) 0x99FFFFFF.toInt() else 0x77FFF2B8
            c.drawCircle(hx - dw * 0.09f, hy, 12 * d, glowPaint)
            c.drawCircle(hx + dw * 0.09f, hy, 12 * d, glowPaint)
        }

        // Brake light glow
        if (braking && rearVisible) {
            val rx = cx - fx * dw * 0.22f
            val ry = cy + dh * 0.06f - fy * dh * 0.10f
            glowPaint.color = 0xAAFF2424.toInt()
            c.drawCircle(rx - dw * 0.11f, ry, 11 * d, glowPaint)
            c.drawCircle(rx + dw * 0.11f, ry, 11 * d, glowPaint)
        }

        // Hazard / turn signal amber blink
        if (blinkOn && (hazardsOn || blinkLeftOn || blinkRightOn)) {
            glowPaint.color = 0xAAFFB800.toInt()
            if (frontVisible) {
                val hx = cx + fx * dw * 0.22f
                val hy = cy + dh * 0.12f + fy * dh * 0.10f
                if (hazardsOn || blinkLeftOn) c.drawCircle(hx - dw * 0.11f, hy, 8 * d, glowPaint)
                if (hazardsOn || blinkRightOn) c.drawCircle(hx + dw * 0.11f, hy, 8 * d, glowPaint)
            }
            if (rearVisible) {
                val rx = cx - fx * dw * 0.22f
                val ry = cy + dh * 0.10f - fy * dh * 0.10f
                if (hazardsOn || blinkLeftOn) c.drawCircle(rx - dw * 0.12f, ry, 8 * d, glowPaint)
                if (hazardsOn || blinkRightOn) c.drawCircle(rx + dw * 0.12f, ry, 8 * d, glowPaint)
            }
        }

        // Overheat red warning glow
        if (coolantC > 108.0) {
            val pulse = (0.5 + 0.5 * sin(nowNs / 2.2e8)).toFloat()
            glowPaint.color = Color.argb((pulse * 110).toInt(), 255, 59, 48)
            c.drawCircle(cx + fx * dw * 0.14f, cy + dh * 0.04f, 26 * d, glowPaint)
        }
    }

    private fun drawHud(c: Canvas, w: Float, h: Float) {
        val spd = if (imperial) "${(speedKph * 0.621371).roundToInt()} mph" else "${speedKph.roundToInt()} km/h"
        val r = "${rpm.roundToInt()} rpm"
        val cool = if (imperial) "${(coolantC * 9 / 5 + 32).roundToInt()}°F" else "${coolantC.roundToInt()}°C"
        val gStr = "%+.2fg".format(accelG)

        val pad = 8 * d
        val pillH = 26 * d
        val pillRect = RectF(pad, pad, w - pad, pad + pillH)
        c.drawRoundRect(pillRect, 8 * d, 8 * d, hudBg)

        val y = pad + 17 * d
        hudText.textAlign = Paint.Align.LEFT
        hudText.color = C.ACCENT
        c.drawText("$spd  ·  $r  ·  G:$gearText", pad + 10 * d, y, hudText)

        hudText.textAlign = Paint.Align.RIGHT
        hudText.color = if (coolantC > 108) C.BAD else C.TEXT
        c.drawText("$cool  ·  $gStr", w - pad - 10 * d, y, hudText)

        hudDim.textAlign = Paint.Align.LEFT
        c.drawText("Drag to spin 360° · Double-tap to reset", pad + 4 * d, h - 8 * d, hudDim)
    }

    private fun stepSimulation(dt: Float) {
        if (autoOrbit) {
            camYaw = (camYaw + dt * 1.4f) % 8f
        } else {
            targetAngle?.let { ta ->
                var diff = ta - camYaw
                if (diff > 4f) diff -= 8f
                if (diff < -4f) diff += 8f
                camYaw = ((camYaw + diff * min(1f, dt * 10f)) % 8f + 8f) % 8f
                if (abs(diff) < 0.02f) { camYaw = ta; targetAngle = null }
            }
        }

        val mps = (speedKph / 3.6).toFloat().coerceAtLeast(0f)
        roadOffset += mps * dt
        val fps = when {
            speedKph > 2.5 -> (5f + (mps * 0.35f)).coerceIn(5f, 14f)
            rpm > 350.0 -> (2.5f + (rpm.toFloat() / 2000f)).coerceIn(2.5f, 5.5f)
            else -> 0f
        }
        animPhase = (animPhase + fps * dt) % 6f
    }
}
