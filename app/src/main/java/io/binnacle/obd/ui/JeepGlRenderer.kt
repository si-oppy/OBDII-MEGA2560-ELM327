package io.binnacle.obd.ui

import android.graphics.Color
import android.opengl.GLES30
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.*
import kotlin.random.Random

/**
 * OpenGL ES 3.0 two-pass pixel-art 3D renderer for the articulated 2015 Jeep Wrangler JK Sahara.
 * Pass 1 renders the 3D articulated mesh into a low-res offscreen FBO (color + view normal/partId + depth)
 * with 3-band quantized cel-shading, translucent tinted glass, dynamic light emissives, and pixel particles.
 * Pass 2 composites crisp 1-texel silhouette/crease outlines and outputs premultiplied alpha for a
 * 100% transparent TextureView background.
 */
class JeepGlRenderer(private val mesh: JeepMesh) {

    data class Telemetry(
        val bodyColor: Int = 0,
        val speedKph: Double = 0.0,
        val rpm: Double = 0.0,
        val accelG: Double = 0.0,
        val coolantC: Double = 85.0,
        val tireDiameterIn: Double = 32.1,
        val steerTarget: Float = 0f,
        val wiperMode: Int = 0, // 0=off, 1=low, 2=high
        val headlightsOn: Boolean = false,
        val highBeamsOn: Boolean = false,
        val brakeOn: Boolean = false,
        val hazardsOn: Boolean = false,
        val blinkLeftOn: Boolean = false,
        val blinkRightOn: Boolean = false,
        val reverseOn: Boolean = false,
        val doorFLOpen: Boolean = false,
        val doorFROpen: Boolean = false,
        val tailgateOpen: Boolean = false,
        val camYawIndex: Float = 1.0f, // 0=Front, 1=FL3/4, 2=Left, 4=Rear, 6=Right, 7=FR3/4
        val camPitchRad: Float = 0.34f,
    )

    private class PartGpu(
        val part: JeepMesh.PartData,
        val vboId: Int,
    )

    private class Particle(
        var x: Float, var y: Float, var z: Float,
        var vx: Float, var vy: Float, var vz: Float,
        var size: Float, var life: Float, var maxLife: Float,
        var r: Float, var g: Float, var b: Float, var a: Float,
    )

    private val gpuParts = ArrayList<PartGpu>(mesh.parts.size)
    private var geomProg = 0
    private var fxProg = 0
    private var postProg = 0
    private var quadVbo = 0
    private var fxVbo = 0
    private var fxBuffer: FloatBuffer = allocFloatBuf(4096 * 7)

    // Offscreen low-res pixel-art FBO
    private var fboId = 0
    private var colorTex = 0
    private var edgeTex = 0
    private var depthTex = 0
    private var fboW = 0
    private var fboH = 0
    private var viewW = 1
    private var viewH = 1

    // Smooth articulated animation state
    private var animDoorFL = 0f
    private var animDoorFR = 0f
    private var animTailgate = 0f
    private var animRearGlass = 0f
    private var animSteer = 0f
    private var wheelSpinRad = 0f
    private var wiperPhase = 0f
    private var wiperAngleDeg = 0f
    private var pitchRad = 0f
    private var rollRad = 0f
    private var roadTime = 0f
    private var clockSec = 0f

    private val particles = ArrayList<Particle>(140)
    private var dustAccum = 0f
    private var debrisAccum = 0f
    private var exhaustAccum = 0f

    // Reusable 4x4 matrices
    private val projM = FloatArray(16)
    private val viewM = FloatArray(16)
    private val vpM = FloatArray(16)
    private val sprungM = FloatArray(16)
    private val partM = FloatArray(16)
    private val modelM = FloatArray(16)
    private val mvpM = FloatArray(16)
    private val mvM = FloatArray(16)
    private val tmpM = FloatArray(16)

    private val wsNormal = floatArrayOf(0f, 0.4671f, 0.8842f)
    private val swAxis = floatArrayOf(0f, sin(Math.toRadians(22.0)).toFloat(), -cos(Math.toRadians(22.0)).toFloat())

    // Uniform locations (geometry shader)
    private var uGeomMvp = 0
    private var uGeomModel = 0
    private var uGeomMv = 0
    private var uGeomPartId = 0
    private var uGeomUseCustomCol = 0
    private var uGeomBodyCol = 0
    private var uGeomHeadlights = 0
    private var uGeomHighBeams = 0
    private var uGeomBrake = 0
    private var uGeomBlinkL = 0
    private var uGeomBlinkR = 0
    private var uGeomReverse = 0
    private var uGeomOverheat = 0
    private var uGeomGlassAlpha = 0

    // Uniform locations (fx shader)
    private var uFxVp = 0

    // Uniform locations (post-process outline + transparent blit shader)
    private var uPostColor = 0
    private var uPostEdge = 0
    private var uPostDepth = 0
    private var uPostTexSize = 0

    fun initGl() {
        geomProg = buildProgram(GEOM_VS, GEOM_FS)
        fxProg = buildProgram(FX_VS, FX_FS)
        postProg = buildProgram(POST_VS, POST_FS)

        uGeomMvp = GLES30.glGetUniformLocation(geomProg, "uMvp")
        uGeomModel = GLES30.glGetUniformLocation(geomProg, "uModel")
        uGeomMv = GLES30.glGetUniformLocation(geomProg, "uMv")
        uGeomPartId = GLES30.glGetUniformLocation(geomProg, "uPartId")
        uGeomUseCustomCol = GLES30.glGetUniformLocation(geomProg, "uUseCustomColor")
        uGeomBodyCol = GLES30.glGetUniformLocation(geomProg, "uBodyColor")
        uGeomHeadlights = GLES30.glGetUniformLocation(geomProg, "uHeadlights")
        uGeomHighBeams = GLES30.glGetUniformLocation(geomProg, "uHighBeams")
        uGeomBrake = GLES30.glGetUniformLocation(geomProg, "uBrake")
        uGeomBlinkL = GLES30.glGetUniformLocation(geomProg, "uBlinkL")
        uGeomBlinkR = GLES30.glGetUniformLocation(geomProg, "uBlinkR")
        uGeomReverse = GLES30.glGetUniformLocation(geomProg, "uReverse")
        uGeomOverheat = GLES30.glGetUniformLocation(geomProg, "uOverheat")
        uGeomGlassAlpha = GLES30.glGetUniformLocation(geomProg, "uGlassAlpha")

        uFxVp = GLES30.glGetUniformLocation(fxProg, "uVp")

        uPostColor = GLES30.glGetUniformLocation(postProg, "uColorTex")
        uPostEdge = GLES30.glGetUniformLocation(postProg, "uEdgeTex")
        uPostDepth = GLES30.glGetUniformLocation(postProg, "uDepthTex")
        uPostTexSize = GLES30.glGetUniformLocation(postProg, "uTexSize")

        // Upload mesh parts to static VBOs
        gpuParts.clear()
        val vbos = IntArray(mesh.parts.size)
        GLES30.glGenBuffers(vbos.size, vbos, 0)
        mesh.parts.forEachIndexed { i, p ->
            val buf = allocFloatBuf(p.vertices.size)
            buf.put(p.vertices).position(0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbos[i])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, p.vertices.size * 4, buf, GLES30.GL_STATIC_DRAW)
            gpuParts += PartGpu(p, vbos[i])
        }

        // Fullscreen quad VBO
        val qv = floatArrayOf(
            -1f, -1f, 0f, 0f,
            +1f, -1f, 1f, 0f,
            +1f, +1f, 1f, 1f,
            -1f, -1f, 0f, 0f,
            +1f, +1f, 1f, 1f,
            -1f, +1f, 0f, 1f,
        )
        val tmp = IntArray(2)
        GLES30.glGenBuffers(2, tmp, 0)
        quadVbo = tmp[0]
        fxVbo = tmp[1]
        val qBuf = allocFloatBuf(qv.size).apply { put(qv); position(0) }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, qv.size * 4, qBuf, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun resize(w: Int, h: Int) {
        viewW = w.coerceAtLeast(1)
        viewH = h.coerceAtLeast(1)
        val targetH = (viewH / 2.6f).roundToInt().coerceIn(180, 250)
        val targetW = (targetH * (viewW.toFloat() / viewH)).roundToInt().coerceIn(180, 480)
        if (targetW == fboW && targetH == fboH && fboId != 0) return
        rebuildFbo(targetW, targetH)
    }

    private fun rebuildFbo(w: Int, h: Int) {
        deleteFbo()
        fboW = w
        fboH = h
        val fbos = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        fboId = fbos[0]
        val tex = IntArray(3)
        GLES30.glGenTextures(3, tex, 0)
        colorTex = tex[0]
        edgeTex = tex[1]
        depthTex = tex[2]

        fun setupColorTex(id: Int) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }
        setupColorTex(colorTex)
        setupColorTex(edgeTex)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, w, h, 0, GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, colorTex, 0)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT1, GLES30.GL_TEXTURE_2D, edgeTex, 0)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, depthTex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun deleteFbo() {
        if (fboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
            fboId = 0
        }
        val ts = intArrayOf(colorTex, edgeTex, depthTex).filter { it != 0 }.toIntArray()
        if (ts.isNotEmpty()) GLES30.glDeleteTextures(ts.size, ts, 0)
        colorTex = 0; edgeTex = 0; depthTex = 0
    }

    fun releaseGl() {
        deleteFbo()
        val vbos = gpuParts.map { it.vboId }.toIntArray()
        if (vbos.isNotEmpty()) GLES30.glDeleteBuffers(vbos.size, vbos, 0)
        gpuParts.clear()
        if (quadVbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(quadVbo), 0)
        if (fxVbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(fxVbo), 0)
        quadVbo = 0; fxVbo = 0
        if (geomProg != 0) GLES30.glDeleteProgram(geomProg)
        if (fxProg != 0) GLES30.glDeleteProgram(fxProg)
        if (postProg != 0) GLES30.glDeleteProgram(postProg)
        geomProg = 0; fxProg = 0; postProg = 0
    }

    fun stepAndDraw(dt: Float, t: Telemetry) {
        if (fboId == 0 || fboW <= 0 || fboH <= 0) return
        stepSimulation(dt, t)

        // Orthographic projection matching blueprint preview renderer
        val orthoHalfH = 1.38f
        val aspect = fboW.toFloat() / fboH
        val halfW = orthoHalfH * aspect
        Matrix.orthoM(projM, 0, -halfW, halfW, -orthoHalfH, orthoHalfH, -10f, 10f)

        // Camera view matrix: yaw=0 => Front (+Z), yaw=1 => FL 3/4 (-X, +Z), etc.
        val yawDeg = -t.camYawIndex * 45f
        val pitchDeg = Math.toDegrees(t.camPitchRad.toDouble()).toFloat()
        Matrix.setIdentityM(viewM, 0)
        Matrix.rotateM(viewM, 0, pitchDeg, 1f, 0f, 0f)
        Matrix.rotateM(viewM, 0, yawDeg, 0f, 1f, 0f)
        Matrix.translateM(viewM, 0, 0f, -0.88f, 0f)
        Matrix.multiplyMM(vpM, 0, projM, 0, viewM, 0)

        // Sprung body matrix (accel squat/brake dive, cornering roll, road/idle vibration)
        val mps = (t.speedKph / 3.6).toFloat().coerceAtLeast(0f)
        val vibY = when {
            mps > 0.7f -> sin(roadTime * 18f) * 0.012f * (mps / 14f).coerceIn(0.3f, 1.25f)
            t.rpm > 350.0 -> sin(clockSec * 36f) * 0.004f
            else -> 0f
        }
        Matrix.setIdentityM(sprungM, 0)
        Matrix.translateM(sprungM, 0, 0f, 0.72f + vibY, 0f)
        Matrix.rotateM(sprungM, 0, Math.toDegrees(pitchRad.toDouble()).toFloat(), 1f, 0f, 0f)
        Matrix.rotateM(sprungM, 0, Math.toDegrees(rollRad.toDouble()).toFloat(), 0f, 0f, 1f)
        Matrix.translateM(sprungM, 0, 0f, -0.72f, 0f)

        // --- PASS 1: Render 3D scene into low-res pixel FBO ---
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glViewport(0, 0, fboW, fboH)
        GLES30.glDrawBuffers(2, intArrayOf(GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_COLOR_ATTACHMENT1), 0)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glCullFace(GLES30.GL_BACK)

        // Upload shared geometry uniforms
        GLES30.glUseProgram(geomProg)
        val useCustom = if (t.bodyColor != 0) 1f else 0f
        GLES30.glUniform1f(uGeomUseCustomCol, useCustom)
        if (t.bodyColor != 0) {
            GLES30.glUniform3f(
                uGeomBodyCol,
                Color.red(t.bodyColor) / 255f,
                Color.green(t.bodyColor) / 255f,
                Color.blue(t.bodyColor) / 255f
            )
        }
        val blinkPhase = ((clockSec / 0.38f).toInt() and 1) == 0
        val braking = t.brakeOn || t.accelG < -0.08
        val overheatPulse = if (t.coolantC > 108.0) (0.5f + 0.5f * sin(clockSec * 7f)) else 0f
        GLES30.glUniform1f(uGeomHeadlights, if (t.headlightsOn || t.highBeamsOn) 1f else 0f)
        GLES30.glUniform1f(uGeomHighBeams, if (t.highBeamsOn) 1f else 0f)
        GLES30.glUniform1f(uGeomBrake, if (braking) 1f else 0f)
        GLES30.glUniform1f(uGeomBlinkL, if (blinkPhase && (t.blinkLeftOn || t.hazardsOn)) 1f else 0f)
        GLES30.glUniform1f(uGeomBlinkR, if (blinkPhase && (t.blinkRightOn || t.hazardsOn)) 1f else 0f)
        GLES30.glUniform1f(uGeomReverse, if (t.reverseOn) 1f else 0f)
        GLES30.glUniform1f(uGeomOverheat, overheatPulse)
        GLES30.glUniform1f(uGeomGlassAlpha, 0.42f)

        // Ground shadow & headlight beams BEFORE opaque? No, draw FX after opaque & glass?
        // Actually draw ground shadow & ground headlight beams AFTER opaque (with depth test ON, depthMask OFF)
        // so vehicle tires & body cleanly occlude beams behind them!

        // 1A. Opaque Jeep parts (writing color + edgeTex + depth)
        for (gp in gpuParts) {
            if (!gp.part.isGlass && gp.part.vertexCount > 0) drawPart(gp)
        }

        // 1B. Translucent FX (ground contact shadow, headlight beams, dust/debris/exhaust particles)
        // Write ONLY to colorTex (leave edgeTex & depth untouched so particles don't get hard black vehicle outlines)
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_COLOR_ATTACHMENT0), 0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        drawFxGeometry(t)

        // 1C. Translucent tinted window glass (double-sided, writes colorTex only)
        GLES30.glUseProgram(geomProg)
        for (gp in gpuParts) {
            if (gp.part.isGlass && gp.part.vertexCount > 0) drawPart(gp)
        }

        // --- PASS 2: 1-texel pixel-art outline & transparent premultiplied blit ---
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        GLES30.glUseProgram(postProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, colorTex)
        GLES30.glUniform1i(uPostColor, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, edgeTex)
        GLES30.glUniform1i(uPostEdge, 1)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTex)
        GLES30.glUniform1i(uPostDepth, 2)

        GLES30.glUniform2f(uPostTexSize, fboW.toFloat(), fboH.toFloat())

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glDepthMask(true)
    }

    private fun drawPart(gp: PartGpu) {
        val p = gp.part
        val isWheel = p.name.startsWith("wheel_")
        Matrix.setIdentityM(partM, 0)
        Matrix.translateM(partM, 0, p.pivotX, p.pivotY, p.pivotZ)

        when (p.name) {
            "door_fl", "door_fl_glass" -> Matrix.rotateM(partM, 0, animDoorFL * 65f, 0f, 1f, 0f)
            "door_fr", "door_fr_glass" -> Matrix.rotateM(partM, 0, -animDoorFR * 65f, 0f, 1f, 0f)
            "tailgate" -> Matrix.rotateM(partM, 0, -animTailgate * 75f, 0f, 1f, 0f)
            "rear_glass", "rear_glass_pane" -> Matrix.rotateM(partM, 0, animRearGlass * 82f, 1f, 0f, 0f)
            "wheel_fl", "wheel_fr" -> {
                Matrix.rotateM(partM, 0, Math.toDegrees(animSteer.toDouble()).toFloat(), 0f, 1f, 0f)
                Matrix.rotateM(partM, 0, Math.toDegrees(wheelSpinRad.toDouble()).toFloat(), 1f, 0f, 0f)
            }
            "wheel_rl", "wheel_rr" -> {
                Matrix.rotateM(partM, 0, Math.toDegrees(wheelSpinRad.toDouble()).toFloat(), 1f, 0f, 0f)
            }
            "wiper_l", "wiper_r" -> {
                Matrix.rotateM(partM, 0, wiperAngleDeg, wsNormal[0], wsNormal[1], wsNormal[2])
            }
            "steering_wheel" -> {
                val swDeg = Math.toDegrees((animSteer * 4.5f).toDouble()).toFloat()
                Matrix.rotateM(partM, 0, swDeg, swAxis[0], swAxis[1], swAxis[2])
            }
        }

        if (isWheel) {
            System.arraycopy(partM, 0, modelM, 0, 16)
        } else {
            Matrix.multiplyMM(modelM, 0, sprungM, 0, partM, 0)
        }
        Matrix.multiplyMM(mvM, 0, viewM, 0, modelM, 0)
        Matrix.multiplyMM(mvpM, 0, vpM, 0, modelM, 0)

        GLES30.glUniformMatrix4fv(uGeomMvp, 1, false, mvpM, 0)
        GLES30.glUniformMatrix4fv(uGeomModel, 1, false, modelM, 0)
        GLES30.glUniformMatrix4fv(uGeomMv, 1, false, mvM, 0)
        GLES30.glUniform1f(uGeomPartId, p.partId / 255f)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gp.vboId)
        val stride = JeepMesh.BYTES_PER_VERTEX
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, stride, 24)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 36)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, p.vertexCount)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glDisableVertexAttribArray(3)
    }

    private fun drawFxGeometry(t: Telemetry) {
        fxBuffer.clear()
        var vertCount = 0

        fun pushVert(x: Float, y: Float, z: Float, r: Float, g: Float, b: Float, a: Float) {
            if (fxBuffer.remaining() < 7) return
            fxBuffer.put(x).put(y).put(z).put(r).put(g).put(b).put(a)
            vertCount++
        }

        fun pushQuad(
            x0: Float, y0: Float, z0: Float,
            x1: Float, y1: Float, z1: Float,
            x2: Float, y2: Float, z2: Float,
            x3: Float, y3: Float, z3: Float,
            r: Float, g: Float, b: Float, a: Float
        ) {
            pushVert(x0, y0, z0, r, g, b, a)
            pushVert(x1, y1, z1, r, g, b, a)
            pushVert(x2, y2, z2, r, g, b, a)
            pushVert(x0, y0, z0, r, g, b, a)
            pushVert(x2, y2, z2, r, g, b, a)
            pushVert(x3, y3, z3, r, g, b, a)
        }

        // 1. Subtle ground contact shadow oval directly under chassis (y = 0.008)
        val segs = 14
        val rx = 0.96f
        val rz = 1.88f
        for (i in 0 until segs) {
            val a0 = (2.0 * Math.PI * i / segs).toFloat()
            val a1 = (2.0 * Math.PI * (i + 1) / segs).toFloat()
            pushVert(0f, 0.008f, 0.0f, 0.04f, 0.05f, 0.07f, 0.34f)
            pushVert(rx * cos(a0), 0.008f, rz * sin(a0), 0.04f, 0.05f, 0.07f, 0.0f)
            pushVert(rx * cos(a1), 0.008f, rz * sin(a1), 0.04f, 0.05f, 0.07f, 0.0f)
        }

        // 2. Headlight ground beams projected forward along +Z
        if (t.headlightsOn || t.highBeamsOn) {
            val len = if (t.highBeamsOn) 3.5f else 2.1f
            val spread = if (t.highBeamsOn) 0.90f else 0.54f
            val alpha = if (t.highBeamsOn) 0.30f else 0.22f
            val r = if (t.highBeamsOn) 0.92f else 1.0f
            val g = if (t.highBeamsOn) 0.97f else 0.94f
            val b = if (t.highBeamsOn) 1.0f else 0.72f
            for (hx in floatArrayOf(-0.42f, +0.42f)) {
                pushVert(hx - 0.08f, 0.014f, 1.70f, r, g, b, alpha)
                pushVert(hx + 0.08f, 0.014f, 1.70f, r, g, b, alpha)
                pushVert(hx + spread, 0.014f, 1.70f + len, r, g, b, 0.0f)

                pushVert(hx - 0.08f, 0.014f, 1.70f, r, g, b, alpha)
                pushVert(hx + spread, 0.014f, 1.70f + len, r, g, b, 0.0f)
                pushVert(hx - spread, 0.014f, 1.70f + len, r, g, b, 0.0f)
            }
        }

        // 3. 3D pixel-art particles (dust clouds, gravel debris, tailpipe exhaust)
        for (p in particles) {
            val s = p.size * 0.5f
            val x0 = p.x - s; val x1 = p.x + s
            val y0 = p.y - s; val y1 = p.y + s
            val z0 = p.z - s; val z1 = p.z + s
            val a = p.a * (1f - (p.life / p.maxLife).coerceIn(0f, 1f))
            // Top, front, left, right faces
            pushQuad(x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, p.r, p.g, p.b, a)
            pushQuad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, p.r * 0.9f, p.g * 0.9f, p.b * 0.9f, a)
            pushQuad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, p.r * 0.85f, p.g * 0.85f, p.b * 0.85f, a)
            pushQuad(x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, p.r * 0.85f, p.g * 0.85f, p.b * 0.85f, a)
            pushQuad(x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, p.r * 0.80f, p.g * 0.80f, p.b * 0.80f, a)
        }

        if (vertCount == 0) return
        fxBuffer.flip()
        GLES30.glUseProgram(fxProg)
        GLES30.glUniformMatrix4fv(uFxVp, 1, false, vpM, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, fxVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertCount * 7 * 4, fxBuffer, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 28, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, 28, 12)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, vertCount)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun stepSimulation(dt: Float, t: Telemetry) {
        clockSec += dt
        val k = 1f - exp(-10f * dt)

        // Articulated doors & rear hatch
        animDoorFL += ((if (t.doorFLOpen) 1f else 0f) - animDoorFL) * k
        animDoorFR += ((if (t.doorFROpen) 1f else 0f) - animDoorFR) * k
        val gateTarget = if (t.tailgateOpen) 1f else 0f
        animTailgate += (gateTarget - animTailgate) * k
        animRearGlass += (gateTarget - animRearGlass) * k

        // Front wheel & steering wheel angle (±32 degrees)
        val maxSteerRad = Math.toRadians(32.0).toFloat()
        val targetSteer = t.steerTarget.coerceIn(-1f, 1f) * maxSteerRad
        animSteer += (targetSteer - animSteer) * (1f - exp(-12f * dt))

        // Speed-accurate wheel spin
        val mps = (t.speedKph / 3.6).toFloat().coerceAtLeast(0f)
        val tireRadiusM = (t.tireDiameterIn * 0.0254 * 0.5).toFloat().coerceAtLeast(0.25f)
        val dirSign = if (t.reverseOn) -1f else 1f
        wheelSpinRad = (wheelSpinRad + dirSign * (mps / tireRadiusM) * dt) % (2f * PI.toFloat())
        roadTime += mps * dt

        // Suspension pitch & roll
        val targetPitch = (-t.accelG.toFloat() * 0.08f).coerceIn(-0.045f, 0.045f)
        val speedFactor = (mps / 12f).coerceIn(0f, 1f)
        val targetRoll = (t.steerTarget.coerceIn(-1f, 1f) * speedFactor * 0.045f).coerceIn(-0.045f, 0.045f)
        pitchRad += (targetPitch - pitchRad) * (1f - exp(-8f * dt))
        rollRad += (targetRoll - rollRad) * (1f - exp(-8f * dt))

        // Dual windshield wipers (0=park at 0°, 1=low ~1.8 rad/s, 2=high ~3.4 rad/s)
        if (t.wiperMode > 0) {
            val rate = if (t.wiperMode >= 2) 4.4f else 2.4f
            wiperPhase = (wiperPhase + rate * dt) % (2f * PI.toFloat())
            val sweep = 0.5f - 0.5f * cos(wiperPhase)
            wiperAngleDeg = sweep * 82f
        } else {
            wiperAngleDeg += (0f - wiperAngleDeg) * k
            if (wiperAngleDeg < 0.2f) wiperPhase = 0f
        }

        // Update particles
        val it = particles.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.life += dt
            if (p.life >= p.maxLife) {
                it.remove()
            } else {
                p.x += p.vx * dt
                p.y += p.vy * dt
                p.z += p.vz * dt
                p.vy -= 0.6f * dt * (if (p.a > 0.85f) 4.5f else -0.25f)
                if (p.y < p.size * 0.4f) {
                    p.y = p.size * 0.4f
                    p.vy = abs(p.vy) * 0.25f
                }
            }
        }

        // Spawn dust & gravel behind rear tires when driving
        if (mps > 1.2f && particles.size < 120) {
            val rate = (mps * 2.2f).coerceIn(3f, 26f)
            dustAccum += rate * dt
            while (dustAccum >= 1f) {
                dustAccum -= 1f
                val side = if (Random.nextBoolean()) -0.74f else 0.74f
                particles += Particle(
                    x = side + (Random.nextFloat() - 0.5f) * 0.20f,
                    y = 0.11f + Random.nextFloat() * 0.08f,
                    z = -1.42f,
                    vx = (Random.nextFloat() - 0.5f) * 0.35f,
                    vy = 0.22f + Random.nextFloat() * 0.28f,
                    vz = -mps * 0.35f - 0.6f,
                    size = 0.11f + Random.nextFloat() * 0.11f,
                    life = 0f,
                    maxLife = 0.45f + Random.nextFloat() * 0.35f,
                    r = 0.76f, g = 0.67f, b = 0.52f, a = 0.58f
                )
            }
            debrisAccum += (rate * 0.45f) * dt
            while (debrisAccum >= 1f) {
                debrisAccum -= 1f
                val side = if (Random.nextBoolean()) -0.74f else 0.74f
                particles += Particle(
                    x = side + (Random.nextFloat() - 0.5f) * 0.16f,
                    y = 0.07f,
                    z = -1.36f,
                    vx = (Random.nextFloat() - 0.5f) * 0.55f,
                    vy = 0.75f + Random.nextFloat() * 0.65f,
                    vz = -mps * 0.45f - 0.8f,
                    size = 0.052f,
                    life = 0f,
                    maxLife = 0.38f + Random.nextFloat() * 0.22f,
                    r = 0.32f, g = 0.30f, b = 0.28f, a = 0.92f
                )
            }
        }

        // Spawn tailpipe exhaust puffs when engine is running
        if (t.rpm > 350.0 && particles.size < 125) {
            val exRate = (3.5f + (t.rpm.toFloat() / 1500f)).coerceIn(3f, 9f)
            exhaustAccum += exRate * dt
            while (exhaustAccum >= 1f) {
                exhaustAccum -= 1f
                particles += Particle(
                    x = -0.48f + (Random.nextFloat() - 0.5f) * 0.04f,
                    y = 0.31f,
                    z = -1.75f,
                    vx = (Random.nextFloat() - 0.5f) * 0.18f,
                    vy = 0.14f + Random.nextFloat() * 0.12f,
                    vz = -0.65f - mps * 0.25f,
                    size = 0.09f + Random.nextFloat() * 0.07f,
                    life = 0f,
                    maxLife = 0.55f + Random.nextFloat() * 0.25f,
                    r = 0.78f, g = 0.82f, b = 0.86f, a = 0.46f
                )
            }
        }
    }

    companion object {
        private fun allocFloatBuf(cap: Int): FloatBuffer =
            ByteBuffer.allocateDirect(cap * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        private fun compileShader(type: Int, src: String): Int {
            val id = GLES30.glCreateShader(type)
            GLES30.glShaderSource(id, src)
            GLES30.glCompileShader(id)
            val status = IntArray(1)
            GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES30.glGetShaderInfoLog(id)
                GLES30.glDeleteShader(id)
                throw IllegalStateException("Shader compile failed: $log")
            }
            return id
        }

        private fun buildProgram(vsSrc: String, fsSrc: String): Int {
            val vs = compileShader(GLES30.GL_VERTEX_SHADER, vsSrc)
            val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fsSrc)
            val prog = GLES30.glCreateProgram()
            GLES30.glAttachShader(prog, vs)
            GLES30.glAttachShader(prog, fs)
            GLES30.glLinkProgram(prog)
            val status = IntArray(1)
            GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
            GLES30.glDeleteShader(vs)
            GLES30.glDeleteShader(fs)
            if (status[0] == 0) {
                val log = GLES30.glGetProgramInfoLog(prog)
                GLES30.glDeleteProgram(prog)
                throw IllegalStateException("Program link failed: $log")
            }
            return prog
        }

        private const val GEOM_VS = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;
layout(location = 3) in float aMatId;

uniform mat4 uMvp;
uniform mat4 uModel;
uniform mat4 uMv;

out vec3 vWorldNormal;
out vec3 vViewNormal;
out vec3 vColor;
out float vMatId;

void main() {
    gl_Position = uMvp * vec4(aPos, 1.0);
    vWorldNormal = normalize(mat3(uModel) * aNormal);
    vViewNormal = normalize(mat3(uMv) * aNormal);
    vColor = aColor;
    vMatId = aMatId;
}
"""

        private const val GEOM_FS = """#version 300 es
precision highp float;

in vec3 vWorldNormal;
in vec3 vViewNormal;
in vec3 vColor;
in float vMatId;

uniform float uPartId;
uniform float uUseCustomColor;
uniform vec3 uBodyColor;
uniform float uHeadlights;
uniform float uHighBeams;
uniform float uBrake;
uniform float uBlinkL;
uniform float uBlinkR;
uniform float uReverse;
uniform float uOverheat;
uniform float uGlassAlpha;

layout(location = 0) out vec4 outColor;
layout(location = 1) out vec4 outEdge;

void main() {
    vec3 nw = normalize(vWorldNormal);
    vec3 ldir = normalize(vec3(-0.40, 0.80, 0.44));
    float ndotl = dot(nw, ldir);
    float band = (ndotl > 0.62) ? 1.28 : ((ndotl > 0.24) ? 1.06 : ((ndotl > -0.15) ? 0.84 : 0.62));
    if (nw.y < -0.5) band = 0.56;

    vec3 baseCol = vColor;
    int mid = int(vMatId + 0.5);
    if (mid == 0 && uUseCustomColor > 0.5) {
        float lum = dot(baseCol, vec3(0.299, 0.587, 0.114));
        float ratio = clamp(lum / 0.258, 0.72, 1.12);
        baseCol = uBodyColor * ratio;
    }

    vec3 col = baseCol * band;
    float alpha = 1.0;

    if (mid == 2 && uHeadlights > 0.5) {
        col = (uHighBeams > 0.5) ? vec3(1.0, 0.98, 0.88) : vec3(1.0, 0.94, 0.72);
    } else if (mid == 10 && uHeadlights > 0.5) {
        col = vec3(1.0, 0.93, 0.72);
    } else if (mid == 3 && uBlinkL > 0.5) {
        col = vec3(1.0, 0.72, 0.05);
    } else if (mid == 4 && uBlinkR > 0.5) {
        col = vec3(1.0, 0.72, 0.05);
    } else if (mid == 5 && (uBrake > 0.5 || uBlinkL > 0.5)) {
        col = (uBrake > 0.5) ? vec3(1.0, 0.16, 0.14) : vec3(1.0, 0.62, 0.08);
    } else if (mid == 6 && (uBrake > 0.5 || uBlinkR > 0.5)) {
        col = (uBrake > 0.5) ? vec3(1.0, 0.16, 0.14) : vec3(1.0, 0.62, 0.08);
    } else if (mid == 7 && uBrake > 0.5) {
        col = vec3(1.0, 0.18, 0.15);
    } else if (mid == 8 && uReverse > 0.5) {
        col = vec3(1.0, 1.0, 0.98);
    } else if (mid == 11 && uOverheat > 0.01) {
        col = mix(col, vec3(1.0, 0.22, 0.16), uOverheat * 0.75);
    } else if (mid == 9) {
        alpha = uGlassAlpha;
    }

    outColor = vec4(clamp(col, 0.0, 1.0), alpha);
    outEdge = vec4(normalize(vViewNormal) * 0.5 + 0.5, uPartId);
}
"""

        private const val FX_VS = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec4 aColor;

uniform mat4 uVp;
out vec4 vColor;

void main() {
    gl_Position = uVp * vec4(aPos, 1.0);
    vColor = aColor;
}
"""

        private const val FX_FS = """#version 300 es
precision mediump float;
in vec4 vColor;
layout(location = 0) out vec4 outColor;

void main() {
    outColor = vColor;
}
"""

        private const val POST_VS = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
out vec2 vUv;

void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vUv = aUv;
}
"""

        private const val POST_FS = """#version 300 es
precision highp float;

in vec2 vUv;
uniform sampler2D uColorTex;
uniform sampler2D uEdgeTex;
uniform sampler2D uDepthTex;
uniform vec2 uTexSize;

out vec4 fragColor;

void main() {
    ivec2 sz = ivec2(uTexSize + 0.5);
    ivec2 tc = clamp(ivec2(vUv * uTexSize), ivec2(0), sz - 1);

    vec4 c = texelFetch(uColorTex, tc, 0);
    vec4 e = texelFetch(uEdgeTex, tc, 0);
    float d = texelFetch(uDepthTex, tc, 0).r;
    float pid = e.a;

    vec3 rgb = c.rgb;
    float a = c.a;

    if (pid > 0.002) {
        vec3 n = e.rgb * 2.0 - 1.0;
        bool crease = false;

        // Asymmetric right + down check keeps internal creases crisp 1-texel wide
        ivec2 nR = clamp(tc + ivec2(1, 0), ivec2(0), sz - 1);
        vec4 eR = texelFetch(uEdgeTex, nR, 0);
        float dR = texelFetch(uDepthTex, nR, 0).r;
        if (eR.a > 0.002) {
            vec3 nr = eR.rgb * 2.0 - 1.0;
            if (abs(pid - eR.a) > 0.002 || (dR - d) > 0.010 || dot(n, nr) < 0.35) crease = true;
        }

        ivec2 nD = clamp(tc + ivec2(0, -1), ivec2(0), sz - 1);
        vec4 eD = texelFetch(uEdgeTex, nD, 0);
        float dD = texelFetch(uDepthTex, nD, 0).r;
        if (eD.a > 0.002) {
            vec3 nd = eD.rgb * 2.0 - 1.0;
            if (abs(pid - eD.a) > 0.002 || (dD - d) > 0.010 || dot(n, nd) < 0.35) crease = true;
        }

        if (crease) rgb = rgb * 0.275 + vec3(0.041, 0.059, 0.086);
        a = 1.0;
    } else {
        // Outer 1-texel pixel-art silhouette around solid Jeep pixels
        float hit = 0.0;
        hit += step(0.002, texelFetch(uEdgeTex, clamp(tc + ivec2( 1,  0), ivec2(0), sz - 1), 0).a);
        hit += step(0.002, texelFetch(uEdgeTex, clamp(tc + ivec2(-1,  0), ivec2(0), sz - 1), 0).a);
        hit += step(0.002, texelFetch(uEdgeTex, clamp(tc + ivec2( 0,  1), ivec2(0), sz - 1), 0).a);
        hit += step(0.002, texelFetch(uEdgeTex, clamp(tc + ivec2( 0, -1), ivec2(0), sz - 1), 0).a);
        if (hit > 0.5) {
            rgb = vec3(0.094, 0.122, 0.161);
            a = 1.0;
        }
    }

    // Premultiplied alpha for clean transparent TextureView compositing (zero dark halo)
    fragColor = vec4(rgb * a, a);
}
"""
    }
}
