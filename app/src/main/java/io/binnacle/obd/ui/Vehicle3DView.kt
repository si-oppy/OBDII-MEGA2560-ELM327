package io.binnacle.obd.ui

import android.content.Context
import android.graphics.*
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import kotlin.math.*

/**
 * Transparent OpenGL ES 3.0 pixel-art 3D vehicle view driven by live OBD2/CAN/GPS telemetry.
 * Hosts a transparent TextureView (`isOpaque = false`) rendering the articulated 2015 Jeep Wrangler JK Sahara
 * through a 2-pass cel-shading + 1px silhouette/crease shader, topped by a lightweight native-res HUD overlay.
 */
class Vehicle3DView(ctx: Context) : FrameLayout(ctx) {

    enum class ModelType { JEEP_JK, GENERIC_SUV }

    // --- Live telemetry & state inputs ---
    @Volatile var modelType: ModelType = ModelType.JEEP_JK
    @Volatile var bodyColor: Int = 0 // 0 = Original Sahara Blue (#345D82)
    @Volatile var imperial: Boolean = true
    @Volatile var tireDiameterIn: Double = 32.1

    @Volatile var speedKph: Double = 0.0
    @Volatile var rpm: Double = 0.0
    @Volatile var throttlePct: Double = 0.0
    @Volatile var accelG: Double = 0.0
    @Volatile var coolantC: Double = 85.0
    @Volatile var gearText: String = "–"
    @Volatile var steerTarget: Float = 0f // -1..+1 -> ±32° front wheels & steering wheel
    @Volatile var wiperMode: Int = 0      // 0=off, 1=low, 2=high

    @Volatile var headlightsOn: Boolean = false
    @Volatile var highBeamsOn: Boolean = false
    @Volatile var brakeOn: Boolean = false
    @Volatile var hazardsOn: Boolean = false
    @Volatile var blinkLeftOn: Boolean = false
    @Volatile var blinkRightOn: Boolean = false
    @Volatile var reverseOn: Boolean = false

    @Volatile var doorFLOpen: Boolean = false
    @Volatile var doorFROpen: Boolean = false
    @Volatile var doorRLOpen: Boolean = false
    @Volatile var doorRROpen: Boolean = false
    @Volatile var tailgateOpen: Boolean = false

    @Volatile var autoOrbit: Boolean = false

    // --- Camera state (0..8 continuous turntable index; 0=Front, 1=FL 3/4, 2=Left, 4=Rear, 6=Right) ---
    @Volatile var camYaw: Float = 1.0f
    @Volatile var camPitch: Float = 0.21f
    @Volatile private var targetAngle: Float? = null
    @Volatile private var targetPitch: Float? = null

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastTapTs = 0L

    private val mesh: JeepMesh by lazy { JeepMesh.loadFromAssets(context) }
    private val textureView = TextureView(ctx).apply { isOpaque = false }
    private val hudView = HudOverlayView(ctx)
    private var renderThread: GLRenderThread? = null
    @Volatile private var animActive = true

    init {
        setBackgroundColor(Color.TRANSPARENT)
        addView(textureView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        addView(hudView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                stopRenderThread()
                renderThread = GLRenderThread(surface, width, height).also { it.start() }
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                renderThread?.updateSize(width, height)
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                stopRenderThread()
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
    }

    /** Sets turntable preset by angle index (0=Front, 1=FL 3/4, 2=Left, 4=Rear, 6=Right, 7=FR 3/4). */
    fun setCameraPreset(angleIndex: Float, pitch: Float = 0.21f) {
        autoOrbit = false
        targetAngle = ((angleIndex % 8f) + 8f) % 8f
        targetPitch = pitch.coerceIn(0.03f, 0.62f)
    }

    fun startAnim() {
        animActive = true
        renderThread?.setPaused(false)
        hudView.postInvalidate()
    }

    fun stopAnim() {
        animActive = false
        renderThread?.setPaused(true)
    }

    fun refreshHud() {
        hudView.postInvalidate()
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
                lastTouchY = ev.y
                autoOrbit = false
                targetAngle = null
                targetPitch = null
                val now = System.currentTimeMillis()
                if (now - lastTapTs < 280) setCameraPreset(1.0f, 0.21f)
                lastTapTs = now
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - lastTouchX
                val dy = ev.y - lastTouchY
                lastTouchX = ev.x
                lastTouchY = ev.y
                camYaw = ((camYaw + dx / (width.coerceAtLeast(1) * 0.14f)) % 8f + 8f) % 8f
                camPitch = (camPitch + dy / (height.coerceAtLeast(1) * 0.85f)).coerceIn(0.03f, 0.62f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun stopRenderThread() {
        renderThread?.let {
            it.shutdown()
            runCatching { it.join(900) }
        }
        renderThread = null
    }

    private fun stepCamera(dt: Float) {
        if (autoOrbit) {
            camYaw = (camYaw + dt * 1.15f) % 8f
            return
        }
        targetAngle?.let { ta ->
            var diff = ta - camYaw
            if (diff > 4f) diff -= 8f
            if (diff < -4f) diff += 8f
            camYaw = ((camYaw + diff * min(1f, dt * 10f)) % 8f + 8f) % 8f
            if (abs(diff) < 0.015f) {
                camYaw = ta
                targetAngle = null
            }
        }
        targetPitch?.let { tp ->
            val diff = tp - camPitch
            camPitch += diff * min(1f, dt * 10f)
            if (abs(diff) < 0.008f) {
                camPitch = tp
                targetPitch = null
            }
        }
    }

    private inner class GLRenderThread(
        private val surfaceTexture: SurfaceTexture,
        initW: Int,
        initH: Int,
    ) : Thread("JeepGLThread") {

        @Volatile private var running = true
        @Volatile private var paused = !animActive
        @Volatile private var pendingW = initW
        @Volatile private var pendingH = initH
        @Volatile private var sizeDirty = true

        private val lock = Object()

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        fun updateSize(w: Int, h: Int) {
            pendingW = w.coerceAtLeast(1)
            pendingH = h.coerceAtLeast(1)
            sizeDirty = true
        }

        fun setPaused(p: Boolean) {
            synchronized(lock) {
                paused = p
                lock.notifyAll()
            }
        }

        fun shutdown() {
            synchronized(lock) {
                running = false
                lock.notifyAll()
            }
        }

        override fun run() {
            if (!initEgl()) return
            val renderer = JeepGlRenderer(mesh)
            renderer.initGl()

            var lastNs = System.nanoTime()
            var hudTick = 0f

            while (running) {
                synchronized(lock) {
                    while (running && paused) {
                        runCatching { lock.wait(250) }
                        lastNs = System.nanoTime()
                    }
                }
                if (!running) break

                if (sizeDirty) {
                    sizeDirty = false
                    renderer.resize(pendingW, pendingH)
                }

                val nowNs = System.nanoTime()
                val dt = ((nowNs - lastNs) / 1e9f).coerceIn(0.001f, 0.05f)
                lastNs = nowNs

                stepCamera(dt)
                val telemetry = JeepGlRenderer.Telemetry(
                    bodyColor = bodyColor,
                    speedKph = speedKph,
                    rpm = rpm,
                    accelG = accelG,
                    coolantC = coolantC,
                    tireDiameterIn = tireDiameterIn,
                    steerTarget = steerTarget,
                    wiperMode = wiperMode,
                    headlightsOn = headlightsOn,
                    highBeamsOn = highBeamsOn,
                    brakeOn = brakeOn,
                    hazardsOn = hazardsOn,
                    blinkLeftOn = blinkLeftOn,
                    blinkRightOn = blinkRightOn,
                    reverseOn = reverseOn,
                    doorFLOpen = doorFLOpen,
                    doorFROpen = doorFROpen,
                    tailgateOpen = tailgateOpen,
                    camYawIndex = camYaw,
                    camPitchRad = camPitch,
                )

                renderer.stepAndDraw(dt, telemetry)
                EGL14.eglSwapBuffers(eglDisplay, eglSurface)

                hudTick += dt
                if (hudTick >= 0.12f) {
                    hudTick = 0f
                    hudView.postInvalidate()
                }
            }

            renderer.releaseGl()
            destroyEgl()
        }

        private fun initEgl(): Boolean {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay === EGL14.EGL_NO_DISPLAY) return false
            val vers = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, vers, 0, vers, 1)) return false

            val cfgAttrs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numCfg = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, cfgAttrs, 0, configs, 0, 1, numCfg, 0) || numCfg[0] <= 0) {
                return false
            }
            val cfg = configs[0] ?: return false

            val ctxAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, cfg, EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)
            if (eglContext === EGL14.EGL_NO_CONTEXT) return false

            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, cfg, surfaceTexture, intArrayOf(EGL14.EGL_NONE), 0)
            if (eglSurface === EGL14.EGL_NO_SURFACE) return false

            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return false
            EGL14.eglSwapInterval(eglDisplay, 1)
            return true
        }

        private fun destroyEgl() {
            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface !== EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext !== EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    /** Lightweight transparent overlay drawing only the telemetry pill, hint line, and rounded frame border. */
    private inner class HudOverlayView(ctx: Context) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val hudBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB80E1116.toInt() }
        private val hudText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = C.TEXT; textSize = 12f * d; typeface = Typeface.DEFAULT_BOLD
        }
        private val hudDim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.DIM; textSize = 10f * d }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1f * d; color = C.LINE
        }
        private val frameRect = RectF()
        private val pillRect = RectF()

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return

            val spd = if (imperial) "${(speedKph * 0.621371).roundToInt()} mph" else "${speedKph.roundToInt()} km/h"
            val r = "${rpm.roundToInt()} rpm"
            val cool = if (imperial) "${(coolantC * 9 / 5 + 32).roundToInt()}°F" else "${coolantC.roundToInt()}°C"
            val gStr = "%+.2fg".format(accelG)

            val pad = 8 * d
            val pillH = 26 * d
            pillRect.set(pad, pad, w - pad, pad + pillH)
            c.drawRoundRect(pillRect, 8 * d, 8 * d, hudBg)

            val y = pad + 17 * d
            hudText.textAlign = Paint.Align.LEFT
            hudText.color = C.ACCENT
            c.drawText("$spd  ·  $r  ·  G:$gearText", pad + 10 * d, y, hudText)

            hudText.textAlign = Paint.Align.RIGHT
            hudText.color = if (coolantC > 108.0) C.BAD else C.TEXT
            c.drawText("$cool  ·  $gStr", w - pad - 10 * d, y, hudText)

            hudDim.textAlign = Paint.Align.LEFT
            c.drawText("Drag to orbit 360° · Double-tap to reset", pad + 4 * d, h - 8 * d, hudDim)

            frameRect.set(0.5f * d, 0.5f * d, w - 0.5f * d, h - 0.5f * d)
            c.drawRoundRect(frameRect, 14 * d, 14 * d, borderPaint)
        }
    }
}
