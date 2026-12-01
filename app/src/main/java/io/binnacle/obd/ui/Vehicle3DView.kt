package io.binnacle.obd.ui

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import kotlin.math.*
import kotlin.random.Random

/**
 * Interactive flat-shaded low-poly 3D vehicle renderer driven by live OBD/sensor data.
 * Features an accurate low-poly Jeep Wrangler JK Unlimited model (with 7-slot grille,
 * round headlights, Freedom Top, trapezoidal fender flares, articulated doors + tailgate
 * with mounted spare tire, spinning mud-terrain tires, suspension pitch/roll, headlight
 * beams, brake/turn lights, scrolling trail, kicked-up dust/gravel debris, and exhaust).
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
    var steerTarget: Float = 0f // radians (-0.45..0.45)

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

    // --- Camera state ---
    var camYaw: Float = 0.62f      // radians around Y (0 = looking from +Z front)
    var camPitch: Float = 0.28f    // elevation radians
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

    // --- Particles (dust, gravel debris, exhaust) ---
    private enum class PKind { DUST, DEBRIS, EXHAUST }
    private class Particle(
        var x: Float, var y: Float, var z: Float,
        var vx: Float, var vy: Float, var vz: Float,
        var size: Float, var life: Float, var maxLife: Float,
        var kind: PKind, var color: Int
    )
    private val particles = ArrayList<Particle>(140)
    private var dustAccum = 0f
    private var debrisAccum = 0f
    private var exhaustAccum = 0f

    // --- 3D math & rendering structures ---
    private data class V3(val x: Float, val y: Float, val z: Float)
    private class Face(val pts: Array<V3>, val color: Int, val unlit: Boolean = false, val alpha: Int = 255)
    private class ProjFace(val sx: FloatArray, val sy: FloatArray, val depth: Float, val color: Int, val alpha: Int)

    private val faces = ArrayList<Face>(520)
    private val projFaces = ArrayList<ProjFace>(520)
    private val path = Path()
    private val d = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 0.8f * d; color = 0x26000000
    }
    private val hudBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xAA0E1116.toInt() }
    private val hudText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.TEXT; textSize = 12f * d; typeface = Typeface.DEFAULT_BOLD
    }
    private val hudDim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.DIM; textSize = 10f * d }
    private val bgRect = RectF()
    private val skyPaint = Paint()

    // Light direction (normalized, upper-front-left)
    private val lx = -0.45f
    private val ly = 0.78f
    private val lz = 0.43f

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
                if (now - lastTapTs < 280) {
                    setCameraPreset(0.62f, 0.28f)
                }
                lastTapTs = now
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - lastTouchX
                val dy = ev.y - lastTouchY
                lastTouchX = ev.x; lastTouchY = ev.y
                camYaw -= dx * 0.0085f
                camPitch = (camPitch + dy * 0.0065f).coerceIn(0.08f, 1.15f)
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
            intArrayOf(0xFF101722.toInt(), 0xFF161E2B.toInt(), 0xFF1C1A17.toInt()),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(c: Canvas) {
        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1e9f).coerceIn(0.001f, 0.05f)
        lastFrameNs = nowNs

        stepSimulation(dt)

        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 1f || h <= 1f) return

        // Rounded background sky + ground gradient
        bgRect.set(0f, 0f, w, h)
        path.reset()
        path.addRoundRect(bgRect, 14 * d, 14 * d, Path.Direction.CW)
        c.save()
        c.clipPath(path)
        c.drawRect(bgRect, skyPaint)

        // Build 3D scene
        faces.clear()
        val mps = (speedKph / 3.6).toFloat().coerceAtLeast(0f)
        val idleVib = if (rpm > 350) (sin(nowNs / 1.5e7) * 0.004 * (rpm / 1000.0).coerceIn(0.5, 2.5)).toFloat() else 0f
        val roadBounce = if (mps > 0.5f) (sin(roadOffset * 2.6f) * 0.014f * (mps / 18f).coerceIn(0.2f, 1.4f)) else 0f
        val bodyYOff = idleVib + roadBounce

        buildGround(mps)
        if (modelType == ModelType.JEEP_JK) {
            buildJeepJK(bodyYOff, nowNs)
        } else {
            buildGenericSuv(bodyYOff, nowNs)
        }

        // Camera position
        val camDist = 6.4f
        val lookY = 0.85f
        val cosP = cos(camPitch); val sinP = sin(camPitch)
        val cosY = cos(camYaw); val sinY = sin(camYaw)
        val camX = camDist * cosP * sinY
        val camY = lookY + camDist * sinP
        val camZ = camDist * cosP * cosY

        // Camera basis vectors (forward, right, up)
        val fx = -cosP * sinY; val fy = -sinP; val fz = -cosP * cosY
        var rx = -fz; var ry = 0f; var rz = fx
        val rLen = sqrt(rx * rx + rz * rz).coerceAtLeast(1e-5f)
        rx /= rLen; rz /= rLen
        val ux = ry * fz - rz * fy
        val uy = rz * fx - rx * fz
        val uz = rx * fy - ry * fx

        val fov = min(w, h) * 1.18f
        val cx = w * 0.5f
        val cy = h * 0.54f

        fun projectPoint(p: V3): Triple<Float, Float, Float>? {
            val dx = p.x - camX; val dy = p.y - camY; val dz = p.z - camZ
            val cz = dx * fx + dy * fy + dz * fz
            if (cz < 0.35f) return null
            val px = dx * rx + dy * ry + dz * rz
            val py = dx * ux + dy * uy + dz * uz
            return Triple(cx + (px / cz) * fov, cy - (py / cz) * fov, cz)
        }

        // Project & shade faces
        projFaces.clear()
        for (f in faces) {
            val pts = f.pts
            val n = pts.size
            val sx = FloatArray(n)
            val sy = FloatArray(n)
            var depthSum = 0f
            var ok = true
            for (i in 0 until n) {
                val pr = projectPoint(pts[i])
                if (pr == null) { ok = false; break }
                sx[i] = pr.first; sy[i] = pr.second; depthSum += pr.third
            }
            if (!ok) continue

            // Compute face normal for lighting
            val shaded = if (f.unlit) f.color else {
                val e1x = pts[1].x - pts[0].x; val e1y = pts[1].y - pts[0].y; val e1z = pts[1].z - pts[0].z
                val e2x = pts[2].x - pts[0].x; val e2y = pts[2].y - pts[0].y; val e2z = pts[2].z - pts[0].z
                var nx = e1y * e2z - e1z * e2y
                var ny = e1z * e2x - e1x * e2z
                var nz = e1x * e2y - e1y * e2x
                val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
                nx /= nLen; ny /= nLen; nz /= nLen
                // Flip normal if pointing away from camera (double-sided low-poly thin panels)
                val toCamX = camX - pts[0].x; val toCamY = camY - pts[0].y; val toCamZ = camZ - pts[0].z
                if (nx * toCamX + ny * toCamY + nz * toCamZ < 0f) { nx = -nx; ny = -ny; nz = -nz }
                val diff = (nx * lx + ny * ly + nz * lz).coerceAtLeast(0f)
                val skyFill = (ny * 0.5f + 0.5f) * 0.18f
                val light = (0.38f + diff * 0.58f + skyFill).coerceIn(0.28f, 1.12f)
                shadeColor(f.color, light)
            }
            projFaces.add(ProjFace(sx, sy, depthSum / n, shaded, f.alpha))
        }

        // Painter's algorithm: far to near
        projFaces.sortByDescending { it.depth }

        for (pf in projFaces) {
            path.reset()
            path.moveTo(pf.sx[0], pf.sy[0])
            for (i in 1 until pf.sx.size) path.lineTo(pf.sx[i], pf.sy[i])
            path.close()
            fillPaint.color = pf.color
            fillPaint.alpha = pf.alpha
            c.drawPath(path, fillPaint)
            if (pf.alpha > 200) {
                c.drawPath(path, edgePaint)
            }
        }

        // Render particles (dust, debris, exhaust)
        for (p in particles) {
            val pr = projectPoint(V3(p.x, p.y, p.z)) ?: continue
            val t = (p.life / p.maxLife).coerceIn(0f, 1f)
            val rad = (p.size / pr.third) * fov * (if (p.kind == PKind.DEBRIS) 1f else 0.7f + 1.1f * t)
            fillPaint.color = p.color
            fillPaint.alpha = when (p.kind) {
                PKind.DUST -> ((1f - t) * 140).toInt().coerceIn(0, 255)
                PKind.EXHAUST -> ((1f - t) * 110).toInt().coerceIn(0, 255)
                PKind.DEBRIS -> ((1f - t * 0.5f) * 235).toInt().coerceIn(0, 255)
            }
            if (p.kind == PKind.DEBRIS) {
                // Crisp diamond / low-poly pebble
                path.reset()
                path.moveTo(pr.first, pr.second - rad)
                path.lineTo(pr.first + rad, pr.second)
                path.lineTo(pr.first, pr.second + rad * 0.8f)
                path.lineTo(pr.first - rad, pr.second)
                path.close()
                c.drawPath(path, fillPaint)
            } else {
                // Low-poly hexagonal puff
                path.reset()
                for (i in 0..5) {
                    val a = i * (PI.toFloat() / 3f)
                    val px = pr.first + cos(a) * rad
                    val py = pr.second + sin(a) * rad * 0.85f
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close()
                c.drawPath(path, fillPaint)
            }
        }

        // Compact telemetry HUD overlay
        drawHud(c, w, h)

        c.restore()

        // Outer border
        edgePaint.color = C.LINE
        edgePaint.strokeWidth = 1f * d
        c.drawRoundRect(bgRect, 14 * d, 14 * d, edgePaint)
        edgePaint.color = 0x26000000
        edgePaint.strokeWidth = 0.8f * d

        if (running) postInvalidateOnAnimation()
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
            camYaw += dt * 0.35f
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

        // Suspension pitch (squat on accel, nose-dive on brake) & steering
        val targetPitchBody = (-accelG.toFloat() * 0.09f).coerceIn(-0.07f, 0.07f)
        pitchAnim += (targetPitchBody - pitchAnim) * min(1f, dt * 8f)
        wheelSteer += (steerTarget - wheelSteer) * min(1f, dt * 6f)
        val targetRoll = (-wheelSteer * (mps / 18f).coerceAtMost(1f) * 0.08f).coerceIn(-0.06f, 0.06f)
        rollAnim += (targetRoll - rollAnim) * min(1f, dt * 6f)

        // Emit dust & debris when driving
        if (mps > 1.2f) {
            val intensity = (mps / 14f).coerceIn(0.25f, 2.8f) + (throttlePct.toFloat() / 100f) * 0.6f
            dustAccum += dt * 16f * intensity
            while (dustAccum >= 1f && particles.size < 135) {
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
                        size = 0.14f + Random.nextFloat() * 0.14f,
                        life = 0f,
                        maxLife = 0.65f + Random.nextFloat() * 0.55f,
                        kind = PKind.DUST,
                        color = if (Random.nextBoolean()) 0xFFA69076.toInt() else 0xFF8C7A64.toInt()
                    )
                )
            }

            debrisAccum += dt * 10f * intensity
            while (debrisAccum >= 1f && particles.size < 135) {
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
                        size = 0.045f + Random.nextFloat() * 0.035f,
                        life = 0f,
                        maxLife = 0.45f + Random.nextFloat() * 0.35f,
                        kind = PKind.DEBRIS,
                        color = if (Random.nextBoolean()) 0xFF5A4E42.toInt() else 0xFF3E362E.toInt()
                    )
                )
            }
        }

        // Exhaust puffs when engine running
        if (rpm > 350) {
            exhaustAccum += dt * (3f + (rpm.toFloat() / 1200f))
            while (exhaustAccum >= 1f && particles.size < 135) {
                exhaustAccum -= 1f
                particles.add(
                    Particle(
                        x = -0.62f + (Random.nextFloat() - 0.5f) * 0.05f,
                        y = 0.34f,
                        z = -2.08f,
                        vx = -0.15f + (Random.nextFloat() - 0.5f) * 0.18f,
                        vy = 0.28f + Random.nextFloat() * 0.25f,
                        vz = -(0.8f + mps * 0.35f),
                        size = 0.07f + Random.nextFloat() * 0.05f,
                        life = 0f,
                        maxLife = 0.55f + Random.nextFloat() * 0.35f,
                        kind = PKind.EXHAUST,
                        color = 0xFFB0BCC8.toInt()
                    )
                )
            }
        }

        // Step & prune particles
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

    // --- Ground trail & shadow ---
    private fun buildGround(mps: Float) {
        // Trail surface strips
        val trailW = 2.6f
        val segLen = 2.0f
        for (k in -4..4) {
            val z0 = k * segLen - roadOffset
            val z1 = z0 + segLen
            val col = if ((k and 1) == 0) 0xFF26231F.toInt() else 0xFF221F1C.toInt()
            faces.add(Face(arrayOf(V3(-trailW, 0f, z0), V3(trailW, 0f, z0), V3(trailW, 0f, z1), V3(-trailW, 0f, z1)), col, unlit = true))
            // Tire track ruts
            for (tx in floatArrayOf(-0.88f, 0.88f)) {
                faces.add(Face(arrayOf(V3(tx - 0.22f, 0.005f, z0), V3(tx + 0.22f, 0.005f, z0), V3(tx + 0.22f, 0.005f, z1), V3(tx - 0.22f, 0.005f, z1)), 0xFF1A1815.toInt(), unlit = true))
            }
            // Side pebbles / trail edge markers moving past
            val sideCol = 0xFF332D26.toInt()
            faces.add(Face(arrayOf(V3(-trailW - 1.2f, 0f, z0), V3(-trailW, 0f, z0), V3(-trailW, 0f, z1), V3(-trailW - 1.2f, 0f, z1)), sideCol, unlit = true))
            faces.add(Face(arrayOf(V3(trailW, 0f, z0), V3(trailW + 1.2f, 0f, z0), V3(trailW + 1.2f, 0f, z1), V3(trailW, 0f, z1)), sideCol, unlit = true))
        }
        // Soft ground shadow directly under vehicle
        faces.add(Face(arrayOf(V3(-1.05f, 0.01f, -2.05f), V3(1.05f, 0.01f, -2.05f), V3(1.05f, 0.01f, 2.20f), V3(-1.05f, 0.01f, 2.20f)), 0xFF0A0B0D.toInt(), unlit = true, alpha = 155))
    }

    // --- Accurate Low-Poly 2015 Jeep Wrangler JK Unlimited ---
    private fun buildJeepJK(bodyYOff: Float, nowNs: Long) {
        val body = bodyColor
        val roof = 0xFF1F2329.toInt()       // Matte black Freedom Top
        val trim = 0xFF1A1D22.toInt()       // Bumpers, mirrors, grille slots, hinges
        val fender = 0xFF23272E.toInt()     // Rugged black fender flares
        val glass = 0xFF2A3E52.toInt()      // Tinted glass
        val interior = 0xFF14161A.toInt()   // Cabin tub & seats
        val seat = 0xFF2E2A26.toInt()       // Dark saddle/charcoal seats
        val blinkOn = ((nowNs / 380_000_000L) % 2L == 0L)
        val leftBlink = (hazardsOn || blinkLeftOn) && blinkOn
        val rightBlink = (hazardsOn || blinkRightOn) && blinkOn
        val braking = brakeOn || accelG < -0.08

        fun xf(p: V3): V3 {
            // Apply suspension pitch (around X), roll (around Z), and vertical bounce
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

        // 1. Undercarriage / frame rails / rock sliders
        addBodyBox(-0.76f, 0.38f, -1.92f, 0.76f, 0.52f, 2.02f, trim)
        // Side step bars (Sahara running boards)
        addBodyBox(-0.96f, 0.36f, -0.92f, -0.78f, 0.43f, 0.85f, trim)
        addBodyBox(0.78f, 0.36f, -0.92f, 0.96f, 0.43f, 0.85f, trim)
        // Exhaust pipe (rear left)
        addBodyBox(-0.68f, 0.31f, -2.08f, -0.56f, 0.39f, -1.78f, 0xFF4A4F57.toInt())

        // 2. Tapered Jeep Hood (wider at cowl, narrower at 7-slot grille)
        addFrustum(
            frontX = 0.68f, backX = 0.82f,
            y0 = 0.52f, y1 = 1.12f,
            zFront = 2.04f, zBack = 0.82f,
            col = body, xf = ::xf
        )
        // Hood power bulge & cowl vent strip
        addBodyBox(-0.42f, 1.12f, 0.92f, 0.42f, 1.16f, 1.92f, body)
        addBodyBox(-0.76f, 1.11f, 0.72f, 0.76f, 1.15f, 0.84f, trim)
        // Overheat glow under hood if coolant is hot
        if (coolantC > 108.0) {
            addBodyBox(-0.55f, 0.50f, 1.25f, 0.55f, 0.54f, 1.95f, 0xFFFF3B30.toInt(), unlit = true)
        }

        // 3. Iconic 7-Slot Jeep Front Grille + Round Headlights
        addBodyBox(-0.69f, 0.55f, 2.03f, 0.69f, 1.10f, 2.08f, body)
        // 7 vertical dark recessed grille slots
        for (s in -3..3) {
            val sx = s * 0.105f
            addBodyBox(sx - 0.030f, 0.64f, 2.075f, sx + 0.030f, 1.03f, 2.095f, 0xFF0D0F12.toInt(), unlit = true)
        }
        // Round Headlights (octagonal bezels + glowing lenses)
        val hlCol = when {
            highBeamsOn -> 0xFFFFFFFF.toInt()
            headlightsOn -> 0xFFFFF2CC.toInt()
            else -> 0xFF8C97A4.toInt()
        }
        for (sx in floatArrayOf(-0.52f, 0.52f)) {
            addOctagonZ(sx, 0.89f, 2.088f, 0.115f, trim, unlit = false, xf = ::xf)
            addOctagonZ(sx, 0.89f, 2.096f, 0.092f, hlCol, unlit = headlightsOn || highBeamsOn, xf = ::xf)
            // Amber turn signals below headlights
            val isBlink = if (sx < 0) leftBlink else rightBlink
            val turnCol = if (isBlink) 0xFFFFB000.toInt() else 0xFF995A10.toInt()
            addOctagonZ(sx, 0.67f, 2.094f, 0.052f, turnCol, unlit = isBlink, xf = ::xf)
        }

        // 4. Front Bumper (matte black JK bumper with fog lights & tow hooks)
        addBodyBox(-0.92f, 0.40f, 2.06f, 0.92f, 0.58f, 2.27f, trim)
        addBodyBox(-0.32f, 0.57f, 2.12f, -0.22f, 0.64f, 2.22f, 0xFF3A3F48.toInt())
        addBodyBox(0.22f, 0.57f, 2.12f, 0.32f, 0.64f, 2.22f, 0xFF3A3F48.toInt())
        val fogCol = if (headlightsOn || highBeamsOn) 0xFFFFE7A3.toInt() else 0xFF555E69.toInt()
        addOctagonZ(-0.56f, 0.49f, 2.278f, 0.055f, fogCol, unlit = headlightsOn || highBeamsOn, xf = ::xf)
        addOctagonZ(0.56f, 0.49f, 2.278f, 0.055f, fogCol, unlit = headlightsOn || highBeamsOn, xf = ::xf)

        // 5. Headlight Volumetric Light Beams (when ON)
        if (headlightsOn || highBeamsOn) {
            val beamLen = if (highBeamsOn) 4.4f else 2.9f
            val beamSpread = if (highBeamsOn) 0.95f else 0.65f
            val beamAlpha = if (highBeamsOn) 88 else 55
            val beamCol = if (highBeamsOn) 0xFFEAF6FF.toInt() else 0xFFFFF1C1.toInt()
            for (sx in floatArrayOf(-0.52f, 0.52f)) {
                val p0 = xf(V3(sx - 0.08f, 0.84f, 2.10f))
                val p1 = xf(V3(sx + 0.08f, 0.84f, 2.10f))
                val p2 = V3(sx + beamSpread, 0.03f, 2.10f + beamLen)
                val p3 = V3(sx - beamSpread, 0.03f, 2.10f + beamLen)
                faces.add(Face(arrayOf(p0, p1, p2, p3), beamCol, unlit = true, alpha = beamAlpha))
            }
        }

        // 6. Trapezoidal Wrangler Fender Flares (4 corners)
        for (side in floatArrayOf(-1f, 1f)) {
            val xIn = side * 0.72f
            val xOut = side * 1.03f
            // Front fender flare (high-clearance flat-top JK style)
            addFenderFlare(xIn, xOut, zCenter = 1.42f, halfW = 0.50f, yTop = 0.96f, yBot = 0.56f, col = fender, xf = ::xf)
            // Rear fender flare
            addFenderFlare(xIn, xOut, zCenter = -1.35f, halfW = 0.48f, yTop = 0.98f, yBot = 0.56f, col = fender, xf = ::xf)
        }

        // 7. Interior Tub, Floor, Dashboard, Seats & Roll Bar (visible when doors open!)
        addBodyBox(-0.78f, 0.50f, -1.84f, 0.78f, 0.58f, 0.80f, interior)
        // Dashboard & steering wheel
        addBodyBox(-0.76f, 0.82f, 0.46f, 0.76f, 1.08f, 0.80f, 0xFF1F232A.toInt())
        addOctagonZ(-0.40f, 1.02f, 0.43f, 0.14f, 0xFF0E1014.toInt(), unlit = false, xf = ::xf)
        // Front seats
        for (sx in floatArrayOf(-0.40f, 0.40f)) {
            addBodyBox(sx - 0.21f, 0.60f, -0.05f, sx + 0.21f, 0.72f, 0.34f, seat)
            addBodyBox(sx - 0.20f, 0.72f, -0.08f, sx + 0.20f, 1.28f, 0.04f, seat)
        }
        // Rear bench seat
        addBodyBox(-0.68f, 0.62f, -1.05f, 0.68f, 0.74f, -0.62f, seat)
        addBodyBox(-0.68f, 0.74f, -1.12f, 0.68f, 1.24f, -0.98f, seat)
        // Sport Roll Bar hoops
        addBodyBox(-0.76f, 1.12f, -0.14f, -0.68f, 1.74f, -0.06f, trim)
        addBodyBox(0.68f, 1.12f, -0.14f, 0.76f, 1.74f, -0.06f, trim)
        addBodyBox(-0.76f, 1.68f, -0.14f, 0.76f, 1.75f, -0.06f, trim)

        // 8. Rear Quarter Panels (behind rear doors, Z = -1.86 to -0.92)
        addBodyBox(-0.85f, 0.52f, -1.86f, -0.76f, 1.14f, -0.92f, body)
        addBodyBox(0.76f, 0.52f, -1.86f, 0.85f, 1.14f, -0.92f, body)
        // Lower rocker sills under doors
        addBodyBox(-0.85f, 0.50f, -0.92f, -0.77f, 0.60f, 0.82f, body)
        addBodyBox(0.77f, 0.50f, -0.92f, 0.85f, 0.60f, 0.82f, body)
        // B-pillars between front & rear doors
        addBodyBox(-0.85f, 0.60f, -0.10f, -0.78f, 1.80f, -0.02f, trim)
        addBodyBox(0.78f, 0.60f, -0.10f, 0.85f, 1.80f, -0.02f, trim)

        // 9. Nearly Upright Windshield Frame + Glass
        addSlantedWindshield(
            xHalf = 0.82f, yBot = 1.12f, yTop = 1.81f, zBot = 0.82f, zTop = 0.54f,
            frameCol = body, glassCol = glass, xf = ::xf
        )

        // 10. Freedom Top Hardtop Roof + Rear Cargo Windows
        addBodyBox(-0.83f, 1.77f, -1.82f, 0.83f, 1.85f, 0.56f, roof)
        // Roof side rails over doors
        addBodyBox(-0.84f, 1.72f, -0.92f, -0.76f, 1.82f, 0.56f, roof)
        addBodyBox(0.76f, 1.72f, -0.92f, 0.84f, 1.82f, 0.56f, roof)
        // Rear cargo side hardtop walls + windows
        addBodyBox(-0.84f, 1.14f, -1.84f, -0.77f, 1.78f, -1.66f, roof)
        addBodyBox(-0.84f, 1.14f, -1.04f, -0.77f, 1.78f, -0.92f, roof)
        addBodyBox(-0.82f, 1.18f, -1.68f, -0.78f, 1.73f, -1.02f, glass)
        addBodyBox(0.77f, 1.14f, -1.84f, 0.84f, 1.78f, -1.66f, roof)
        addBodyBox(0.77f, 1.14f, -1.04f, 0.84f, 1.78f, -0.92f, roof)
        addBodyBox(0.78f, 1.18f, -1.68f, 0.82f, 1.73f, -1.02f, glass)

        // 11. Articulated Doors (FL, FR, RL, RR)
        buildDoor(hingeX = -0.85f, hingeZ = 0.78f, length = 0.82f, angle = animFL, isLeft = true, hasMirror = true, bodyCol = body, glassCol = glass, trimCol = trim, xf = ::xf)
        buildDoor(hingeX = 0.85f, hingeZ = 0.78f, length = 0.82f, angle = -animFR, isLeft = false, hasMirror = true, bodyCol = body, glassCol = glass, trimCol = trim, xf = ::xf)
        buildDoor(hingeX = -0.85f, hingeZ = -0.10f, length = 0.80f, angle = animRL, isLeft = true, hasMirror = false, bodyCol = body, glassCol = glass, trimCol = trim, xf = ::xf)
        buildDoor(hingeX = 0.85f, hingeZ = -0.10f, length = 0.80f, angle = -animRR, isLeft = false, hasMirror = false, bodyCol = body, glassCol = glass, trimCol = trim, xf = ::xf)

        // 12. Articulated Rear Swing-Gate + Mounted Full-Size Spare Tire
        buildTailgate(angle = -animGate, bodyCol = body, roofCol = roof, glassCol = glass, trimCol = trim, xf = ::xf)

        // 13. Rear Bumper & Rectangular JK Taillights (glow bright red when braking!)
        addBodyBox(-0.92f, 0.40f, -2.06f, 0.92f, 0.56f, -1.84f, trim)
        val tailCol = when {
            braking -> 0xFFFF2424.toInt()
            headlightsOn || highBeamsOn -> 0xFFCC1E1E.toInt()
            else -> 0xFF6E1616.toInt()
        }
        val tailUnlit = braking || headlightsOn || highBeamsOn
        addBodyBox(-0.88f, 0.62f, -1.91f, -0.78f, 0.90f, -1.82f, tailCol, unlit = tailUnlit)
        addBodyBox(0.78f, 0.62f, -1.91f, 0.88f, 0.90f, -1.82f, tailCol, unlit = tailUnlit)
        if (leftBlink) addBodyBox(-0.89f, 0.58f, -1.92f, -0.78f, 0.65f, -1.83f, 0xFFFFB000.toInt(), unlit = true)
        if (rightBlink) addBodyBox(0.78f, 0.58f, -1.92f, 0.89f, 0.65f, -1.83f, 0xFFFFB000.toInt(), unlit = true)

        // 14. 4 Spinning Off-Road Wheels (independent of body suspension pitch!)
        buildWheel(cx = -0.88f, cy = 0.41f, cz = 1.42f, r = 0.41f, w = 0.28f, steer = wheelSteer, spin = wheelSpin)
        buildWheel(cx = 0.88f, cy = 0.41f, cz = 1.42f, r = 0.41f, w = 0.28f, steer = wheelSteer, spin = wheelSpin)
        buildWheel(cx = -0.88f, cy = 0.41f, cz = -1.35f, r = 0.41f, w = 0.28f, steer = 0f, spin = wheelSpin)
        buildWheel(cx = 0.88f, cy = 0.41f, cz = -1.35f, r = 0.41f, w = 0.28f, steer = 0f, spin = wheelSpin)
    }

    // --- Generic Low-Poly SUV/Car Fallback for non-Jeep profiles ---
    private fun buildGenericSuv(bodyYOff: Float, nowNs: Long) {
        val body = bodyColor
        val trim = 0xFF1A1D22.toInt()
        val glass = 0xFF2A3E52.toInt()
        val braking = brakeOn || accelG < -0.08
        val hlCol = when {
            highBeamsOn -> 0xFFFFFFFF.toInt()
            headlightsOn -> 0xFFFFF2CC.toInt()
            else -> 0xFF8C97A4.toInt()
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
        // Headlights & taillights
        addBoxTransformed(-0.74f, 0.66f, 2.01f, -0.44f, 0.84f, 2.06f, hlCol, headlightsOn || highBeamsOn, ::xf)
        addBoxTransformed(0.44f, 0.66f, 2.01f, 0.74f, 0.84f, 2.06f, hlCol, headlightsOn || highBeamsOn, ::xf)
        val tailCol = if (braking) 0xFFFF2424.toInt() else if (headlightsOn) 0xFFCC1E1E.toInt() else 0xFF6E1616.toInt()
        addBoxTransformed(-0.76f, 0.68f, -1.99f, -0.44f, 0.86f, -1.94f, tailCol, braking || headlightsOn, ::xf)
        addBoxTransformed(0.44f, 0.68f, -1.99f, 0.76f, 0.86f, -1.94f, tailCol, braking || headlightsOn, ::xf)
        // Doors
        buildDoor(-0.85f, 0.82f, 0.85f, animFL, true, true, body, glass, trim, ::xf)
        buildDoor(0.85f, 0.82f, 0.85f, -animFR, false, true, body, glass, trim, ::xf)
        buildDoor(-0.85f, -0.06f, 0.80f, animRL, true, false, body, glass, trim, ::xf)
        buildDoor(0.85f, -0.06f, 0.80f, -animRR, false, false, body, glass, trim, ::xf)
        // Wheels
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
        // Lower solid door panel
        addBoxTransformed(x0, 0.60f, -length, x1, 1.14f, 0f, bodyCol, false) { p -> dxf(p.x, p.y, p.z) }
        // Upper window frame + glass
        addBoxTransformed(x0, 1.14f, -length, x1, 1.72f, -length + 0.06f, bodyCol, false) { p -> dxf(p.x, p.y, p.z) }
        addBoxTransformed(x0, 1.14f, -0.06f, x1, 1.72f, 0f, bodyCol, false) { p -> dxf(p.x, p.y, p.z) }
        addBoxTransformed(x0, 1.66f, -length, x1, 1.73f, 0f, bodyCol, false) { p -> dxf(p.x, p.y, p.z) }
        val gx = thick * 0.5f
        faces.add(Face(arrayOf(
            dxf(gx, 1.16f, -0.06f), dxf(gx, 1.16f, -length + 0.06f),
            dxf(gx, 1.66f, -length + 0.06f), dxf(gx, 1.66f, -0.06f)
        ), glassCol, alpha = 195))
        // Exterior door handle + exposed JK hinges
        val outX = if (isLeft) -0.025f else 0.025f
        addBoxTransformed(min(0f, outX), 1.00f, -length + 0.10f, max(0f, outX), 1.06f, -length + 0.24f, trimCol, false) { p -> dxf(p.x, p.y, p.z) }
        addBoxTransformed(min(0f, outX), 0.72f, -0.10f, max(0f, outX), 0.78f, -0.02f, trimCol, false) { p -> dxf(p.x, p.y, p.z) }
        addBoxTransformed(min(0f, outX), 1.02f, -0.10f, max(0f, outX), 1.08f, -0.02f, trimCol, false) { p -> dxf(p.x, p.y, p.z) }
        // Side mirror on front doors
        if (hasMirror) {
            val mx0 = if (isLeft) -0.22f else 0.04f
            val mx1 = if (isLeft) -0.04f else 0.22f
            addBoxTransformed(mx0, 1.16f, -0.20f, mx1, 1.32f, -0.08f, trimCol, false) { p -> dxf(p.x, p.y, p.z) }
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
        // Lower tailgate panel
        addBoxTransformed(-1.52f, 0.56f, -0.06f, 0f, 1.16f, 0f, bodyCol, false) { p -> txf(p.x, p.y, p.z) }
        // Rear hardtop lift-window frame + glass
        addBoxTransformed(-1.52f, 1.16f, -0.05f, 0f, 1.76f, 0f, roofCol, false) { p -> txf(p.x, p.y, p.z) }
        faces.add(Face(arrayOf(
            txf(-1.40f, 1.22f, -0.06f), txf(-0.12f, 1.22f, -0.06f),
            txf(-0.12f, 1.70f, -0.06f), txf(-1.40f, 1.70f, -0.06f)
        ), glassCol, alpha = 210))
        // Mounted full-size spare tire (swings with tailgate!)
        val spX = -0.76f; val spY = 1.00f; val spZ0 = -0.06f; val spZ1 = -0.34f
        val segs = 10; val r = 0.39f; val rimR = 0.21f
        val tireCol = 0xFF17191D.toInt(); val rimCol = 0xFF9AA3AE.toInt()
        for (i in 0 until segs) {
            val a0 = (i * 2 * PI / segs).toFloat()
            val a1 = ((i + 1) * 2 * PI / segs).toFloat()
            val c0 = cos(a0); val s0 = sin(a0); val c1 = cos(a1); val s1 = sin(a1)
            // Tread
            faces.add(Face(arrayOf(
                txf(spX + c0 * r, spY + s0 * r, spZ0),
                txf(spX + c1 * r, spY + s1 * r, spZ0),
                txf(spX + c1 * r, spY + s1 * r, spZ1),
                txf(spX + c0 * r, spY + s0 * r, spZ1)
            ), if ((i and 1) == 0) tireCol else 0xFF21242A.toInt()))
            // Outer face (tire + rim)
            faces.add(Face(arrayOf(
                txf(spX + c0 * rimR, spY + s0 * rimR, spZ1),
                txf(spX + c1 * rimR, spY + s1 * rimR, spZ1),
                txf(spX + c1 * r, spY + s1 * r, spZ1),
                txf(spX + c0 * r, spY + s0 * r, spZ1)
            ), tireCol))
            faces.add(Face(arrayOf(
                txf(spX, spY, spZ1 - 0.01f),
                txf(spX + c0 * rimR, spY + s0 * rimR, spZ1 - 0.01f),
                txf(spX + c1 * rimR, spY + s1 * rimR, spZ1 - 0.01f)
            ), if ((i and 1) == 0) rimCol else 0xFF6B737E.toInt()))
        }
        // Third brake light above spare tire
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
        val tireLight = 0xFF23262C.toInt()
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
            // Chunky tread segment
            faces.add(Face(arrayOf(
                wxf(innerX, y0 * r, z0 * r),
                wxf(outerX, y0 * r, z0 * r),
                wxf(outerX, y1 * r, z1 * r),
                wxf(innerX, y1 * r, z1 * r)
            ), if ((i and 1) == 0) tireDark else tireLight))
            // Outer tire sidewall
            faces.add(Face(arrayOf(
                wxf(outerX, y0 * rimR, z0 * rimR),
                wxf(outerX, y1 * rimR, z1 * rimR),
                wxf(outerX, y1 * r, z1 * r),
                wxf(outerX, y0 * r, z0 * r)
            ), tireDark))
            // 5-spoke Sahara alloy wheel look (alternating bright/dark wedges)
            faces.add(Face(arrayOf(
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
        faces.add(Face(arrayOf(p001, p101, p111, p011), col, unlit)) // Front (+Z)
        faces.add(Face(arrayOf(p100, p000, p010, p110), col, unlit)) // Back (-Z)
        faces.add(Face(arrayOf(p011, p111, p110, p010), col, unlit)) // Top (+Y)
        faces.add(Face(arrayOf(p000, p100, p101, p001), col, unlit)) // Bottom (-Y)
        faces.add(Face(arrayOf(p000, p001, p011, p010), col, unlit)) // Left (-X)
        faces.add(Face(arrayOf(p101, p100, p110, p111), col, unlit)) // Right (+X)
    }

    private fun addFrustum(
        frontX: Float, backX: Float, y0: Float, y1: Float, zFront: Float, zBack: Float,
        col: Int, xf: (V3) -> V3
    ) {
        val flb = xf(V3(-frontX, y0, zFront)); val frb = xf(V3(frontX, y0, zFront))
        val flt = xf(V3(-frontX, y1, zFront)); val frt = xf(V3(frontX, y1, zFront))
        val blb = xf(V3(-backX, y0, zBack));   val brb = xf(V3(backX, y0, zBack))
        val blt = xf(V3(-backX, y1, zBack));   val brt = xf(V3(backX, y1, zBack))
        faces.add(Face(arrayOf(flt, frt, brt, blt), col)) // Top hood
        faces.add(Face(arrayOf(blb, flb, flt, blt), col)) // Left
        faces.add(Face(arrayOf(frb, brb, brt, frt), col)) // Right
        faces.add(Face(arrayOf(flb, frb, frt, flt), col)) // Front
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
        faces.add(Face(arrayOf(topInB, topInF, topOutF, topOutB), col)) // Flat top
        faces.add(Face(arrayOf(topInF, botInF, botOutF, topOutF), col)) // Front slope
        faces.add(Face(arrayOf(botInB, topInB, topOutB, botOutB), col)) // Rear slope
    }

    private fun addSlantedWindshield(
        xHalf: Float, yBot: Float, yTop: Float, zBot: Float, zTop: Float,
        frameCol: Int, glassCol: Int, xf: (V3) -> V3
    ) {
        // Outer windshield frame
        val bl = xf(V3(-xHalf, yBot, zBot)); val br = xf(V3(xHalf, yBot, zBot))
        val tr = xf(V3(xHalf, yTop, zTop));  val tl = xf(V3(-xHalf, yTop, zTop))
        faces.add(Face(arrayOf(bl, br, tr, tl), frameCol))
        // Inset glass pane slightly forward
        val gx = xHalf - 0.09f
        val gbl = xf(V3(-gx, yBot + 0.08f, zBot + 0.015f))
        val gbr = xf(V3(gx, yBot + 0.08f, zBot + 0.015f))
        val gtr = xf(V3(gx, yTop - 0.07f, zTop + 0.015f))
        val gtl = xf(V3(-gx, yTop - 0.07f, zTop + 0.015f))
        faces.add(Face(arrayOf(gbl, gbr, gtr, gtl), glassCol, alpha = 215))
    }

    private fun addOctagonZ(cx: Float, cy: Float, cz: Float, r: Float, col: Int, unlit: Boolean, xf: (V3) -> V3) {
        val pts = Array(8) { i ->
            val a = (i * PI / 4.0).toFloat()
            xf(V3(cx + cos(a) * r, cy + sin(a) * r, cz))
        }
        faces.add(Face(pts, col, unlit))
    }

    private fun shadeColor(color: Int, factor: Float): Int {
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
