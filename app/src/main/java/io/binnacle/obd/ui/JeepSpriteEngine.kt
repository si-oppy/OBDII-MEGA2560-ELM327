package io.binnacle.obd.ui

import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/** Complete snapshot of live vehicle telemetry & switches used to drive sprite animation. */
data class VehicleVisualState(
    val speedKph: Double = 0.0,
    val rpm: Double = 0.0,
    val throttlePct: Double = 0.0,
    val accelG: Double = 0.0,
    val coolantC: Double = 85.0,
    val tireDiameterIn: Double = 32.1,
    val gearText: String = "–",
    val steerTarget: Float = 0f, // -1..+1 (< -0.22 = LEFT turn, > +0.22 = RIGHT turn)
    val wiperMode: Int = 0,      // 0=OFF, 1=LOW, 2=HIGH
    val headlightsOn: Boolean = false,
    val highBeamsOn: Boolean = false,
    val fogLightsOn: Boolean = false,
    val brakeOn: Boolean = false,
    val hazardsOn: Boolean = false,
    val blinkLeftOn: Boolean = false,
    val blinkRightOn: Boolean = false,
    val reverseOn: Boolean = false,
    val doorFLOpen: Boolean = false,
    val doorFROpen: Boolean = false,
    val tailgateOpen: Boolean = false,
    val rearGlassOpen: Boolean = false,
    val hoodOpen: Boolean = false,
    val bodyColor: Int = 0,      // 0 = Original Sahara Blue (#35557C)
)

enum class MotionMode(val slug: String, val baseSlug: String) {
    OFF("off", "off"),
    IDLE("idle", "idle"),
    DRIVE("drive", "drive"),
    REVERSE("reverse", "drive"),
    BRAKING("braking", "drive"),
}

enum class SteerState(val slug: String) {
    LEFT("left"),
    CENTER("center"),
    RIGHT("right"),
}

enum class DoorCombo(val bitmask: Int, val slug: String) {
    CLOSED(0, "closed"),
    DRIVER(1, "door_driver"),
    PASSENGER(2, "door_passenger"),
    FRONT_BOTH(3, "doors_front_both"),
    TAILGATE(4, "door_tailgate"),
    DRIVER_TAILGATE(5, "doors_driver_tailgate"),
    PASSENGER_TAILGATE(6, "doors_passenger_tailgate"),
    ALL(7, "doors_all");

    companion object {
        fun fromFlags(driverOpen: Boolean, passengerOpen: Boolean, tailgateOpen: Boolean): DoorCombo {
            val mask = (if (driverOpen) 1 else 0) or
                (if (passengerOpen) 2 else 0) or
                (if (tailgateOpen) 4 else 0)
            return entries.first { it.bitmask == mask }
        }
    }
}

enum class OverlayKind {
    DOOR_DRIVER_OPEN,
    DOOR_PASSENGER_OPEN,
    TAILGATE_OPEN,
    REAR_GLASS_OPEN,
    HOOD_OPEN,
    WIPERS,
    HEADLIGHTS_LOW,
    HEADLIGHTS_HIGH,
    FOG_LIGHTS,
    BRAKE_LIGHTS,
    REVERSE_LIGHTS,
    BLINK_LEFT,
    BLINK_RIGHT,
}

data class OverlaySpec(
    val kind: OverlayKind,
    val key: String,
    val phase: Int,
    val assetPath: String?,
)

data class ResolvedSpriteFrame(
    val motionMode: MotionMode,
    val steerState: SteerState,
    val doorCombo: DoorCombo,
    val animPhase: Int,
    val bodyBobY: Float,
    val wiperPhase: Int,
    val wiperAngleNorm: Float,
    val blinkPulseOn: Boolean,
    val autoBrakeActive: Boolean,
    val baseAssetPath: String,
    val doorComboMatchedBase: Boolean,
    val overlays: List<OverlaySpec>,
)

data class ProjectedPoint(
    val sx: Float,
    val sy: Float,
    val depth: Float,
    val scale: Float,
)

/** Parsed sprite asset catalog built by tools/sync_sprites_to_android.py. */
class JeepSpriteManifest(
    val tileWidth: Int = 256,
    val tileHeight: Int = 192,
    val cols: Int = 8,
    val rows: Int = 8,
    val angles: Int = 64,
    val fovYDeg: Double = 21.5,
    val camDist: Double = 8.35,
    val pitchDeg: Double = 4.8,
    val centerY: Double = 0.86,
    val groundY: Int = 168,
    val base: Map<String, String> = emptyMap(),
    val doors: Map<String, String> = emptyMap(),
    val braking: Map<String, String> = emptyMap(),
    val lightOverlays: Map<String, String> = emptyMap(),
    val wiperOverlays: Map<String, String> = emptyMap(),
    val doorOverlays: Map<String, String> = emptyMap(),
) {
    data class BaseMatch(val assetPath: String, val doorMatched: Boolean)

    fun resolveBaseAtlas(
        doorCombo: DoorCombo,
        motion: MotionMode,
        steer: SteerState,
        phase: Int,
    ): BaseMatch {
        val ftag = "f${(phase.coerceIn(0, 3) + 1).toString().padStart(2, '0')}"

        // 1. Exact rendered door-combo base atlas (when available in assets/jeep_sprites/doors/)
        if (doorCombo != DoorCombo.CLOSED) {
            val dCandidates = listOf(
                "${doorCombo.slug}/${motion.slug}_${steer.slug}_$ftag",
                "${doorCombo.slug}/${motion.baseSlug}_${steer.slug}_$ftag",
                "${doorCombo.slug}/${motion.baseSlug}_center_$ftag",
                "${doorCombo.slug}_${motion.baseSlug}_${steer.slug}_$ftag",
                "${doorCombo.slug}_${motion.baseSlug}_center_$ftag",
                "${doorCombo.slug}_off_center_f01",
            )
            for (k in dCandidates) {
                doors[k]?.let { return BaseMatch(it, doorMatched = true) }
            }
        }

        // 2. Dedicated braking base pose atlas (squat nose + brake discs/calipers) if present
        if (motion == MotionMode.BRAKING) {
            val bCandidates = listOf(
                "braking_${steer.slug}_$ftag",
                "braking_center_$ftag",
                "braking_${steer.slug}_f01",
            )
            for (k in bCandidates) {
                braking[k]?.let { return BaseMatch(it, doorMatched = doorCombo == DoorCombo.CLOSED) }
            }
        }

        // 3. Approved bundled 27-atlas base matrix (off / idle / drive x left / center / right)
        val motionKey = motion.baseSlug
        val exactKey = "${motionKey}_${steer.slug}_$ftag"
        base[exactKey]?.let { return BaseMatch(it, doorMatched = doorCombo == DoorCombo.CLOSED) }

        val centerKey = "${motionKey}_center_$ftag"
        base[centerKey]?.let { return BaseMatch(it, doorMatched = doorCombo == DoorCombo.CLOSED) }

        val fallbackOff = base["off_${steer.slug}_f01"] ?: base["off_center_f01"] ?: "jeep_sprites/base/off_center_f01.png"
        return BaseMatch(fallbackOff, doorMatched = doorCombo == DoorCombo.CLOSED)
    }

    fun resolveLightOverlay(key: String): String? = lightOverlays[key]

    fun resolveWiperOverlay(phase: Int): String? {
        val p = phase.coerceIn(0, 3) + 1
        return wiperOverlays["wiper_f0$p"] ?: wiperOverlays["wiper_f$p"]
    }

    fun resolveDoorOverlay(key: String): String? = doorOverlays[key]

    companion object {
        private fun jsonToMap(obj: JSONObject?): Map<String, String> {
            if (obj == null) return emptyMap()
            val out = LinkedHashMap<String, String>(obj.length())
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                out[k] = obj.getString(k)
            }
            return out
        }

        fun parse(jsonText: String): JeepSpriteManifest {
            val root = JSONObject(jsonText)
            val cam = root.optJSONObject("camera")
            val ov = root.optJSONObject("overlays")
            return JeepSpriteManifest(
                tileWidth = root.optInt("tileWidth", 256),
                tileHeight = root.optInt("tileHeight", 192),
                cols = root.optInt("cols", 8),
                rows = root.optInt("rows", 8),
                angles = root.optInt("angles", 64),
                fovYDeg = cam?.optDouble("fovYDeg", 21.5) ?: 21.5,
                camDist = cam?.optDouble("camDist", 8.35) ?: 8.35,
                pitchDeg = cam?.optDouble("pitchDeg", 4.8) ?: 4.8,
                centerY = cam?.optDouble("centerY", 0.86) ?: 0.86,
                groundY = cam?.optInt("groundY", 168) ?: 168,
                base = jsonToMap(root.optJSONObject("base")),
                doors = jsonToMap(root.optJSONObject("doors")),
                braking = jsonToMap(root.optJSONObject("braking")),
                lightOverlays = jsonToMap(ov?.optJSONObject("lights")),
                wiperOverlays = jsonToMap(ov?.optJSONObject("wipers")),
                doorOverlays = jsonToMap(ov?.optJSONObject("doors")),
            )
        }
    }
}

/**
 * Pure telemetry-to-sprite frame & overlay state machine.
 * Keeps all physics/clock calculations allocation-free and independent of Android Views.
 */
class JeepSpriteEngine(var manifest: JeepSpriteManifest = JeepSpriteManifest()) {
    private var idleAccum = 0.0
    private var driveAccum = 0.0
    private var wiperAccum = 0.0
    private var wiperAngleNorm = 0f // 0..1..0 continuous sweep
    private var wiperDir = 1
    private var blinkClock = 0.0
    private var prevAnyBlink = false
    private var latchedSteer = SteerState.CENTER

    fun resetClocks() {
        idleAccum = 0.0
        driveAccum = 0.0
        wiperAccum = 0.0
        wiperAngleNorm = 0f
        wiperDir = 1
        blinkClock = 0.0
        prevAnyBlink = false
        latchedSteer = SteerState.CENTER
    }

    fun step(dtSec: Double, state: VehicleVisualState): ResolvedSpriteFrame {
        val dt = dtSec.coerceIn(0.0, 0.25)

        // 1. Steering state with clean hysteresis (prevents GPS heading flicker near +/-0.22)
        latchedSteer = when (latchedSteer) {
            SteerState.LEFT -> if (state.steerTarget > -0.14f) SteerState.CENTER else SteerState.LEFT
            SteerState.RIGHT -> if (state.steerTarget < 0.14f) SteerState.CENTER else SteerState.RIGHT
            SteerState.CENTER -> when {
                state.steerTarget <= -0.22f -> SteerState.LEFT
                state.steerTarget >= 0.22f -> SteerState.RIGHT
                else -> SteerState.CENTER
            }
        }
        // Re-check direct jump L<->R if huge steer flip occurred within 1 tick
        if (state.steerTarget <= -0.22f) latchedSteer = SteerState.LEFT
        if (state.steerTarget >= 0.22f) latchedSteer = SteerState.RIGHT

        // 2. Operational motion mode (matches live speed, RPM, reverse gear, brake & accel-G)
        val isReverse = state.reverseOn || state.gearText.equals("R", ignoreCase = true)
        val autoBrakeActive = state.speedKph > 3.0 && state.accelG < -0.14
        val brakingNow = state.brakeOn || autoBrakeActive
        val motionMode = when {
            state.speedKph >= 1.5 && isReverse -> MotionMode.REVERSE
            state.speedKph >= 1.5 && brakingNow -> MotionMode.BRAKING
            state.speedKph >= 1.5 -> MotionMode.DRIVE
            state.rpm >= 250.0 -> MotionMode.IDLE
            else -> MotionMode.OFF
        }

        // 3. Telemetry-synced frame clock (OFF=0, IDLE=RPM-scaled exhaust, DRIVE=tire-speed wheel spin)
        val animPhase = when (motionMode) {
            MotionMode.OFF -> 0
            MotionMode.IDLE -> {
                val idleFps = (7.0 + max(0.0, state.rpm - 650.0) / 300.0).coerceIn(6.0, 18.0)
                idleAccum += dt * idleFps
                idleAccum.toInt() and 3
            }
            MotionMode.DRIVE, MotionMode.BRAKING, MotionMode.REVERSE -> {
                val tireD = state.tireDiameterIn.coerceIn(24.0, 44.0)
                val circM = PI * tireD * 0.0254
                val wheelRps = (state.speedKph / 3.6) / circM
                // 5-spoke wheel repeats 5x/rev x 4 phases = 20 frames/rev
                val driveFps = (wheelRps * 20.0).coerceIn(4.0, 32.0)
                driveAccum += dt * driveFps
                val rawPhase = driveAccum.toInt() and 3
                if (motionMode == MotionMode.REVERSE) (3 - rawPhase) else rawPhase
            }
        }

        // Exact sprung-body bob matching render_jeep_v4_animations.py IDLE_PHASES & DRIVE_PHASES
        val bodyBobY = when (motionMode) {
            MotionMode.OFF -> 0f
            MotionMode.IDLE -> IDLE_BOB_Y[animPhase]
            MotionMode.DRIVE, MotionMode.BRAKING, MotionMode.REVERSE -> DRIVE_BOB_Y[animPhase]
        }

        // 4. Blinker / Hazard 1.5 Hz flash clock (instant ON when switch flipped)
        val anyBlink = state.hazardsOn || state.blinkLeftOn || state.blinkRightOn
        if (anyBlink && !prevAnyBlink) {
            blinkClock = 0.0
        }
        prevAnyBlink = anyBlink
        val blinkPulseOn = if (anyBlink) {
            blinkClock = (blinkClock + dt) % BLINK_PERIOD_SEC
            blinkClock < (BLINK_PERIOD_SEC * 0.5)
        } else {
            blinkClock = 0.0
            false
        }

        // 5. Windshield wiper sweep clock (0=off/park, 1=low 1.1Hz sweep, 2=high 2.2Hz sweep)
        if (state.wiperMode > 0) {
            val sweepRate = if (state.wiperMode >= 2) 4.4 else 2.2 // full up+down phases per sec
            wiperAngleNorm += (wiperDir * dt * sweepRate).toFloat()
            if (wiperAngleNorm >= 1f) {
                wiperAngleNorm = 1f
                wiperDir = -1
            } else if (wiperAngleNorm <= 0f) {
                wiperAngleNorm = 0f
                wiperDir = 1
            }
            wiperAccum += dt * (if (state.wiperMode >= 2) 9.0 else 4.5)
        } else if (wiperAngleNorm > 0f) {
            wiperAngleNorm = max(0f, wiperAngleNorm - (dt * 3.0).toFloat())
            wiperDir = 1
        }
        val wiperPhase = (wiperAngleNorm * 3.99f).toInt().coerceIn(0, 3)

        // 6. Door combination & base + overlay resolution
        val doorCombo = DoorCombo.fromFlags(state.doorFLOpen, state.doorFROpen, state.tailgateOpen)
        val baseMatch = manifest.resolveBaseAtlas(doorCombo, motionMode, latchedSteer, animPhase)

        val overlays = ArrayList<OverlaySpec>(8)
        if (!baseMatch.doorMatched && doorCombo != DoorCombo.CLOSED) {
            if (state.doorFLOpen) {
                overlays += OverlaySpec(
                    OverlayKind.DOOR_DRIVER_OPEN,
                    "door_driver_open",
                    0,
                    manifest.resolveDoorOverlay("door_driver_open"),
                )
            }
            if (state.doorFROpen) {
                overlays += OverlaySpec(
                    OverlayKind.DOOR_PASSENGER_OPEN,
                    "door_passenger_open",
                    0,
                    manifest.resolveDoorOverlay("door_passenger_open"),
                )
            }
            if (state.tailgateOpen) {
                overlays += OverlaySpec(
                    OverlayKind.TAILGATE_OPEN,
                    "door_tailgate_open",
                    0,
                    manifest.resolveDoorOverlay("door_tailgate_open"),
                )
            }
        }
        if (state.rearGlassOpen) {
            overlays += OverlaySpec(
                OverlayKind.REAR_GLASS_OPEN,
                "rear_glass_open",
                0,
                manifest.resolveDoorOverlay("rear_glass_open"),
            )
        }
        if (state.hoodOpen) {
            overlays += OverlaySpec(
                OverlayKind.HOOD_OPEN,
                "hood_open",
                0,
                manifest.resolveDoorOverlay("hood_open"),
            )
        }

        if (state.wiperMode > 0 || wiperAngleNorm > 0.02f) {
            overlays += OverlaySpec(
                OverlayKind.WIPERS,
                "wiper_f0${wiperPhase + 1}",
                wiperPhase,
                manifest.resolveWiperOverlay(wiperPhase),
            )
        }

        if (state.headlightsOn || state.highBeamsOn) {
            val k = if (state.highBeamsOn) "headlights_high" else "headlights_low"
            overlays += OverlaySpec(
                if (state.highBeamsOn) OverlayKind.HEADLIGHTS_HIGH else OverlayKind.HEADLIGHTS_LOW,
                k,
                0,
                manifest.resolveLightOverlay(k),
            )
        }
        if (state.fogLightsOn) {
            overlays += OverlaySpec(
                OverlayKind.FOG_LIGHTS,
                "fog_lights",
                0,
                manifest.resolveLightOverlay("fog_lights"),
            )
        }
        if (brakingNow) {
            overlays += OverlaySpec(
                OverlayKind.BRAKE_LIGHTS,
                "brake_lights",
                0,
                manifest.resolveLightOverlay("brake_lights"),
            )
        }
        if (isReverse) {
            overlays += OverlaySpec(
                OverlayKind.REVERSE_LIGHTS,
                "reverse_lights",
                0,
                manifest.resolveLightOverlay("reverse_lights"),
            )
        }
        if ((state.blinkLeftOn || state.hazardsOn) && blinkPulseOn) {
            overlays += OverlaySpec(
                OverlayKind.BLINK_LEFT,
                "blink_left",
                0,
                manifest.resolveLightOverlay("blink_left"),
            )
        }
        if ((state.blinkRightOn || state.hazardsOn) && blinkPulseOn) {
            overlays += OverlaySpec(
                OverlayKind.BLINK_RIGHT,
                "blink_right",
                0,
                manifest.resolveLightOverlay("blink_right"),
            )
        }

        return ResolvedSpriteFrame(
            motionMode = motionMode,
            steerState = latchedSteer,
            doorCombo = doorCombo,
            animPhase = animPhase,
            bodyBobY = bodyBobY,
            wiperPhase = wiperPhase,
            wiperAngleNorm = wiperAngleNorm,
            blinkPulseOn = blinkPulseOn,
            autoBrakeActive = autoBrakeActive,
            baseAssetPath = baseMatch.assetPath,
            doorComboMatchedBase = baseMatch.doorMatched,
            overlays = overlays,
        )
    }

    companion object {
        const val BLINK_PERIOD_SEC = 0.666
        private val IDLE_BOB_Y = floatArrayOf(+0.015f, 0f, -0.012f, 0f)
        private val DRIVE_BOB_Y = floatArrayOf(0f, +0.018f, 0f, -0.014f)

        // Exact 6 Sahara Blue palette entries from SAHARA_PALETTE_V4_VFX
        val SAHARA_BLUE_COLORS = intArrayOf(
            0xFF14233B.toInt(), // deep AO / seam
            0xFF1E334F.toInt(), // deep shadow
            0xFF294466.toInt(), // mid shadow
            0xFF35557C.toInt(), // primary midtone
            0xFF466B94.toInt(), // lit band
            0xFF5A81AA.toInt(), // 1px top-edge bevel highlight
        )
        private val SHADE_RATIOS = floatArrayOf(0.40f, 0.56f, 0.74f, 1.00f, 1.24f, 1.46f)

        /** Map Vehicle3DView continuous camYaw (0..8 -> 0..360 deg) to nearest 64-angle sprite index. */
        fun angleIndexFromCamYaw(camYaw: Float, totalAngles: Int = 64): Int {
            val norm = ((camYaw / 8f) % 1f + 1f) % 1f
            return (norm * totalAngles).roundToInt() % totalAngles
        }

        /** Compute deterministic ground_y vertical shift matching render_jeep_v4_animations/steering. */
        fun computeGroundDyShift(angleIdx: Int, manifest: JeepSpriteManifest = JeepSpriteManifest()): Float {
            val yawRad = -angleIdx * (5.625 * PI / 180.0)
            val pitchRad = manifest.pitchDeg * PI / 180.0
            val cy = cos(yawRad)
            val sy = sin(yawRad)
            val cp = cos(pitchRad)
            val sp = sin(pitchRad)
            val focal = 0.5 * manifest.tileHeight / tan((manifest.fovYDeg * 0.5) * PI / 180.0)

            var maxSy = -1e9
            val xs = doubleArrayOf(-0.66, 0.66)
            val zs = doubleArrayOf(-0.95, 1.13)
            for (wx in xs) {
                for (wz in zs) {
                    val z1 = -wx * sy + wz * cy
                    val y0 = 0.0 - manifest.centerY
                    val y2 = y0 * cp - z1 * sp
                    val z2 = y0 * sp + z1 * cp - manifest.camDist
                    val negZ = max(-z2, 0.25)
                    val syScreen = manifest.tileHeight * 0.5 - focal * y2 / negZ
                    if (syScreen > maxSy) maxSy = syScreen
                }
            }
            // Tires sit slightly below axle center projection + 1px bottom outline
            return (manifest.groundY - (maxSy + 1.0)).toFloat()
        }

        /** Return true when a vehicle-space outward normal faces toward the camera at angleIdx. */
        fun isFacingCamera(nx: Float, ny: Float, nz: Float, angleIdx: Int, minDot: Float = -0.08f): Boolean {
            val yawRad = -angleIdx * (5.625 * PI / 180.0)
            val pitchRad = 4.8 * PI / 180.0
            val cy = cos(yawRad)
            val sy = sin(yawRad)
            val cp = cos(pitchRad)
            val sp = sin(pitchRad)
            val z1 = -nx * sy + nz * cy
            val z2 = ny * sp + z1 * cp
            // Camera sits at +Z in view space, looking down -Z
            return z2 > minDot
        }

        /** Project a 3D vehicle-space point into the ground-locked 256x192 sprite grid. */
        fun projectPoint(
            wx: Float,
            wy: Float,
            wz: Float,
            angleIdx: Int,
            bobY: Float = 0f,
            manifest: JeepSpriteManifest = JeepSpriteManifest(),
        ): ProjectedPoint {
            val yawRad = -angleIdx * (5.625 * PI / 180.0)
            val pitchRad = manifest.pitchDeg * PI / 180.0
            val cy = cos(yawRad)
            val sy = sin(yawRad)
            val cp = cos(pitchRad)
            val sp = sin(pitchRad)

            val y0 = (wy + bobY) - manifest.centerY
            val x1 = wx * cy + wz * sy
            val z1 = -wx * sy + wz * cy
            val y2 = y0 * cp - z1 * sp
            val z2 = y0 * sp + z1 * cp - manifest.camDist

            val negZ = max(-z2, 0.25)
            val focal = 0.5 * manifest.tileHeight / tan((manifest.fovYDeg * 0.5) * PI / 180.0)
            val dyShift = computeGroundDyShift(angleIdx, manifest)
            val sx = (manifest.tileWidth * 0.5 + focal * x1 / negZ).toFloat()
            val syScreen = (manifest.tileHeight * 0.5 - focal * y2 / negZ).toFloat() + dyShift
            return ProjectedPoint(sx = sx, sy = syScreen, depth = negZ.toFloat(), scale = (focal / negZ).toFloat())
        }

        /** Build a 6-tone paint replacement ramp for a target ARGB body color. */
        fun buildTintRamp(bodyColor: Int): IntArray {
            val tr = (bodyColor ushr 16) and 0xFF
            val tg = (bodyColor ushr 8) and 0xFF
            val tb = bodyColor and 0xFF
            return IntArray(6) { i ->
                val f = SHADE_RATIOS[i]
                val r = if (f <= 1f) (tr * f).roundToInt() else (tr + (255 - tr) * ((f - 1f) * 0.58f)).roundToInt()
                val g = if (f <= 1f) (tg * f).roundToInt() else (tg + (255 - tg) * ((f - 1f) * 0.58f)).roundToInt()
                val b = if (f <= 1f) (tb * f).roundToInt() else (tb + (255 - tb) * ((f - 1f) * 0.58f)).roundToInt()
                (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
            }
        }

        /**
         * Recolor ONLY the 6 Sahara blue body colors while leaving tires, chrome, glass,
         * lights, amber markers, taillights, smoke, and road dust 100% untouched.
         */
        fun recolorPixels(pixels: IntArray, bodyColor: Int) {
            if (bodyColor == 0) return
            val ramp = buildTintRamp(bodyColor)
            val c0 = SAHARA_BLUE_COLORS[0]
            val c1 = SAHARA_BLUE_COLORS[1]
            val c2 = SAHARA_BLUE_COLORS[2]
            val c3 = SAHARA_BLUE_COLORS[3]
            val c4 = SAHARA_BLUE_COLORS[4]
            val c5 = SAHARA_BLUE_COLORS[5]
            for (i in pixels.indices) {
                val p = pixels[i]
                if ((p ushr 24) == 0) continue
                when (p) {
                    c0 -> pixels[i] = ramp[0]
                    c1 -> pixels[i] = ramp[1]
                    c2 -> pixels[i] = ramp[2]
                    c3 -> pixels[i] = ramp[3]
                    c4 -> pixels[i] = ramp[4]
                    c5 -> pixels[i] = ramp[5]
                }
            }
        }
    }
}
