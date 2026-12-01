package io.binnacle.obd.ui

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import kotlin.math.*
import kotlin.random.Random

/**
 * Interactive pixel-stacked isometric pixel-art vehicle renderer driven by live OBD/sensor data.
 * Renders an accurate 24-layer sprite-stacked Jeep Wrangler JK Unlimited (7-slot grille,
 * round headlights + ground beams, amber turn signals, Freedom Top hardtop, trapezoidal
 * fender flares, interior seats/dash/roll bar, articulated opening FL/FR/RL/RR doors &
 * right-hinged swing-gate with mounted spare tire, spinning mud-terrain tires, scrolling
 * isometric pixel trail, kicked-up pixel dust/gravel debris, and exhaust puffs).
 */
class Vehicle3DView(ctx: Context) : View(ctx) {

    enum class ModelType { JEEP_JK, GENERIC_SUV }

    // --- Live telemetry & state inputs ---
    var modelType: ModelType = ModelType.JEEP_JK
    var bodyColor: Int = 0xFFC8B589.toInt() // Sahara Tan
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

    // --- Camera state (yaw in radians; 0 = front facing right-down, 0.62 = classic 3/4 iso) ---
    var camYaw: Float = 0.62f
    var camPitch: Float = 0.28f
    private var targetYaw: Float? = null
    private var targetPitch: Float? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastTapTs = 0L

    // --- Smooth animated state ---
    private var animFL = 0f
    private var animFR = 0f
    private var animRL = 0f
    private var animRR = 0f
    private var animGate = 0f
    private var wheelSpin = 0f
    private var wheelSteer = 0f
    private var pitchAnim = 0f
    private var roadOffset = 0f
    private var lastFrameNs = 0L
    private var running = false

    // --- Pixel particles (dust, gravel debris, exhaust) ---
    private enum class PKind { DUST, DEBRIS, EXHAUST }
    private class Particle(
        var x: Float, var y: Float, var z: Float,
        var vx: Float, var vy: Float, var vz: Float,
        var size: Float, var life: Float, var maxLife: Float,
        var kind: PKind, var color: Int
    )
    private val particles = ArrayList<Particle>(120)
    private var dustAccum = 0f
    private var debrisAccum = 0f
    private var exhaustAccum = 0f

    // --- Sprite-stacking slice buffers ---
    // Local sprite coords: X = forward (+27..+53 front, 0..26 rear), Y = right (+15..+29 right, 0..14 left)
    private val sw = 54
    private val sh = 30
    private val numLayers = 24
    private var bakedColor = 0
    private var bakedModel: ModelType? = null
    private var bodySlices: Array<Bitmap>? = null

    private val d = resources.displayMetrics.density
    private val pixelPaint = Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
        isDither = false
    }
    private val fillPaint = Paint().apply { isAntiAlias = false; style = Paint.Style.FILL }
    private val hudBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB80E1116.toInt() }
    private val hudText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.TEXT; textSize = 12f * d; typeface = Typeface.DEFAULT_BOLD
    }
    private val hudDim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.DIM; textSize = 10f * d }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * d; color = C.LINE
    }
    private val bgRect = RectF()
    private val clipPath = Path()
    private val skyPaint = Paint()
    private val mat = Matrix()

    fun setCameraPreset(yaw: Float, pitch: Float) {
        autoOrbit = false
        targetYaw = yaw
        targetPitch = pitch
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
                lastTouchX = ev.x; lastTouchY = ev.y
                autoOrbit = false; targetYaw = null; targetPitch = null
                val now = System.currentTimeMillis()
                if (now - lastTapTs < 280) setCameraPreset(0.62f, 0.28f)
                lastTapTs = now
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - lastTouchX
                val dy = ev.y - lastTouchY
                lastTouchX = ev.x; lastTouchY = ev.y
                camYaw -= dx * 0.009f
                camPitch = (camPitch + dy * 0.006f).coerceIn(0.10f, 1.05f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xFF111824.toInt(), 0xFF18212E.toInt(), 0xFF211C18.toInt()),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    // --- Project local voxel coords (lx, ly, lz) to screen (sx, sy) ---
    // lx: forward (+front, -rear), ly: right (+right, -left), lz: height up from ground
    private fun isoProject(
        lx: Float, ly: Float, lz: Float,
        cx: Float, cy: Float, pxScale: Float, isoSquash: Float, sliceStep: Float,
        cosA: Float, sinA: Float
    ): Pair<Float, Float> {
        val rx = lx * cosA - ly * sinA
        val ry = lx * sinA + ly * cosA
        return (cx + rx * pxScale) to (cy + ry * pxScale * isoSquash - lz * sliceStep)
    }

    override fun onDraw(c: Canvas) {
        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1e9f).coerceIn(0.001f, 0.05f)
        lastFrameNs = nowNs

        stepSimulation(dt)
        ensureBakedSlices()

        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 1f || h <= 1f) return

        bgRect.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(bgRect, 14 * d, 14 * d, Path.Direction.CW)
        c.save()
        c.clipPath(clipPath)
        c.drawRect(bgRect, skyPaint)

        // Isometric projection parameters
        val pxScale = (min(w, h) / 48f).coerceIn(2.5f * d, 6.5f * d)
        val isoSquash = (0.44f + camPitch * 0.36f).coerceIn(0.42f, 0.86f)
        val sliceStep = pxScale * (0.95f - camPitch * 0.25f).coerceIn(0.55f, 0.92f)
        // Map camYaw so 0.62 rad gives classic isometric 3/4 front-left view
        val angleRad = camYaw - 0.15f
        val angleDeg = Math.toDegrees(angleRad.toDouble()).toFloat()
        val cosA = cos(angleRad)
        val sinA = sin(angleRad)

        val mps = (speedKph / 3.6).toFloat().coerceAtLeast(0f)
        val idleVib = if (rpm > 350) (sin(nowNs / 1.4e7) * 0.18 * (rpm / 1000.0).coerceIn(0.5, 2.5)).toFloat() else 0f
        val roadBounce = if (mps > 0.5f) (sin(roadOffset * 1.4f) * 0.45f * (mps / 18f).coerceIn(0.2f, 1.4f)) else 0f
        val bodyZOff = idleVib + roadBounce

        val screenCx = w * 0.50f
        val screenCy = h * 0.63f

        // 1. Isometric scrolling pixel trail & ground
        drawIsometricGround(c, screenCx, screenCy, pxScale, isoSquash, sliceStep, cosA, sinA)

        // 2. Crisp pixel shadow under Jeep
        drawPixelRectIso(c, -20f, -12f, 22f, 12f, 0.05f, 0x9908090C.toInt(), screenCx, screenCy, pxScale, isoSquash, sliceStep, cosA, sinA)

        // 3. Headlight pixel ground beams (when ON)
        if (headlightsOn || highBeamsOn) {
            drawHeadlightBeams(c, screenCx, screenCy, pxScale, isoSquash, sliceStep, cosA, sinA)
        }

        // 4. Back particles (behind vehicle)
        drawParticles(c, screenCx, screenCy, pxScale, isoSquash, sliceStep, cosA, sinA, frontPass = false)

        // 5. Pixel-stacked slices from layer 0 (ground) up to layer 23 (roof)
        val slices = bodySlices!!
        val blinkOn = ((nowNs / 380_000_000L) % 2L == 0L)
        val leftBlink = (hazardsOn || blinkLeftOn) && blinkOn
        val rightBlink = (hazardsOn || blinkRightOn) && blinkOn
        val braking = brakeOn || accelG < -0.08
        val treadPhase = ((wheelSpin * 2.2f).toInt() and 1)

        for (z in 0 until numLayers) {
            // Wheels sit on layers 0..7 (no body bounce), body starts at layer 4
            val zBounce = if (z >= 4) bodyZOff else 0f
            val pitchShift = if (z >= 4) pitchAnim * (z - 4) * 0.15f else 0f
            val layerY = screenCy - (z + zBounce) * sliceStep

            // Draw animated tires on layers 0..7
            if (z <= 7) {
                drawWheelLayer(c, z, treadPhase, screenCx, layerY, pxScale, isoSquash, cosA, sinA, angleDeg)
            }

            // Draw pre-baked static body slice
            mat.reset()
            mat.postTranslate(-sw * 0.5f + pitchShift, -sh * 0.5f)
            mat.postRotate(angleDeg)
            mat.postScale(pxScale, pxScale * isoSquash)
            mat.postTranslate(screenCx, layerY)
            c.drawBitmap(slices[z], mat, pixelPaint)

            // Dynamic lights on front grille (z = 7..11) and rear taillights (z = 8..11)
            if (z in 7..11) {
                drawDynamicLightsLayer(c, z, leftBlink, rightBlink, braking, screenCx, layerY, pxScale, isoSquash, cosA, sinA)
            }

            // Articulated pixel-stacked Doors (layers 7..20)
            if (z in 7..20) {
                drawDoorSlice(c, z, hingeX = 7f, hingeY = -10f, len = 9f, openRad = -animFL, isLeft = true, hasMirror = true, screenCx, layerY, pxScale, isoSquash, cosA, sinA)
                drawDoorSlice(c, z, hingeX = 7f, hingeY = 10f, len = 9f, openRad = animFR, isLeft = false, hasMirror = true, screenCx, layerY, pxScale, isoSquash, cosA, sinA)
                drawDoorSlice(c, z, hingeX = -3f, hingeY = -10f, len = 8f, openRad = -animRL, isLeft = true, hasMirror = false, screenCx, layerY, pxScale, isoSquash, cosA, sinA)
                drawDoorSlice(c, z, hingeX = -3f, hingeY = 10f, len = 8f, openRad = animRR, isLeft = false, hasMirror = false, screenCx, layerY, pxScale, isoSquash, cosA, sinA)
                if (modelType == ModelType.JEEP_JK) {
                    drawTailgateSlice(c, z, openRad = animGate, braking = braking, screenCx, layerY, pxScale, isoSquash, cosA, sinA)
                }
            }
        }

        // 6. Front particles (kicked-up dust, gravel debris, exhaust)
        drawParticles(c, screenCx, screenCy, pxScale, isoSquash, sliceStep, cosA, sinA, frontPass = true)

        // 7. Compact telemetry HUD
        drawHud(c, w, h)

        c.restore()
        c.drawRoundRect(bgRect, 14 * d, 14 * d, borderPaint)

        if (running) postInvalidateOnAnimation()
    }

    private fun drawIsometricGround(
        c: Canvas, cx: Float, cy: Float, pxScale: Float, isoSquash: Float, sliceStep: Float,
        cosA: Float, sinA: Float
    ) {
        val segLen = 14f
        for (k in -4..4) {
            val x0 = k * segLen - roadOffset
            val x1 = x0 + segLen
            val col = if ((k and 1) == 0) 0xFF2B2621.toInt() else 0xFF26211D.toInt()
            drawPixelRectIso(c, x0, -24f, x1, 24f, 0f, col, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
            // Pixel tire ruts
            drawPixelRectIso(c, x0, -12f, x1, -8f, 0f, 0xFF1E1A16.toInt(), cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
            drawPixelRectIso(c, x0, 8f, x1, 12f, 0f, 0xFF1E1A16.toInt(), cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
            // Trail border pebbles / markers
            val sideCol = 0xFF3A3229.toInt()
            drawPixelRectIso(c, x0 + 2f, -21f, x0 + 5f, -18f, 0f, sideCol, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
            drawPixelRectIso(c, x0 + 7f, 18f, x0 + 10f, 21f, 0f, sideCol, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
        }
    }

    private fun drawHeadlightBeams(
        c: Canvas, cx: Float, cy: Float, pxScale: Float, isoSquash: Float, sliceStep: Float,
        cosA: Float, sinA: Float
    ) {
        val beamLen = if (highBeamsOn) 34f else 22f
        val beamCol = if (highBeamsOn) 0x58EAF6FF else 0x42FFF1B8
        val p = Path()
        fillPaint.color = beamCol
        for (sy in floatArrayOf(-5.5f, 5.5f)) {
            val a = isoProject(20f, sy - 1.5f, 0.2f, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
            val b = isoProject(20f, sy + 1.5f, 0.2f, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
            val d1 = isoProject(20f + beamLen, sy + (if (highBeamsOn) 9f else 6f), 0.2f, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
            val d2 = isoProject(20f + beamLen, sy - (if (highBeamsOn) 9f else 6f), 0.2f, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
            p.reset()
            p.moveTo(a.first, a.second); p.lineTo(b.first, b.second)
            p.lineTo(d1.first, d1.second); p.lineTo(d2.first, d2.second)
            p.close()
            c.drawPath(p, fillPaint)
        }
    }

    private fun drawWheelLayer(
        c: Canvas, z: Int, treadPhase: Int,
        cx: Float, layerY: Float, pxScale: Float, isoSquash: Float,
        cosA: Float, sinA: Float, angleDeg: Float
    ) {
        // Tire profile: wider in middle layers (z = 2..5), narrower at bottom/top (z = 0,1,6,7)
        val halfLen = when (z) {
            0, 7 -> 2.0f
            1, 6 -> 3.3f
            else -> 4.2f
        }
        val tireCol = if (((z + treadPhase) and 1) == 0) 0xFF15171B.toInt() else 0xFF262A32.toInt()
        val rimCol = if (treadPhase == 0) 0xFF9EA8B4.toInt() else 0xFF7B8591.toInt()

        val positions = arrayOf(
            Triple(12.5f, -10.2f, wheelSteer),
            Triple(12.5f, 10.2f, wheelSteer),
            Triple(-11.5f, -10.2f, 0f),
            Triple(-11.5f, 10.2f, 0f)
        )
        for ((wx, wy, steer) in positions) {
            val cs = cos(steer); val ss = sin(steer)
            fun wpt(dx: Float, dy: Float): Pair<Float, Float> {
                val lx = wx + dx * cs - dy * ss
                val ly = wy + dx * ss + dy * cs
                val rx = lx * cosA - ly * sinA
                val ry = lx * sinA + ly * cosA
                return (cx + rx * pxScale) to (layerY + ry * pxScale * isoSquash)
            }
            val p0 = wpt(-halfLen, -2.0f); val p1 = wpt(halfLen, -2.0f)
            val p2 = wpt(halfLen, 2.0f);   val p3 = wpt(-halfLen, 2.0f)
            val path = Path().apply {
                moveTo(p0.first, p0.second); lineTo(p1.first, p1.second)
                lineTo(p2.first, p2.second); lineTo(p3.first, p3.second); close()
            }
            fillPaint.color = tireCol
            c.drawPath(path, fillPaint)

            // Alloy rim center pixel on middle wheel slices
            if (z in 2..5) {
                val outY = if (wy < 0) -2.1f else 2.1f
                val inY = if (wy < 0) -1.2f else 1.2f
                val r0 = wpt(-1.8f, inY); val r1 = wpt(1.8f, inY)
                val r2 = wpt(1.8f, outY); val r3 = wpt(-1.8f, outY)
                path.reset()
                path.moveTo(r0.first, r0.second); path.lineTo(r1.first, r1.second)
                path.lineTo(r2.first, r2.second); path.lineTo(r3.first, r3.second); path.close()
                fillPaint.color = rimCol
                c.drawPath(path, fillPaint)
            }
        }
    }

    private fun drawDynamicLightsLayer(
        c: Canvas, z: Int, leftBlink: Boolean, rightBlink: Boolean, braking: Boolean,
        cx: Float, layerY: Float, pxScale: Float, isoSquash: Float, cosA: Float, sinA: Float
    ) {
        // Front headlights (z = 9..11)
        if (z in 9..11) {
            val hlCol = when {
                highBeamsOn -> 0xFFFFFFFF.toInt()
                headlightsOn -> 0xFFFFF2BD.toInt()
                else -> 0xFF8B96A3.toInt()
            }
            drawPixelRectIso(c, 19.2f, -6.5f, 20.4f, -4.3f, 0f, hlCol, cx, layerY, pxScale, isoSquash, 0f, cosA, sinA)
            drawPixelRectIso(c, 19.2f, 4.3f, 20.4f, 6.5f, 0f, hlCol, cx, layerY, pxScale, isoSquash, 0f, cosA, sinA)
        }
        // Front amber turn signals (z = 7..8)
        if (z in 7..8) {
            val lCol = if (leftBlink) 0xFFFFB800.toInt() else 0xFF8C5310.toInt()
            val rCol = if (rightBlink) 0xFFFFB800.toInt() else 0xFF8C5310.toInt()
            drawPixelRectIso(c, 19.2f, -6.3f, 20.3f, -4.7f, 0f, lCol, cx, layerY, pxScale, isoSquash, 0f, cosA, sinA)
            drawPixelRectIso(c, 19.2f, 4.7f, 20.3f, 6.3f, 0f, rCol, cx, layerY, pxScale, isoSquash, 0f, cosA, sinA)
        }
        // Rear rectangular JK taillights / brake lights (z = 8..11)
        if (z in 8..11) {
            val tailCol = when {
                braking -> 0xFFFF2424.toInt()
                headlightsOn || highBeamsOn -> 0xFFCC1E1E.toInt()
                else -> 0xFF6B1717.toInt()
            }
            drawPixelRectIso(c, -18.2f, -10.2f, -16.8f, -8.5f, 0f, tailCol, cx, layerY, pxScale, isoSquash, 0f, cosA, sinA)
            drawPixelRectIso(c, -18.2f, 8.5f, -16.8f, 10.2f, 0f, tailCol, cx, layerY, pxScale, isoSquash, 0f, cosA, sinA)
        }
        // Coolant overheat red glow under hood (z = 7)
        if (z == 7 && coolantC > 108.0) {
            drawPixelRectIso(c, 10f, -6f, 18f, 6f, 0f, 0xFFFF3B30.toInt(), cx, layerY, pxScale, isoSquash, 0f, cosA, sinA)
        }
    }

    private fun drawDoorSlice(
        c: Canvas, z: Int, hingeX: Float, hingeY: Float, len: Float, openRad: Float,
        isLeft: Boolean, hasMirror: Boolean,
        cx: Float, layerY: Float, pxScale: Float, isoSquash: Float, cosA: Float, sinA: Float
    ) {
        val shade = 0.78f + (z / 23f) * 0.28f
        val doorCol = shadeColor(bodyColor, shade)
        val glassCol = shadeColor(0xFF33526E.toInt(), shade)
        val trimCol = 0xFF1A1D22.toInt()
        val thick = if (isLeft) 1.4f else -1.4f
        val co = cos(openRad); val so = sin(openRad)

        fun drawSeg(dx0: Float, dy0: Float, dx1: Float, dy1: Float, col: Int) {
            val pts = arrayOf(dx0 to dy0, dx1 to dy0, dx1 to dy1, dx0 to dy1)
            val path = Path()
            pts.forEachIndexed { idx, (dx, dy) ->
                val lx = hingeX + dx * co - dy * so
                val ly = hingeY + dx * so + dy * co
                val rx = lx * cosA - ly * sinA
                val ry = lx * sinA + ly * cosA
                val sx = cx + rx * pxScale
                val sy = layerY + ry * pxScale * isoSquash
                if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
            }
            path.close()
            fillPaint.color = col
            c.drawPath(path, fillPaint)
        }

        val y0 = min(0f, thick); val y1 = max(0f, thick)
        if (z <= 13) {
            // Solid lower door panel
            drawSeg(-len, y0, 0f, y1, doorCol)
            // Exterior door handle on layer 11..12
            if (z in 11..12) {
                val hy = if (isLeft) -0.7f else 0.7f
                drawSeg(-len + 1.2f, min(0f, hy), -len + 3.0f, max(0f, hy), trimCol)
            }
        } else if (z <= 19) {
            // Window frame pillars + translucent pixel glass
            drawSeg(-len, y0, -len + 1.2f, y1, doorCol)
            drawSeg(-1.2f, y0, 0f, y1, doorCol)
            drawSeg(-len + 1.2f, y0 * 0.6f, -1.2f, y1 * 0.6f, glassCol)
            // Side mirror on front doors (layers 14..15)
            if (hasMirror && z in 14..15) {
                val my0 = if (isLeft) -2.8f else 0.8f
                val my1 = if (isLeft) -0.8f else 2.8f
                drawSeg(-2.2f, my0, -0.5f, my1, trimCol)
            }
        } else {
            // Top window frame rail (z = 20)
            drawSeg(-len, y0, 0f, y1, doorCol)
        }
    }

    private fun drawTailgateSlice(
        c: Canvas, z: Int, openRad: Float, braking: Boolean,
        cx: Float, layerY: Float, pxScale: Float, isoSquash: Float, cosA: Float, sinA: Float
    ) {
        // Hinged on rear-right corner (x = -17.5, y = +8.5), spans leftward to dy = -17
        val hingeX = -17.5f; val hingeY = 8.5f
        val co = cos(openRad); val so = sin(openRad)
        val shade = 0.78f + (z / 23f) * 0.28f

        fun drawSeg(dx0: Float, dy0: Float, dx1: Float, dy1: Float, col: Int) {
            val pts = arrayOf(dx0 to dy0, dx1 to dy0, dx1 to dy1, dx0 to dy1)
            val path = Path()
            pts.forEachIndexed { idx, (dx, dy) ->
                val lx = hingeX + dx * co - dy * so
                val ly = hingeY + dx * so + dy * co
                val rx = lx * cosA - ly * sinA
                val ry = lx * sinA + ly * cosA
                val sx = cx + rx * pxScale
                val sy = layerY + ry * pxScale * isoSquash
                if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
            }
            path.close()
            fillPaint.color = col
            c.drawPath(path, fillPaint)
        }

        if (z <= 13) {
            drawSeg(-1.4f, -17f, 0f, 0f, shadeColor(bodyColor, shade))
        } else if (z <= 20) {
            drawSeg(-1.2f, -17f, 0f, -15f, 0xFF1F2329.toInt())
            drawSeg(-1.2f, -2f, 0f, 0f, 0xFF1F2329.toInt())
            drawSeg(-1.0f, -15f, -0.2f, -2f, shadeColor(0xFF33526E.toInt(), shade))
        }

        // Full-size spare tire mounted to tailgate (z = 8..16, swings out with tailgate!)
        if (z in 8..16) {
            val dz = abs(z - 12)
            val halfW = when (dz) { 4 -> 2.2f; 3 -> 3.4f; else -> 4.3f }
            val tireCol = if ((z and 1) == 0) 0xFF15171B.toInt() else 0xFF252930.toInt()
            drawSeg(-4.6f, -8.5f - halfW, -1.4f, -8.5f + halfW, tireCol)
            if (dz <= 2) {
                drawSeg(-4.9f, -10.4f, -4.4f, -6.6f, 0xFF9EA8B4.toInt())
            }
        }
        // Third brake light above spare tire (z = 17)
        if (z == 17) {
            drawSeg(-3.2f, -10.2f, -1.6f, -6.8f, if (braking) 0xFFFF2424.toInt() else 0xFF6B1717.toInt())
        }
    }

    private fun drawPixelRectIso(
        c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, z: Float, col: Int,
        cx: Float, cy: Float, pxScale: Float, isoSquash: Float, sliceStep: Float,
        cosA: Float, sinA: Float
    ) {
        val p0 = isoProject(x0, y0, z, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
        val p1 = isoProject(x1, y0, z, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
        val p2 = isoProject(x1, y1, z, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
        val p3 = isoProject(x0, y1, z, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
        val path = Path().apply {
            moveTo(p0.first, p0.second); lineTo(p1.first, p1.second)
            lineTo(p2.first, p2.second); lineTo(p3.first, p3.second); close()
        }
        fillPaint.color = col
        c.drawPath(path, fillPaint)
    }

    private fun drawParticles(
        c: Canvas, cx: Float, cy: Float, pxScale: Float, isoSquash: Float, sliceStep: Float,
        cosA: Float, sinA: Float, frontPass: Boolean
    ) {
        for (p in particles) {
            val ry = p.x * sinA + p.y * cosA
            val isFront = ry >= 0f
            if (isFront != frontPass) continue
            val (sx, sy) = isoProject(p.x, p.y, p.z, cx, cy, pxScale, isoSquash, sliceStep, cosA, sinA)
            val t = (p.life / p.maxLife).coerceIn(0f, 1f)
            val half = p.size * pxScale * (if (p.kind == PKind.DEBRIS) 0.55f else 0.7f + 0.9f * t)
            fillPaint.color = p.color
            fillPaint.alpha = when (p.kind) {
                PKind.DUST -> ((1f - t) * 165).toInt().coerceIn(0, 255)
                PKind.EXHAUST -> ((1f - t) * 125).toInt().coerceIn(0, 255)
                PKind.DEBRIS -> ((1f - t * 0.4f) * 245).toInt().coerceIn(0, 255)
            }
            // Crisp square pixel particle!
            c.drawRect(sx - half, sy - half, sx + half, sy + half, fillPaint)
        }
        fillPaint.alpha = 255
    }

    // --- Pre-bake static body slices into crisp ARGB_8888 Bitmaps ---
    private fun ensureBakedSlices() {
        if (bodySlices != null && bakedColor == bodyColor && bakedModel == modelType) return
        bodySlices?.forEach { it.recycle() }
        bakedColor = bodyColor
        bakedModel = modelType
        bodySlices = Array(numLayers) { z -> bakeSlice(z) }
    }

    private fun bakeSlice(z: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val shade = 0.78f + (z / 23f) * 0.28f
        val body = shadeColor(bodyColor, shade)
        val bodyEdge = shadeColor(bodyColor, shade * 0.80f)
        val roof = shadeColor(0xFF23272F.toInt(), shade)
        val trim = shadeColor(0xFF1D2026.toInt(), shade)
        val fender = shadeColor(0xFF262A32.toInt(), shade)
        val glass = shadeColor(0xFF33526E.toInt(), shade)
        val interior = 0xFF14161A.toInt()
        val seat = shadeColor(0xFF352E28.toInt(), shade)

        fun px(lx: Int, ly: Int, col: Int) {
            val ix = lx + sw / 2
            val iy = ly + sh / 2
            if (ix in 0 until sw && iy in 0 until sh) bmp.setPixel(ix, iy, col)
        }

        fun rect(x0: Int, y0: Int, x1: Int, y1: Int, col: Int, outline: Int = 0) {
            for (x in x0..x1) for (y in y0..y1) {
                val isEdge = outline != 0 && (x == x0 || x == x1 || y == y0 || y == y1)
                px(x, y, if (isEdge) outline else col)
            }
        }

        if (modelType == ModelType.GENERIC_SUV) {
            // Sleek pixel-stacked SUV fallback
            if (z in 4..12) rect(-18, -9, 19, 9, body, bodyEdge)
            if (z in 4..6) { rect(19, -10, 21, 10, trim); rect(-20, -10, -18, 10, trim) }
            if (z in 13..19) {
                val frontX = 9 - (z - 13) / 2
                rect(-15, -8, frontX, 8, glass)
                rect(-15, -8, -14, 8, body)
                rect(frontX, -8, frontX, 8, body)
            }
            if (z in 20..21) rect(-15, -8, 5, 8, body, bodyEdge)
            return bmp
        }

        // --- Accurate 2015 Jeep Wrangler JK Unlimited Slices ---

        // Undercarriage frame, bumpers, side steps & exhaust (z = 4..6)
        if (z in 4..5) {
            rect(-17, -7, 18, 7, trim)
            // Sahara side step bars
            rect(-6, -11, 7, -9, trim)
            rect(-6, 9, 7, 11, trim)
            // Exhaust tip
            rect(-20, -7, -17, -6, 0xFF565E68.toInt())
        }
        if (z in 4..6) {
            // Front JK bumper + tow hooks + fog light housings
            rect(19, -11, 22, 11, trim)
            if (z == 6) {
                rect(20, -4, 21, -3, 0xFF4A505A.toInt())
                rect(20, 3, 21, 4, 0xFF4A505A.toInt())
            }
            // Rear JK bumper
            rect(-20, -11, -17, 11, trim)
        }

        // Trapezoidal Wrangler Fender Flares (z = 6..10)
        if (z in 6..10) {
            val fw = if (z <= 8) 5 else 4
            // Front flares
            rect(12 - fw, -12, 12 + fw, -9, fender)
            rect(12 - fw, 9, 12 + fw, 12, fender)
            // Rear flares
            rect(-12 - fw, -12, -12 + fw, -9, fender)
            rect(-12 - fw, 9, -12 + fw, 12, fender)
        }

        // Tapered Jeep Hood + 7-Slot Front Grille (z = 6..13)
        if (z in 6..13) {
            for (x in 7..19) {
                val halfW = if (x >= 16) 7 else if (x >= 12) 8 else 9
                for (y in -halfW..halfW) {
                    val isEdge = (x == 19 || abs(y) == halfW)
                    px(x, y, if (isEdge) bodyEdge else body)
                }
            }
            // Vertical slatted Jeep front grille across x = 19, z = 7..12
            if (z in 7..12) {
                for (sy in -4..4) {
                    px(19, sy, if ((sy and 1) == 0) 0xFF0C0E12.toInt() else body)
                }
            }
            // Hood power bulge on top layer (z = 13)
            if (z == 13) {
                rect(9, -4, 17, 4, shadeColor(bodyColor, shade * 1.06f))
                rect(7, -8, 8, 8, trim) // cowl vent strip
            }
        }

        // Main Cabin Tub, Rear Quarters, B-Pillars & Interior (z = 6..13)
        if (z in 6..13) {
            // Interior floor (z = 6)
            if (z == 6) rect(-16, -9, 7, 9, interior)
            // Rear quarter panels behind rear doors
            rect(-17, -10, -10, -9, body, bodyEdge)
            rect(-17, 9, -10, 10, body, bodyEdge)
            // Lower sills under doors (z = 6)
            if (z == 6) {
                rect(-10, -10, 7, -9, bodyEdge)
                rect(-10, 9, 7, 10, bodyEdge)
            }
            // B-pillars between front and rear doors
            rect(-3, -10, -2, -9, trim)
            rect(-3, 9, -2, 10, trim)
            // Dashboard & steering wheel (z = 9..12)
            if (z in 9..12) {
                rect(4, -8, 7, 8, 0xFF1F232A.toInt())
                if (z in 10..12) rect(2, -6, 3, -3, 0xFF0E1014.toInt()) // steering wheel
            }
            // Front bucket seats (z = 7..13)
            if (z == 7 || z == 8) {
                rect(-1, -7, 3, -2, seat)
                rect(-1, 2, 3, 7, seat)
            } else if (z in 9..13) {
                rect(-1, -7, 0, -2, seat)
                rect(-1, 2, 0, 7, seat)
            }
            // Rear bench seat (z = 7..13)
            if (z == 7 || z == 8) rect(-10, -7, -6, 7, seat)
            else if (z in 9..13) rect(-11, -7, -10, 7, seat)
        }

        // Upper Cabin: Windshield, Sport Roll Bar, Rear Cargo Hardtop & Windows (z = 14..20)
        if (z in 14..20) {
            // Slightly slanted upright Jeep windshield
            val wx = 7 - (z - 14) / 2
            rect(wx, -9, wx + 1, 9, body, bodyEdge)
            if (z in 15..19) {
                rect(wx, -7, wx + 1, 7, glass)
                // Crisp pixel windshield reflection gleam
                px(wx + 1, -5 + (z - 15), 0xFF6B9AC4.toInt())
            }
            // B-pillars & Sport Roll Bar
            rect(-3, -10, -2, -9, trim)
            rect(-3, 9, -2, 10, trim)
            if (z == 20) rect(-3, -9, -2, 9, trim) // roll bar crossbar
            // Rear hardtop pillars & cargo side windows
            rect(-17, -10, -15, -9, roof)
            rect(-11, -10, -10, -9, roof)
            rect(-15, -10, -11, -9, glass)
            rect(-17, 9, -15, 10, roof)
            rect(-11, 9, -10, 10, roof)
            rect(-15, 9, -11, 10, glass)
        }

        // Freedom Top Matte-Black Hardtop Roof (z = 21..23)
        if (z in 21..23) {
            val inset = if (z == 23) 1 else 0
            rect(-17 + inset, -10 + inset, 4 - inset, 10 - inset, roof, 0xFF15181E.toInt())
            if (z == 22) {
                // Freedom panel seam line
                rect(-2, -9, -2, 9, 0xFF15181E.toInt())
            }
        }

        return bmp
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
        c.drawText("Drag to rotate · Double-tap to reset", pad + 4 * d, h - 8 * d, hudDim)
    }

    private fun stepSimulation(dt: Float) {
        if (autoOrbit) {
            camYaw += dt * 0.40f
        } else {
            targetYaw?.let { ty ->
                val diff = ty - camYaw
                camYaw += diff * min(1f, dt * 7f)
                if (abs(diff) < 0.005f) { camYaw = ty; targetYaw = null }
            }
            targetPitch?.let { tp ->
                val diff = tp - camPitch
                camPitch += diff * min(1f, dt * 7f)
                if (abs(diff) < 0.005f) { camPitch = tp; targetPitch = null }
            }
        }

        // Smooth door animations
        val doorSpeed = min(1f, dt * 6f)
        animFL += ((if (doorFLOpen) 1.15f else 0f) - animFL) * doorSpeed
        animFR += ((if (doorFROpen) 1.15f else 0f) - animFR) * doorSpeed
        animRL += ((if (doorRLOpen) 1.10f else 0f) - animRL) * doorSpeed
        animRR += ((if (doorRROpen) 1.10f else 0f) - animRR) * doorSpeed
        animGate += ((if (tailgateOpen) 1.35f else 0f) - animGate) * doorSpeed

        // Wheel spin & road scroll
        val mps = (speedKph / 3.6).toFloat().coerceAtLeast(0f)
        wheelSpin += (mps / 0.41f) * dt
        roadOffset = (roadOffset + mps * 2.2f * dt) % 14f

        // Pitch squat/dive & steering
        val targetPitchBody = (-accelG.toFloat() * 1.4f).coerceIn(-1.2f, 1.2f)
        pitchAnim += (targetPitchBody - pitchAnim) * min(1f, dt * 8f)
        wheelSteer += (steerTarget - wheelSteer) * min(1f, dt * 6f)

        // Emit pixel dust clouds & gravel debris when driving
        if (mps > 1.2f) {
            val intensity = (mps / 14f).coerceIn(0.3f, 2.8f) + (throttlePct.toFloat() / 100f) * 0.6f
            dustAccum += dt * 16f * intensity
            while (dustAccum >= 1f && particles.size < 115) {
                dustAccum -= 1f
                val side = if (Random.nextBoolean()) -10.5f else 10.5f
                val xPos = if (Random.nextFloat() < 0.78f) -15.5f else 9.0f
                particles.add(
                    Particle(
                        x = xPos - Random.nextFloat() * 2.5f,
                        y = side + (Random.nextFloat() - 0.5f) * 3.0f,
                        z = 1.0f + Random.nextFloat() * 1.5f,
                        vx = -(mps * 1.8f + 6f + Random.nextFloat() * 8f),
                        vy = (Random.nextFloat() - 0.5f) * 4f + (if (side < 0) -1.5f else 1.5f),
                        vz = 2.5f + Random.nextFloat() * 4.0f,
                        size = 1.4f + Random.nextFloat() * 1.2f,
                        life = 0f,
                        maxLife = 0.55f + Random.nextFloat() * 0.45f,
                        kind = PKind.DUST,
                        color = if (Random.nextBoolean()) 0xFFB09A7E.toInt() else 0xFF8E7A62.toInt()
                    )
                )
            }

            debrisAccum += dt * 10f * intensity
            while (debrisAccum >= 1f && particles.size < 115) {
                debrisAccum -= 1f
                val side = if (Random.nextBoolean()) -10.5f else 10.5f
                particles.add(
                    Particle(
                        x = -16.0f,
                        y = side + (Random.nextFloat() - 0.5f) * 2.5f,
                        z = 1.2f,
                        vx = -(mps * 2.1f + 9f + Random.nextFloat() * 10f),
                        vy = (Random.nextFloat() - 0.5f) * 6f,
                        vz = 8f + Random.nextFloat() * 10f * intensity.coerceAtMost(1.8f),
                        size = 0.75f + Random.nextFloat() * 0.55f,
                        life = 0f,
                        maxLife = 0.45f + Random.nextFloat() * 0.30f,
                        kind = PKind.DEBRIS,
                        color = if (Random.nextBoolean()) 0xFF635445.toInt() else 0xFF3E352C.toInt()
                    )
                )
            }
        }

        // Exhaust pixel puffs
        if (rpm > 350) {
            exhaustAccum += dt * (3f + (rpm.toFloat() / 1200f))
            while (exhaustAccum >= 1f && particles.size < 115) {
                exhaustAccum -= 1f
                particles.add(
                    Particle(
                        x = -20.5f,
                        y = -6.5f + (Random.nextFloat() - 0.5f) * 0.8f,
                        z = 4.0f,
                        vx = -(4f + mps * 1.1f),
                        vy = -1.2f + (Random.nextFloat() - 0.5f) * 1.5f,
                        vz = 2.5f + Random.nextFloat() * 2.0f,
                        size = 0.9f + Random.nextFloat() * 0.5f,
                        life = 0f,
                        maxLife = 0.50f + Random.nextFloat() * 0.30f,
                        kind = PKind.EXHAUST,
                        color = 0xFFB0BCC8.toInt()
                    )
                )
            }
        }

        // Step particles
        var i = particles.size - 1
        while (i >= 0) {
            val p = particles[i]
            p.life += dt
            if (p.life >= p.maxLife) {
                particles.removeAt(i)
            } else {
                p.x += p.vx * dt
                p.y += p.vy * dt
                p.z += p.vz * dt
                if (p.kind == PKind.DEBRIS) {
                    p.vz -= 36f * dt
                    if (p.z < 0.2f) { p.z = 0.2f; p.vz = -p.vz * 0.25f }
                } else {
                    p.vz += 1.0f * dt
                    p.vx *= (1f - dt * 0.9f)
                }
            }
            i--
        }
    }

    private fun shadeColor(color: Int, factor: Float): Int {
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
