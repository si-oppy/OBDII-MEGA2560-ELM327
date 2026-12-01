package io.binnacle.obd.ui

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import kotlin.math.*
import kotlin.random.Random

/**
 * Isometric pixel-art 3D vehicle renderer driven by live OBD/sensor data.
 * Renders a solid, watertight low-poly Jeep Wrangler JK Unlimited (or generic SUV)
 * using true orthographic isometric projection into a low-resolution offscreen pixel
 * framebuffer with cel-shaded quantization and a crisp 1-pixel silhouette outline,
 * then upscales nearest-neighbor for authentic isometric pixel art with full 360° orbit.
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

    // --- Camera state (orthographic isometric orbit) ---
    var camYaw: Float = 0.68f      // radians around Y (0 = looking from +Z front)
    var camPitch: Float = 0.42f    // isometric elevation (~24-30 deg)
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
    private var rollAnim = 0f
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

    // --- 3D math & face structures ---
    private data class V3(val x: Float, val y: Float, val z: Float)
    private class Face(val pts: Array<V3>, val color: Int, val unlit: Boolean = false, val alpha: Int = 255)
    private class ProjFace(val sx: FloatArray, val sy: FloatArray, val depth: Float, val color: Int, val alpha: Int)

    private val groundFaces = ArrayList<Face>(96)
    private val vehicleFaces = ArrayList<Face>(520)
    private val projFaces = ArrayList<ProjFace>(520)
    private val path = Path()

    // --- Low-resolution pixel-art offscreen framebuffers ---
    private var bufW = 160
    private var bufH = 104
    private var sceneBmp: Bitmap? = null
    private var sceneCanvas: Canvas? = null
    private var vehBmp: Bitmap? = null
    private var vehCanvas: Canvas? = null
    private var pxSrc = IntArray(0)
    private var pxDst = IntArray(0)

    private val d = resources.displayMetrics.density
    private val pxFill = Paint().apply { isAntiAlias = false; style = Paint.Style.FILL }
    private val blitPaint = Paint().apply { isFilterBitmap = false; isAntiAlias = false; isDither = false }
    private val hudBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB80E1116.toInt() }
    private val hudText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.TEXT; textSize = 12f * d; typeface = Typeface.DEFAULT_BOLD
    }
    private val hudDim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.DIM; textSize = 10f * d }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * d; color = C.LINE
    }
    private val bgRect = RectF()
    private val dstRect = Rect()
    private val clipPath = Path()

    // Light direction (upper-front-left)
    private val lx = -0.46f
    private val ly = 0.78f
    private val lz = 0.42f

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
                if (now - lastTapTs < 280) setCameraPreset(0.68f, 0.42f)
                lastTapTs = now
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - lastTouchX
                val dy = ev.y - lastTouchY
                lastTouchX = ev.x; lastTouchY = ev.y
                camYaw -= dx * 0.0085f
                camPitch = (camPitch + dy * 0.0065f).coerceIn(0.12f, 1.15f)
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
        if (w <= 0 || h <= 0) return
        // Crisp chunky retro isometric pixel resolution (~140px wide)
        bufW = 140
        bufH = (bufW * h / w).coerceIn(84, 130)
        sceneBmp?.recycle(); vehBmp?.recycle()
        sceneBmp = Bitmap.createBitmap(bufW, bufH, Bitmap.Config.ARGB_8888)
        sceneCanvas = Canvas(sceneBmp!!)
        vehBmp = Bitmap.createBitmap(bufW, bufH, Bitmap.Config.ARGB_8888)
        vehCanvas = Canvas(vehBmp!!)
        pxSrc = IntArray(bufW * bufH)
        pxDst = IntArray(bufW * bufH)
    }

    override fun onDraw(c: Canvas) {
        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1e9f).coerceIn(0.001f, 0.05f)
        lastFrameNs = nowNs

        stepSimulation(dt)

        val w = width; val h = height
        val sBmp = sceneBmp; val sCan = sceneCanvas
        val vBmp = vehBmp; val vCan = vehCanvas
        if (w <= 1 || h <= 1 || sBmp == null || sCan == null || vBmp == null || vCan == null) return

        // 1. Pixel-art sky & ground backdrop (banded pixel sky for authentic retro look)
        sCan.drawColor(0xFF141B26.toInt())
        pxFill.color = 0xFF1A2332.toInt()
        sCan.drawRect(0f, bufH * 0.25f, bufW.toFloat(), bufH * 0.52f, pxFill)
        pxFill.color = 0xFF211C18.toInt()
        sCan.drawRect(0f, bufH * 0.50f, bufW.toFloat(), bufH.toFloat(), pxFill)

        // 2. Build 3D ground & watertight vehicle geometry
        groundFaces.clear()
        vehicleFaces.clear()
        val mps = (speedKph / 3.6).toFloat().coerceAtLeast(0f)
        val idleVib = if (rpm > 350) (sin(nowNs / 1.5e7) * 0.006 * (rpm / 1000.0).coerceIn(0.5, 2.5)).toFloat() else 0f
        val roadBounce = if (mps > 0.5f) (sin(roadOffset * 2.6f) * 0.018f * (mps / 18f).coerceIn(0.2f, 1.4f)) else 0f
        val bodyYOff = idleVib + roadBounce

        buildGround()
        if (modelType == ModelType.JEEP_JK) {
            buildJeepJK(bodyYOff, nowNs)
        } else {
            buildGenericSuv(bodyYOff, nowNs)
        }

        // 3. True Orthographic Isometric Camera Basis
        val lookY = 0.82f
        val cosP = cos(camPitch); val sinP = sin(camPitch)
        val cosY = cos(camYaw); val sinY = sin(camYaw)
        val camDist = 8.0f
        val camX = camDist * cosP * sinY
        val camY = lookY + camDist * sinP
        val camZ = camDist * cosP * cosY

        val fx = -cosP * sinY; val fy = -sinP; val fz = -cosP * cosY
        var rx = -fz; val ry = 0f; var rz = fx
        val rLen = sqrt(rx * rx + rz * rz).coerceAtLeast(1e-5f)
        rx /= rLen; rz /= rLen
        val ux = ry * fz - rz * fy
        val uy = rz * fx - rx * fz
        val uz = rx * fy - ry * fx

        val isoScale = min(bufW.toFloat(), bufH * 1.45f) * 0.178f
        val bcx = bufW * 0.50f
        val bcy = bufH * 0.57f

        fun isoProject(p: V3): Triple<Float, Float, Float> {
            val dx = p.x - camX; val dy = p.y - camY; val dz = p.z - camZ
            val cz = dx * fx + dy * fy + dz * fz
            val px = dx * rx + dy * ry + dz * rz
            val py = dx * ux + dy * uy + dz * uz
            return Triple(bcx + px * isoScale, bcy - py * isoScale, cz)
        }

        fun renderFaceList(target: Canvas, src: List<Face>) {
            projFaces.clear()
            for (f in src) {
                val pts = f.pts
                val n = pts.size
                val sx = FloatArray(n)
                val sy = FloatArray(n)
                var depthSum = 0f
                for (i in 0 until n) {
                    val pr = isoProject(pts[i])
                    sx[i] = pr.first; sy[i] = pr.second; depthSum += pr.third
                }
                val shaded = if (f.unlit) f.color else {
                    val e1x = pts[1].x - pts[0].x; val e1y = pts[1].y - pts[0].y; val e1z = pts[1].z - pts[0].z
                    val e2x = pts[2].x - pts[0].x; val e2y = pts[2].y - pts[0].y; val e2z = pts[2].z - pts[0].z
                    var nx = e1y * e2z - e1z * e2y
                    var ny = e1z * e2x - e1x * e2z
                    var nz = e1x * e2y - e1y * e2x
                    val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
                    nx /= nLen; ny /= nLen; nz /= nLen
                    // Double-sided check using orthographic view vector (-fx, -fy, -fz)
                    if (nx * (-fx) + ny * (-fy) + nz * (-fz) < 0f) { nx = -nx; ny = -ny; nz = -nz }
                    val diff = (nx * lx + ny * ly + nz * lz).coerceAtLeast(0f)
                    val skyFill = (ny * 0.5f + 0.5f) * 0.16f
                    val rawLight = (0.36f + diff * 0.62f + skyFill).coerceIn(0.32f, 1.12f)
                    // Quantize to 4 crisp pixel-art cel-shading bands!
                    val cel = when {
                        rawLight < 0.52f -> 0.50f
                        rawLight < 0.72f -> 0.72f
                        rawLight < 0.92f -> 0.94f
                        else -> 1.10f
                    }
                    shadeColor(f.color, cel)
                }
                projFaces.add(ProjFace(sx, sy, depthSum / n, shaded, f.alpha))
            }
            projFaces.sortByDescending { it.depth }
            for (pf in projFaces) {
                path.reset()
                path.moveTo(pf.sx[0], pf.sy[0])
                for (i in 1 until pf.sx.size) path.lineTo(pf.sx[i], pf.sy[i])
                path.close()
                pxFill.color = pf.color
                pxFill.alpha = pf.alpha
                target.drawPath(path, pxFill)
            }
            pxFill.alpha = 255
        }

        // 4. Render ground & headlight beams onto scene buffer
        renderFaceList(sCan, groundFaces)

        // 5. Render solid vehicle onto transparent vehicle buffer, then add 1px dark pixel-art outline!
        vBmp.eraseColor(Color.TRANSPARENT)
        renderFaceList(vCan, vehicleFaces)
        applyPixelOutline(vBmp)
        sCan.drawBitmap(vBmp, 0f, 0f, blitPaint)

        // 6. Render crisp square pixel particles (dust, gravel debris, exhaust) onto scene buffer
        for (p in particles) {
            val pr = isoProject(V3(p.x, p.y, p.z))
            val t = (p.life / p.maxLife).coerceIn(0f, 1f)
            val rad = max(1f, (p.size * isoScale * (if (p.kind == PKind.DEBRIS) 0.9f else 0.8f + 1.1f * t)).roundToInt().toFloat())
            pxFill.color = p.color
            pxFill.alpha = when (p.kind) {
                PKind.DUST -> ((1f - t) * 180).toInt().coerceIn(0, 255)
                PKind.EXHAUST -> ((1f - t) * 140).toInt().coerceIn(0, 255)
                PKind.DEBRIS -> ((1f - t * 0.4f) * 250).toInt().coerceIn(0, 255)
            }
            val ix = pr.first.roundToInt().toFloat()
            val iy = pr.second.roundToInt().toFloat()
            sCan.drawRect(ix - rad, iy - rad, ix + rad, iy + rad, pxFill)
        }
        pxFill.alpha = 255

        // 7. Nearest-neighbor upscale pixel framebuffer to full view!
        bgRect.set(0f, 0f, w.toFloat(), h.toFloat())
        clipPath.reset()
        clipPath.addRoundRect(bgRect, 14 * d, 14 * d, Path.Direction.CW)
        c.save()
        c.clipPath(clipPath)
        dstRect.set(0, 0, w, h)
        c.drawBitmap(sBmp, null, dstRect, blitPaint)

        // 8. Crisp native-res HUD overlay
        drawHud(c, w.toFloat(), h.toFloat())

        c.restore()
        c.drawRoundRect(bgRect, 14 * d, 14 * d, borderPaint)

        if (running) postInvalidateOnAnimation()
    }

    /** Adds a crisp 1-pixel dark outline around the rendered vehicle silhouette. */
    private fun applyPixelOutline(bmp: Bitmap) {
        val w = bufW; val h = bufH
        bmp.getPixels(pxSrc, 0, w, 0, 0, w, h)
        System.arraycopy(pxSrc, 0, pxDst, 0, w * h)
        val outline = 0xFF0A0D12.toInt()
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val idx = row + x
                if ((pxSrc[idx] ushr 24) == 0) {
                    if (((pxSrc[idx - 1] or pxSrc[idx + 1] or pxSrc[idx - w] or pxSrc[idx + w]) ushr 24) > 120) {
                        pxDst[idx] = outline
                    }
                }
            }
        }
        bmp.setPixels(pxDst, 0, w, 0, 0, w, h)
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
        c.drawText("Drag to orbit · Double-tap to reset", pad + 4 * d, h - 8 * d, hudDim)
    }

    private fun stepSimulation(dt: Float) {
        if (autoOrbit) {
            camYaw += dt * 0.38f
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
        roadOffset = (roadOffset + mps * dt) % 2.0f

        // Suspension pitch & steering
        val targetPitchBody = (-accelG.toFloat() * 0.09f).coerceIn(-0.07f, 0.07f)
        pitchAnim += (targetPitchBody - pitchAnim) * min(1f, dt * 8f)
        wheelSteer += (steerTarget - wheelSteer) * min(1f, dt * 6f)
        val targetRoll = (-wheelSteer * (mps / 18f).coerceAtMost(1f) * 0.08f).coerceIn(-0.06f, 0.06f)
        rollAnim += (targetRoll - rollAnim) * min(1f, dt * 6f)

        // Emit pixel dust & gravel debris when driving
        if (mps > 1.2f) {
            val intensity = (mps / 14f).coerceIn(0.25f, 2.8f) + (throttlePct.toFloat() / 100f) * 0.6f
            dustAccum += dt * 15f * intensity
            while (dustAccum >= 1f && particles.size < 115) {
                dustAccum -= 1f
                val side = if (Random.nextBoolean()) -0.88f else 0.88f
                val zPos = if (Random.nextFloat() < 0.78f) -1.55f else 1.20f
                particles.add(
                    Particle(
                        x = side + (Random.nextFloat() - 0.5f) * 0.30f,
                        y = 0.08f + Random.nextFloat() * 0.12f,
                        z = zPos - Random.nextFloat() * 0.25f,
                        vx = (Random.nextFloat() - 0.5f) * 0.6f + (if (side < 0) -0.25f else 0.25f),
                        vy = 0.35f + Random.nextFloat() * 0.55f,
                        vz = -(mps * 0.48f + 1.2f + Random.nextFloat() * 1.4f),
                        size = 0.11f + Random.nextFloat() * 0.10f,
                        life = 0f,
                        maxLife = 0.60f + Random.nextFloat() * 0.45f,
                        kind = PKind.DUST,
                        color = if (Random.nextBoolean()) 0xFFB09A7E.toInt() else 0xFF8C7A64.toInt()
                    )
                )
            }

            debrisAccum += dt * 10f * intensity
            while (debrisAccum >= 1f && particles.size < 115) {
                debrisAccum -= 1f
                val side = if (Random.nextBoolean()) -0.88f else 0.88f
                particles.add(
                    Particle(
                        x = side + (Random.nextFloat() - 0.5f) * 0.22f,
                        y = 0.10f,
                        z = -1.62f,
                        vx = (Random.nextFloat() - 0.5f) * 0.9f,
                        vy = 1.2f + Random.nextFloat() * 1.4f * intensity.coerceAtMost(1.8f),
                        vz = -(mps * 0.55f + 1.8f + Random.nextFloat() * 2.0f),
                        size = 0.055f + Random.nextFloat() * 0.035f,
                        life = 0f,
                        maxLife = 0.45f + Random.nextFloat() * 0.30f,
                        kind = PKind.DEBRIS,
                        color = if (Random.nextBoolean()) 0xFF635445.toInt() else 0xFF3E352C.toInt()
                    )
                )
            }
        }

        // Exhaust puffs
        if (rpm > 350) {
            exhaustAccum += dt * (3f + (rpm.toFloat() / 1200f))
            while (exhaustAccum >= 1f && particles.size < 115) {
                exhaustAccum -= 1f
                particles.add(
                    Particle(
                        x = -0.62f + (Random.nextFloat() - 0.5f) * 0.05f,
                        y = 0.34f,
                        z = -2.08f,
                        vx = -0.15f + (Random.nextFloat() - 0.5f) * 0.18f,
                        vy = 0.28f + Random.nextFloat() * 0.25f,
                        vz = -(0.8f + mps * 0.35f),
                        size = 0.07f + Random.nextFloat() * 0.04f,
                        life = 0f,
                        maxLife = 0.50f + Random.nextFloat() * 0.30f,
                        kind = PKind.EXHAUST,
                        color = 0xFFB0BCC8.toInt()
                    )
                )
            }
        }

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
                    p.vy -= 5.8f * dt
                    if (p.y < 0.02f) { p.y = 0.02f; p.vy = -p.vy * 0.25f }
                } else {
                    p.vy += 0.15f * dt
                    p.vz *= (1f - dt * 0.9f)
                }
            }
            i--
        }
    }

    // --- Ground trail, shadow & headlight beams ---
    private fun buildGround() {
        val trailW = 2.6f
        val segLen = 2.0f
        for (k in -4..4) {
            val z0 = k * segLen - roadOffset
            val z1 = z0 + segLen
            val col = if ((k and 1) == 0) 0xFF2B2621.toInt() else 0xFF25211D.toInt()
            groundFaces.add(Face(arrayOf(V3(-trailW, 0f, z0), V3(trailW, 0f, z0), V3(trailW, 0f, z1), V3(-trailW, 0f, z1)), col, unlit = true))
            for (tx in floatArrayOf(-0.88f, 0.88f)) {
                groundFaces.add(Face(arrayOf(V3(tx - 0.22f, 0.005f, z0), V3(tx + 0.22f, 0.005f, z0), V3(tx + 0.22f, 0.005f, z1), V3(tx - 0.22f, 0.005f, z1)), 0xFF1D1916.toInt(), unlit = true))
            }
            val sideCol = 0xFF352F27.toInt()
            groundFaces.add(Face(arrayOf(V3(-trailW - 1.6f, 0f, z0), V3(-trailW, 0f, z0), V3(-trailW, 0f, z1), V3(-trailW - 1.6f, 0f, z1)), sideCol, unlit = true))
            groundFaces.add(Face(arrayOf(V3(trailW, 0f, z0), V3(trailW + 1.6f, 0f, z0), V3(trailW + 1.6f, 0f, z1), V3(trailW, 0f, z1)), sideCol, unlit = true))
        }
        // Crisp dark ground shadow under Jeep
        groundFaces.add(Face(arrayOf(V3(-1.05f, 0.01f, -2.05f), V3(1.05f, 0.01f, -2.05f), V3(1.05f, 0.01f, 2.20f), V3(-1.05f, 0.01f, 2.20f)), 0xFF0B0C0F.toInt(), unlit = true, alpha = 175))

        // Headlight beams projected onto trail
        if (headlightsOn || highBeamsOn) {
            val beamLen = if (highBeamsOn) 4.4f else 2.8f
            val beamSpread = if (highBeamsOn) 0.95f else 0.65f
            val beamAlpha = if (highBeamsOn) 95 else 60
            val beamCol = if (highBeamsOn) 0xFFEAF6FF.toInt() else 0xFFFFF1C1.toInt()
            for (sx in floatArrayOf(-0.52f, 0.52f)) {
                groundFaces.add(Face(arrayOf(
                    V3(sx - 0.10f, 0.03f, 2.08f),
                    V3(sx + 0.10f, 0.03f, 2.08f),
                    V3(sx + beamSpread, 0.03f, 2.08f + beamLen),
                    V3(sx - beamSpread, 0.03f, 2.08f + beamLen)
                ), beamCol, unlit = true, alpha = beamAlpha))
            }
        }
    }

    // --- Solid Watertight 2015 Jeep Wrangler JK Unlimited ---
    private fun buildJeepJK(bodyYOff: Float, nowNs: Long) {
        val body = bodyColor
        val roof = 0xFF21252C.toInt()
        val trim = 0xFF1A1D22.toInt()
        val fender = 0xFF252930.toInt()
        val glass = 0xFF33526E.toInt()
        val interior = 0xFF14161A.toInt()
        val seat = 0xFF332D27.toInt()
        val blinkOn = ((nowNs / 380_000_000L) % 2L == 0L)
        val leftBlink = (hazardsOn || blinkLeftOn) && blinkOn
        val rightBlink = (hazardsOn || blinkRightOn) && blinkOn
        val braking = brakeOn || accelG < -0.08

        fun xf(p: V3): V3 {
            val cy = p.y - 0.55f
            val cz = p.z
            val cp = cos(pitchAnim); val sp = sin(pitchAnim)
            val y1 = cy * cp - cz * sp
            val z1 = cy * sp + cz * cp
            val cr = cos(rollAnim); val sr = sin(rollAnim)
            val x2 = p.x * cr - y1 * sr
            val y2 = p.x * sr + y1 * cr + 0.55f + bodyYOff
            return V3(x2, y2, z1)
        }

        fun addBodyBox(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, col: Int, unlit: Boolean = false) {
            addBoxTransformed(x0, y0, z0, x1, y1, z1, col, unlit, ::xf)
        }

        // 1. Undercarriage, chunky Sahara side steps & exhaust
        addBodyBox(-0.78f, 0.40f, -1.94f, 0.78f, 0.56f, 2.04f, trim)
        addBodyBox(-1.02f, 0.38f, -0.92f, -0.78f, 0.48f, 0.86f, trim)
        addBodyBox(0.78f, 0.38f, -0.92f, 1.02f, 0.48f, 0.86f, trim)
        addBodyBox(-0.70f, 0.32f, -2.14f, -0.54f, 0.42f, -1.78f, 0xFF5A626D.toInt())

        // 2. Bold Tapered Jeep Hood + Power Bulge + Cowl
        addFrustum(frontX = 0.72f, backX = 0.86f, y0 = 0.54f, y1 = 1.18f, zFront = 2.06f, zBack = 0.80f, col = body, xf = ::xf)
        addBodyBox(-0.46f, 1.18f, 0.90f, 0.46f, 1.24f, 1.94f, body)
        addBodyBox(-0.82f, 1.16f, 0.70f, 0.82f, 1.22f, 0.84f, trim)
        if (coolantC > 108.0) {
            addBodyBox(-0.58f, 0.52f, 1.25f, 0.58f, 0.58f, 1.98f, 0xFFFF3B30.toInt(), unlit = true)
        }

        // 3. Iconic Bold 7-Slot Front Grille + Big Round Headlights + Amber Turn Signals
        addBodyBox(-0.74f, 0.56f, 2.04f, 0.74f, 1.17f, 2.10f, body)
        for (s in -3..3) {
            val sx = s * 0.115f
            addBodyBox(sx - 0.036f, 0.65f, 2.09f, sx + 0.036f, 1.09f, 2.12f, 0xFF0B0D11.toInt(), unlit = true)
        }
        val hlCol = when {
            highBeamsOn -> 0xFFFFFFFF.toInt()
            headlightsOn -> 0xFFFFF2C4.toInt()
            else -> 0xFFA2AEBC.toInt()
        }
        for (sx in floatArrayOf(-0.55f, 0.55f)) {
            addOctagonZ(sx, 0.93f, 2.11f, 0.145f, trim, unlit = false, xf = ::xf)
            addOctagonZ(sx, 0.93f, 2.12f, 0.115f, hlCol, unlit = headlightsOn || highBeamsOn, xf = ::xf)
            val isBlink = if (sx < 0) leftBlink else rightBlink
            val turnCol = if (isBlink) 0xFFFFB800.toInt() else 0xFFA66010.toInt()
            addOctagonZ(sx, 0.69f, 2.115f, 0.068f, turnCol, unlit = isBlink, xf = ::xf)
        }

        // 4. Chunky Front Bumper with Tow Hooks & Fog Lights
        addBodyBox(-0.98f, 0.40f, 2.08f, 0.98f, 0.62f, 2.34f, trim)
        addBodyBox(-0.36f, 0.61f, 2.14f, -0.22f, 0.70f, 2.28f, 0xFF565E6A.toInt())
        addBodyBox(0.22f, 0.61f, 2.14f, 0.36f, 0.70f, 2.28f, 0xFF565E6A.toInt())
        val fogCol = if (headlightsOn || highBeamsOn) 0xFFFFE7A3.toInt() else 0xFF646E7A.toInt()
        addOctagonZ(-0.60f, 0.51f, 2.35f, 0.068f, fogCol, unlit = headlightsOn || highBeamsOn, xf = ::xf)
        addOctagonZ(0.60f, 0.51f, 2.35f, 0.068f, fogCol, unlit = headlightsOn || highBeamsOn, xf = ::xf)

        // 5. Chunky Black Trapezoidal Wrangler Fender Flares
        for (side in floatArrayOf(-1f, 1f)) {
            val xIn = side * 0.74f; val xOut = side * 1.12f
            addFenderFlare(xIn, xOut, zCenter = 1.42f, halfW = 0.56f, yTop = 1.04f, yBot = 0.58f, col = fender, xf = ::xf)
            addFenderFlare(xIn, xOut, zCenter = -1.35f, halfW = 0.54f, yTop = 1.06f, yBot = 0.58f, col = fender, xf = ::xf)
        }

        // 6. Interior Tub, Dash, Steering Wheel, Seats & Sport Roll Bar
        addBodyBox(-0.80f, 0.52f, -1.86f, 0.80f, 0.62f, 0.80f, interior)
        addBodyBox(-0.78f, 0.84f, 0.44f, 0.78f, 1.14f, 0.80f, 0xFF1F232A.toInt())
        addOctagonZ(-0.42f, 1.06f, 0.41f, 0.16f, 0xFF0E1014.toInt(), unlit = false, xf = ::xf)
        for (sx in floatArrayOf(-0.40f, 0.40f)) {
            addBodyBox(sx - 0.22f, 0.62f, -0.06f, sx + 0.22f, 0.76f, 0.34f, seat)
            addBodyBox(sx - 0.21f, 0.76f, -0.10f, sx + 0.21f, 1.34f, 0.04f, seat)
        }
        addBodyBox(-0.70f, 0.64f, -1.06f, 0.70f, 0.78f, -0.62f, seat)
        addBodyBox(-0.70f, 0.78f, -1.14f, 0.70f, 1.30f, -0.98f, seat)
        addBodyBox(-0.80f, 1.16f, -0.16f, -0.70f, 1.80f, -0.04f, trim)
        addBodyBox(0.70f, 1.16f, -0.16f, 0.80f, 1.80f, -0.04f, trim)
        addBodyBox(-0.80f, 1.72f, -0.16f, 0.80f, 1.82f, -0.04f, trim)

        // 7. Rear Quarters, Rocker Sills & Thicker B-Pillars
        addBodyBox(-0.88f, 0.54f, -1.88f, -0.76f, 1.18f, -0.90f, body)
        addBodyBox(0.76f, 0.54f, -1.88f, 0.88f, 1.18f, -0.90f, body)
        addBodyBox(-0.88f, 0.52f, -0.90f, -0.76f, 0.64f, 0.82f, body)
        addBodyBox(0.76f, 0.52f, -0.90f, 0.88f, 0.64f, 0.82f, body)
        addBodyBox(-0.88f, 0.64f, -0.12f, -0.78f, 1.86f, 0.00f, trim)
        addBodyBox(0.78f, 0.64f, -0.12f, 0.88f, 1.86f, 0.00f, trim)

        // 8. Upright Windshield + Boxy Matte-Black Freedom Top Hardtop Roof
        addSlantedWindshield(0.86f, 1.16f, 1.88f, 0.82f, 0.50f, body, glass, ::xf)
        addBodyBox(-0.88f, 1.80f, -1.86f, 0.88f, 1.94f, 0.54f, roof)
        addBodyBox(-0.88f, 1.74f, -0.92f, -0.76f, 1.86f, 0.54f, roof)
        addBodyBox(0.76f, 1.74f, -0.92f, 0.88f, 1.86f, 0.54f, roof)
        addBodyBox(-0.88f, 1.18f, -1.88f, -0.76f, 1.84f, -1.64f, roof)
        addBodyBox(-0.88f, 1.18f, -1.06f, -0.76f, 1.84f, -0.90f, roof)
        addBodyBox(-0.85f, 1.22f, -1.66f, -0.78f, 1.78f, -1.04f, glass)
        addBodyBox(0.76f, 1.18f, -1.88f, 0.88f, 1.84f, -1.64f, roof)
        addBodyBox(0.76f, 1.18f, -1.06f, 0.88f, 1.84f, -0.90f, roof)
        addBodyBox(0.78f, 1.22f, -1.66f, 0.85f, 1.78f, -1.04f, glass)

        // 9. Articulated Doors (FL, FR, RL, RR) & Rear Swing-Gate + Meaty Spare Tire
        buildDoor(-0.88f, 0.78f, 0.82f, animFL, true, true, body, glass, trim, ::xf)
        buildDoor(0.88f, 0.78f, 0.82f, -animFR, false, true, body, glass, trim, ::xf)
        buildDoor(-0.88f, -0.10f, 0.80f, animRL, true, false, body, glass, trim, ::xf)
        buildDoor(0.88f, -0.10f, 0.80f, -animRR, false, false, body, glass, trim, ::xf)
        buildTailgate(-animGate, body, roof, glass, trim, ::xf)

        // 10. Chunky Rear Bumper & Bold Rectangular JK Taillights
        addBodyBox(-0.98f, 0.40f, -2.12f, 0.98f, 0.60f, -1.86f, trim)
        val tailCol = when {
            braking -> 0xFFFF2424.toInt()
            headlightsOn || highBeamsOn -> 0xFFCC1E1E.toInt()
            else -> 0xFF7A1919.toInt()
        }
        val tailUnlit = braking || headlightsOn || highBeamsOn
        addBodyBox(-0.93f, 0.64f, -1.96f, -0.79f, 0.96f, -1.84f, tailCol, unlit = tailUnlit)
        addBodyBox(0.79f, 0.64f, -1.96f, 0.93f, 0.96f, -1.84f, tailCol, unlit = tailUnlit)
        if (leftBlink) addBodyBox(-0.94f, 0.60f, -1.97f, -0.79f, 0.70f, -1.85f, 0xFFFFB800.toInt(), unlit = true)
        if (rightBlink) addBodyBox(0.79f, 0.60f, -1.97f, 0.94f, 0.70f, -1.85f, 0xFFFFB800.toInt(), unlit = true)

        // 11. 4 Chunky Spinning Mud-Terrain Off-Road Wheels
        buildWheel(-0.92f, 0.45f, 1.42f, 0.45f, 0.36f, wheelSteer, wheelSpin)
        buildWheel(0.92f, 0.45f, 1.42f, 0.45f, 0.36f, wheelSteer, wheelSpin)
        buildWheel(-0.92f, 0.45f, -1.35f, 0.45f, 0.36f, 0f, wheelSpin)
        buildWheel(0.92f, 0.45f, -1.35f, 0.45f, 0.36f, 0f, wheelSpin)
    }

    private fun buildGenericSuv(bodyYOff: Float, nowNs: Long) {
        val body = bodyColor
        val trim = 0xFF1A1D22.toInt()
        val glass = 0xFF33526E.toInt()
        val braking = brakeOn || accelG < -0.08
        val hlCol = when {
            highBeamsOn -> 0xFFFFFFFF.toInt()
            headlightsOn -> 0xFFFFF2C4.toInt()
            else -> 0xFF96A2B0.toInt()
        }
        fun xf(p: V3): V3 {
            val cy = p.y - 0.5f; val cz = p.z
            val cp = cos(pitchAnim); val sp = sin(pitchAnim)
            return V3(p.x, cy * cp - cz * sp + 0.5f + bodyYOff, cy * sp + cz * cp)
        }
        addBoxTransformed(-0.84f, 0.34f, -1.95f, 0.84f, 0.96f, 2.02f, body, false, ::xf)
        addBoxTransformed(-0.76f, 0.96f, -1.55f, 0.76f, 1.56f, 0.55f, body, false, ::xf)
        addSlantedWindshield(0.75f, 0.96f, 1.54f, 0.95f, 0.52f, body, glass, ::xf)
        addBoxTransformed(-0.86f, 0.30f, 1.98f, 0.86f, 0.50f, 2.12f, trim, false, ::xf)
        addBoxTransformed(-0.86f, 0.30f, -2.08f, 0.86f, 0.50f, -1.94f, trim, false, ::xf)
        addBoxTransformed(-0.74f, 0.66f, 2.01f, -0.44f, 0.84f, 2.06f, hlCol, headlightsOn || highBeamsOn, ::xf)
        addBoxTransformed(0.44f, 0.66f, 2.01f, 0.74f, 0.84f, 2.06f, hlCol, headlightsOn || highBeamsOn, ::xf)
        val tailCol = if (braking) 0xFFFF2424.toInt() else if (headlightsOn) 0xFFCC1E1E.toInt() else 0xFF6E1616.toInt()
        addBoxTransformed(-0.76f, 0.68f, -1.99f, -0.44f, 0.86f, -1.94f, tailCol, braking || headlightsOn, ::xf)
        addBoxTransformed(0.44f, 0.68f, -1.99f, 0.76f, 0.86f, -1.94f, tailCol, braking || headlightsOn, ::xf)
        buildDoor(-0.85f, 0.82f, 0.85f, animFL, true, true, body, glass, trim, ::xf)
        buildDoor(0.85f, 0.82f, 0.85f, -animFR, false, true, body, glass, trim, ::xf)
        buildDoor(-0.85f, -0.06f, 0.80f, animRL, true, false, body, glass, trim, ::xf)
        buildDoor(0.85f, -0.06f, 0.80f, -animRR, false, false, body, glass, trim, ::xf)
        buildWheel(-0.84f, 0.36f, 1.32f, 0.36f, 0.24f, wheelSteer, wheelSpin)
        buildWheel(0.84f, 0.36f, 1.32f, 0.36f, 0.24f, wheelSteer, wheelSpin)
        buildWheel(-0.84f, 0.36f, -1.30f, 0.36f, 0.24f, 0f, wheelSpin)
        buildWheel(0.84f, 0.36f, -1.30f, 0.36f, 0.24f, 0f, wheelSpin)
    }

    // --- Articulated Sub-Mesh Builders ---

    private fun buildDoor(
        hingeX: Float, hingeZ: Float, length: Float, angle: Float,
        isLeft: Boolean, hasMirror: Boolean,
        bodyCol: Int, glassCol: Int, trimCol: Int, xf: (V3) -> V3
    ) {
        val ca = cos(angle); val sa = sin(angle)
        val thick = if (isLeft) 0.06f else -0.06f
        fun dxf(lx: Float, ly: Float, lz: Float): V3 {
            val rx = lx * ca + lz * sa
            val rz = -lx * sa + lz * ca
            return xf(V3(hingeX + rx, ly, hingeZ + rz))
        }
        val x0 = min(0f, thick); val x1 = max(0f, thick)
        addBoxTransformed(x0, 0.62f, -length, x1, 1.18f, 0f, bodyCol, false) { p -> dxf(p.x, p.y, p.z) }
        addBoxTransformed(x0, 1.18f, -length, x1, 1.78f, -length + 0.08f, bodyCol, false) { p -> dxf(p.x, p.y, p.z) }
        addBoxTransformed(x0, 1.18f, -0.08f, x1, 1.78f, 0f, bodyCol, false) { p -> dxf(p.x, p.y, p.z) }
        addBoxTransformed(x0, 1.72f, -length, x1, 1.80f, 0f, bodyCol, false) { p -> dxf(p.x, p.y, p.z) }
        val gx = thick * 0.5f
        vehicleFaces.add(Face(arrayOf(
            dxf(gx, 1.20f, -0.08f), dxf(gx, 1.20f, -length + 0.08f),
            dxf(gx, 1.72f, -length + 0.08f), dxf(gx, 1.72f, -0.08f)
        ), glassCol, alpha = 215))
        val outX = if (isLeft) -0.035f else 0.035f
        addBoxTransformed(min(0f, outX), 1.02f, -length + 0.10f, max(0f, outX), 1.10f, -length + 0.26f, trimCol, false) { p -> dxf(p.x, p.y, p.z) }
        addBoxTransformed(min(0f, outX), 0.74f, -0.12f, max(0f, outX), 0.82f, -0.02f, trimCol, false) { p -> dxf(p.x, p.y, p.z) }
        addBoxTransformed(min(0f, outX), 1.04f, -0.12f, max(0f, outX), 1.12f, -0.02f, trimCol, false) { p -> dxf(p.x, p.y, p.z) }
        if (hasMirror) {
            val mx0 = if (isLeft) -0.26f else 0.04f
            val mx1 = if (isLeft) -0.04f else 0.26f
            addBoxTransformed(mx0, 1.20f, -0.22f, mx1, 1.38f, -0.06f, trimCol, false) { p -> dxf(p.x, p.y, p.z) }
        }
    }

    private fun buildTailgate(angle: Float, bodyCol: Int, roofCol: Int, glassCol: Int, trimCol: Int, xf: (V3) -> V3) {
        val hingeX = 0.76f; val hingeZ = -1.85f
        val ca = cos(angle); val sa = sin(angle)
        fun txf(lx: Float, ly: Float, lz: Float): V3 {
            val rx = lx * ca + lz * sa
            val rz = -lx * sa + lz * ca
            return xf(V3(hingeX + rx, ly, hingeZ + rz))
        }
        addBoxTransformed(-1.56f, 0.58f, -0.08f, 0f, 1.20f, 0f, bodyCol, false) { p -> txf(p.x, p.y, p.z) }
        addBoxTransformed(-1.56f, 1.20f, -0.07f, 0f, 1.82f, 0f, roofCol, false) { p -> txf(p.x, p.y, p.z) }
        vehicleFaces.add(Face(arrayOf(
            txf(-1.42f, 1.26f, -0.08f), txf(-0.14f, 1.26f, -0.08f),
            txf(-0.14f, 1.76f, -0.08f), txf(-1.42f, 1.76f, -0.08f)
        ), glassCol, alpha = 220))
        val spX = -0.78f; val spY = 1.04f; val spZ0 = -0.08f; val spZ1 = -0.42f
        val segs = 10; val r = 0.43f; val rimR = 0.23f
        val tireCol = 0xFF17191D.toInt(); val rimCol = 0xFF9AA3AE.toInt()
        for (i in 0 until segs) {
            val a0 = (i * 2 * PI / segs).toFloat()
            val a1 = ((i + 1) * 2 * PI / segs).toFloat()
            val c0 = cos(a0); val s0 = sin(a0); val c1 = cos(a1); val s1 = sin(a1)
            vehicleFaces.add(Face(arrayOf(
                txf(spX + c0 * r, spY + s0 * r, spZ0),
                txf(spX + c1 * r, spY + s1 * r, spZ0),
                txf(spX + c1 * r, spY + s1 * r, spZ1),
                txf(spX + c0 * r, spY + s0 * r, spZ1)
            ), if ((i and 1) == 0) tireCol else 0xFF23272E.toInt()))
            vehicleFaces.add(Face(arrayOf(
                txf(spX + c0 * rimR, spY + s0 * rimR, spZ1),
                txf(spX + c1 * rimR, spY + s1 * rimR, spZ1),
                txf(spX + c1 * r, spY + s1 * r, spZ1),
                txf(spX + c0 * r, spY + s0 * r, spZ1)
            ), tireCol))
            vehicleFaces.add(Face(arrayOf(
                txf(spX, spY, spZ1 - 0.01f),
                txf(spX + c0 * rimR, spY + s0 * rimR, spZ1 - 0.01f),
                txf(spX + c1 * rimR, spY + s1 * rimR, spZ1 - 0.01f)
            ), if ((i and 1) == 0) rimCol else 0xFF6B737E.toInt()))
        }
        val brakeCol = if (brakeOn || accelG < -0.08) 0xFFFF2424.toInt() else 0xFF6E1616.toInt()
        addBoxTransformed(-0.90f, 1.40f, -0.22f, -0.62f, 1.47f, -0.14f, brakeCol, brakeOn || accelG < -0.08) { p -> txf(p.x, p.y, p.z) }
    }

    private fun buildWheel(cx: Float, cy: Float, cz: Float, r: Float, w: Float, steer: Float, spin: Float) {
        val segs = 10
        val halfW = w * 0.5f
        val rimR = r * 0.54f
        val cs = cos(steer); val ss = sin(steer)
        fun wxf(lx: Float, ly: Float, lz: Float): V3 {
            val rx = lx * cs + lz * ss
            val rz = -lx * ss + lz * cs
            return V3(cx + rx, cy + ly, cz + rz)
        }
        val tireDark = 0xFF16181C.toInt()
        val tireLight = 0xFF252930.toInt()
        val rimSilver = 0xFFA4ADB8.toInt()
        val rimDark = 0xFF565E68.toInt()
        val isLeft = cx < 0f
        val outerX = if (isLeft) -halfW else halfW
        val innerX = -outerX

        for (i in 0 until segs) {
            val a0 = spin + (i * 2 * PI / segs).toFloat()
            val a1 = spin + ((i + 1) * 2 * PI / segs).toFloat()
            val y0 = sin(a0); val z0 = cos(a0)
            val y1 = sin(a1); val z1 = cos(a1)
            vehicleFaces.add(Face(arrayOf(
                wxf(innerX, y0 * r, z0 * r),
                wxf(outerX, y0 * r, z0 * r),
                wxf(outerX, y1 * r, z1 * r),
                wxf(innerX, y1 * r, z1 * r)
            ), if ((i and 1) == 0) tireDark else tireLight))
            vehicleFaces.add(Face(arrayOf(
                wxf(outerX, y0 * rimR, z0 * rimR),
                wxf(outerX, y1 * rimR, z1 * rimR),
                wxf(outerX, y1 * r, z1 * r),
                wxf(outerX, y0 * r, z0 * r)
            ), tireDark))
            vehicleFaces.add(Face(arrayOf(
                wxf(outerX + (if (isLeft) -0.01f else 0.01f), 0f, 0f),
                wxf(outerX + (if (isLeft) -0.01f else 0.01f), y0 * rimR, z0 * rimR),
                wxf(outerX + (if (isLeft) -0.01f else 0.01f), y1 * rimR, z1 * rimR)
            ), if ((i and 1) == 0) rimSilver else rimDark))
        }
    }

    // --- Primitive Geometry Helpers ---

    private fun addBoxTransformed(
        x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float,
        col: Int, unlit: Boolean, xf: (V3) -> V3
    ) {
        val p000 = xf(V3(x0, y0, z0)); val p100 = xf(V3(x1, y0, z0))
        val p110 = xf(V3(x1, y1, z0)); val p010 = xf(V3(x0, y1, z0))
        val p001 = xf(V3(x0, y0, z1)); val p101 = xf(V3(x1, y0, z1))
        val p111 = xf(V3(x1, y1, z1)); val p011 = xf(V3(x0, y1, z1))
        vehicleFaces.add(Face(arrayOf(p001, p101, p111, p011), col, unlit))
        vehicleFaces.add(Face(arrayOf(p100, p000, p010, p110), col, unlit))
        vehicleFaces.add(Face(arrayOf(p011, p111, p110, p010), col, unlit))
        vehicleFaces.add(Face(arrayOf(p000, p100, p101, p001), col, unlit))
        vehicleFaces.add(Face(arrayOf(p000, p001, p011, p010), col, unlit))
        vehicleFaces.add(Face(arrayOf(p101, p100, p110, p111), col, unlit))
    }

    private fun addFrustum(
        frontX: Float, backX: Float, y0: Float, y1: Float, zFront: Float, zBack: Float,
        col: Int, xf: (V3) -> V3
    ) {
        val flb = xf(V3(-frontX, y0, zFront)); val frb = xf(V3(frontX, y0, zFront))
        val flt = xf(V3(-frontX, y1, zFront)); val frt = xf(V3(frontX, y1, zFront))
        val blb = xf(V3(-backX, y0, zBack));   val brb = xf(V3(backX, y0, zBack))
        val blt = xf(V3(-backX, y1, zBack));   val brt = xf(V3(backX, y1, zBack))
        vehicleFaces.add(Face(arrayOf(flt, frt, brt, blt), col))
        vehicleFaces.add(Face(arrayOf(blb, flb, flt, blt), col))
        vehicleFaces.add(Face(arrayOf(frb, brb, brt, frt), col))
        vehicleFaces.add(Face(arrayOf(flb, frb, frt, flt), col))
    }

    private fun addFenderFlare(
        xIn: Float, xOut: Float, zCenter: Float, halfW: Float, yTop: Float, yBot: Float,
        col: Int, xf: (V3) -> V3
    ) {
        val zF = zCenter + halfW; val zB = zCenter - halfW
        val zFt = zCenter + halfW * 0.62f; val zBt = zCenter - halfW * 0.62f
        val topInF = xf(V3(xIn, yTop, zFt)); val topInB = xf(V3(xIn, yTop, zBt))
        val topOutF = xf(V3(xOut, yTop - 0.03f, zFt)); val topOutB = xf(V3(xOut, yTop - 0.03f, zBt))
        val botInF = xf(V3(xIn, yBot, zF)); val botOutF = xf(V3(xOut, yBot, zF))
        val botInB = xf(V3(xIn, yBot, zB)); val botOutB = xf(V3(xOut, yBot, zB))
        vehicleFaces.add(Face(arrayOf(topInB, topInF, topOutF, topOutB), col))
        vehicleFaces.add(Face(arrayOf(topInF, botInF, botOutF, topOutF), col))
        vehicleFaces.add(Face(arrayOf(botInB, topInB, topOutB, botOutB), col))
    }

    private fun addSlantedWindshield(
        xHalf: Float, yBot: Float, yTop: Float, zBot: Float, zTop: Float,
        frameCol: Int, glassCol: Int, xf: (V3) -> V3
    ) {
        val bl = xf(V3(-xHalf, yBot, zBot)); val br = xf(V3(xHalf, yBot, zBot))
        val tr = xf(V3(xHalf, yTop, zTop));  val tl = xf(V3(-xHalf, yTop, zTop))
        vehicleFaces.add(Face(arrayOf(bl, br, tr, tl), frameCol))
        val gx = xHalf - 0.09f
        val gbl = xf(V3(-gx, yBot + 0.08f, zBot + 0.015f))
        val gbr = xf(V3(gx, yBot + 0.08f, zBot + 0.015f))
        val gtr = xf(V3(gx, yTop - 0.07f, zTop + 0.015f))
        val gtl = xf(V3(-gx, yTop - 0.07f, zTop + 0.015f))
        vehicleFaces.add(Face(arrayOf(gbl, gbr, gtr, gtl), glassCol, alpha = 225))
    }

    private fun addOctagonZ(cx: Float, cy: Float, cz: Float, r: Float, col: Int, unlit: Boolean, xf: (V3) -> V3) {
        val pts = Array(8) { i ->
            val a = (i * PI / 4.0).toFloat()
            xf(V3(cx + cos(a) * r, cy + sin(a) * r, cz))
        }
        vehicleFaces.add(Face(pts, col, unlit))
    }

    private fun shadeColor(color: Int, factor: Float): Int {
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
