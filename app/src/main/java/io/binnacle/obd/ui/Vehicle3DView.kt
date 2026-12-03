package io.binnacle.obd.ui

import android.content.Context
import android.graphics.*
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import kotlin.math.*

/**
 * Pixel-art 2015 Jeep Wrangler JK Sahara view driven live by OBD-II / CAN / GPS telemetry
 * via [JeepSpriteEngine] and [JeepSpriteRenderer], with a telemetry HUD on top.
 */
class Vehicle3DView(ctx: Context) : FrameLayout(ctx) {

    enum class ModelType { JEEP_JK, GENERIC_SUV }

    // --- Live telemetry & switch inputs ---
    @Volatile var modelType: ModelType = ModelType.JEEP_JK
    @Volatile var bodyColor: Int = 0 // 0 = Original Sahara Blue (#35557C)
    @Volatile var imperial: Boolean = true
    @Volatile var tireDiameterIn: Double = 32.1

    @Volatile var speedKph: Double = 0.0
    @Volatile var rpm: Double = 0.0
    @Volatile var throttlePct: Double = 0.0
    @Volatile var accelG: Double = 0.0
    @Volatile var coolantC: Double = 85.0
    @Volatile var engineLoadPct: Double = 0.0
    @Volatile var fuelPct: Double = -1.0
    @Volatile var batteryV: Double = -1.0
    @Volatile var milActive: Boolean = false
    @Volatile var fourLoActive: Boolean = false
    @Volatile var gearText: String = "–"
    @Volatile var steerTarget: Float = 0f // -1..+1 (< -0.22 = LEFT, > +0.22 = RIGHT)
    @Volatile var wiperMode: Int = 0      // 0=off, 1=low, 2=high

    @Volatile var headlightsOn: Boolean = false
    @Volatile var highBeamsOn: Boolean = false
    @Volatile var fogLightsOn: Boolean = false
    @Volatile var brakeOn: Boolean = false
    @Volatile var hazardsOn: Boolean = false
    @Volatile var blinkLeftOn: Boolean = false
    @Volatile var blinkRightOn: Boolean = false
    @Volatile var reverseOn: Boolean = false

    @Volatile var doorFLOpen: Boolean = false
    @Volatile var doorFROpen: Boolean = false
    @Volatile var tailgateOpen: Boolean = false
    @Volatile var rearGlassOpen: Boolean = false
    @Volatile var hoodOpen: Boolean = false

    private val spriteRenderer = JeepSpriteRenderer(ctx)
    private val spriteEngine = JeepSpriteEngine(spriteRenderer.manifest)

    @Volatile private var lastResolved: ResolvedSpriteFrame? = null
    @Volatile private var animActive = true

    private val spriteView = SpriteCanvasView(ctx)
    private val hudView = HudOverlayView(ctx)

    init {
        setBackgroundColor(Color.TRANSPARENT)
        addView(spriteView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        addView(hudView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun startAnim() {
        animActive = true
        spriteView.resumeLoop()
        hudView.postInvalidate()
    }

    fun stopAnim() {
        animActive = false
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
        spriteRenderer.release()
        super.onDetachedFromWindow()
    }

    private fun snapshotState(): VehicleVisualState = VehicleVisualState(
        speedKph = speedKph,
        rpm = rpm,
        throttlePct = throttlePct,
        accelG = accelG,
        coolantC = coolantC,
        engineLoadPct = engineLoadPct,
        fuelPct = fuelPct,
        batteryV = batteryV,
        milActive = milActive,
        fourLoActive = fourLoActive,
        tireDiameterIn = tireDiameterIn,
        gearText = gearText,
        steerTarget = steerTarget,
        wiperMode = wiperMode,
        headlightsOn = headlightsOn,
        highBeamsOn = highBeamsOn,
        fogLightsOn = fogLightsOn,
        brakeOn = brakeOn,
        hazardsOn = hazardsOn,
        blinkLeftOn = blinkLeftOn,
        blinkRightOn = blinkRightOn,
        reverseOn = reverseOn,
        doorFLOpen = doorFLOpen,
        doorFROpen = doorFROpen,
        tailgateOpen = tailgateOpen,
        rearGlassOpen = rearGlassOpen,
        hoodOpen = hoodOpen,
        bodyColor = bodyColor,
    )

    private inner class SpriteCanvasView(ctx: Context) : View(ctx) {
        private var lastNs = System.nanoTime()
        private var hudAccum = 0f

        fun resumeLoop() {
            lastNs = System.nanoTime()
            postInvalidateOnAnimation()
        }

        override fun onDraw(c: Canvas) {
            val nowNs = System.nanoTime()
            val dt = ((nowNs - lastNs) / 1e9).coerceIn(0.001, 0.05)
            lastNs = nowNs

            val state = snapshotState()
            val resolved = spriteEngine.step(dt, state)
            lastResolved = resolved
            spriteRenderer.draw(c, width, height, resolved, state.bodyColor)

            hudAccum += dt.toFloat()
            if (hudAccum >= 0.12f) {
                hudAccum = 0f
                hudView.postInvalidate()
            }

            if (animActive && isAttachedToWindow) {
                postInvalidateOnAnimation()
            }
        }
    }

    /** Lightweight transparent overlay drawing the telemetry pill, live mode badge, and drag hint. */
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


            lastResolved?.let { res ->
                val parts = ArrayList<String>(6)
                parts += res.motionMode.name
                if (res.steerState != SteerState.CENTER) {
                    val deg = abs((steerTarget * 28f).roundToInt()).coerceAtLeast(1)
                    parts += if (res.steerState == SteerState.LEFT) "L$deg°" else "R$deg°"
                }
                if (res.doorCombo != DoorCombo.CLOSED) parts += res.doorCombo.slug.uppercase()
                if (hoodOpen) parts += "HOOD"
                if (rearGlassOpen) parts += "GLASS"
                if (fourLoActive) parts += "4LO"
                if (coolantC >= 105.0) parts += "HOT"
                if (milActive) parts += "MIL"
                if (fuelPct in 0.0..15.0) parts += "LOW FUEL"
                val engineOn = res.motionMode != MotionMode.OFF
                if (batteryV > 0.0 && batteryV < (if (engineOn) 12.6 else 11.8)) parts += "LOW BATT"
                hudDim.textAlign = Paint.Align.RIGHT
                c.drawText(parts.joinToString(" · "), w - pad - 4 * d, h - 8 * d, hudDim)
            }

            frameRect.set(0.5f * d, 0.5f * d, w - 0.5f * d, h - 0.5f * d)
            c.drawRoundRect(frameRect, 14 * d, 14 * d, borderPaint)
        }
    }
}
