package io.binnacle.obd.ui

import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt

/** Complete snapshot of live vehicle telemetry & switches used to drive sprite animation. */
data class VehicleVisualState(
    val speedKph: Double = 0.0,
    val rpm: Double = 0.0,
    val throttlePct: Double = 0.0,
    val accelG: Double = 0.0,
    val coolantC: Double = 85.0,
    val engineLoadPct: Double = 0.0,
    val fuelPct: Double = -1.0,  // 0..100 when reported; < 0 disables low-fuel alert
    val batteryV: Double = -1.0, // Volts when reported; < 0 disables low-battery alert
    val milActive: Boolean = false,
    val fourLoActive: Boolean = false,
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
    val bodyColor: Int = 0,      // 0 = original Sahara Blue artwork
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
    OVERHEAT_STEAM,
    COLD_EXHAUST,
    HIGH_LOAD_EXHAUST,
    FOUR_LO_DUST,
    BADGE_MIL,
    BADGE_LOW_FUEL,
    BADGE_LOW_BATT;

    /** Painted body panels that take the custom paint tint. */
    val isPainted: Boolean
        get() = this == DOOR_DRIVER_OPEN || this == DOOR_PASSENGER_OPEN ||
            this == TAILGATE_OPEN || this == HOOD_OPEN
}

/**
 * How an overlay combines with the base frame. Far-side doors swing open *behind* the body:
 * their panel is drawn first, then an erase mask cuts the closed door out of the body.
 */
enum class OverlayLayer { BEHIND, ERASE, OVER }

data class OverlaySpec(
    val kind: OverlayKind,
    val key: String,
    val phase: Int,
    val assetPath: String?,
    val layer: OverlayLayer = OverlayLayer.OVER,
)

data class ResolvedSpriteFrame(
    val motionMode: MotionMode,
    val steerState: SteerState,
    val doorCombo: DoorCombo,
    val animPhase: Int,
    /** Baked-in vertical body bounce of this frame in sprite pixels; overlays follow it. */
    val bobPx: Int,
    val wiperPhase: Int,
    val wiperAngleNorm: Float,
    val blinkPulseOn: Boolean,
    val autoBrakeActive: Boolean,
    val baseAssetPath: String,
    val overlays: List<OverlaySpec>,
)

/** Parsed sprite catalog written by tools/sync_approved_sprites.py. */
class JeepSpriteManifest(
    val tileWidth: Int = 144,
    val tileHeight: Int = 128,
    val base: Map<String, String> = emptyMap(),
    val lightOverlays: Map<String, String> = emptyMap(),
    val wiperOverlays: Map<String, String> = emptyMap(),
    val doorOverlays: Map<String, String> = emptyMap(),
    val obdOverlays: Map<String, String> = emptyMap(),
    val bobPx: Map<String, IntArray> = emptyMap(),
) {
    /** Base frame for a pose. Falls back to center steering, then to the parked pose. */
    fun resolveBase(motion: MotionMode, steer: SteerState, phase: Int): String {
        val ftag = "f${(phase.coerceIn(0, 3) + 1).toString().padStart(2, '0')}"
        if (motion == MotionMode.BRAKING) {
            // Dedicated braking poses ship once an approved braking batch exists
            base["brake_${steer.slug}_$ftag"]?.let { return it }
        }
        val m = motion.baseSlug
        return base["${m}_${steer.slug}_$ftag"]
            ?: base["${m}_center_$ftag"]
            ?: base["off_${steer.slug}_f01"]
            ?: base["off_center_f01"]
            ?: "$ASSET_DIR/base/off_center_f01.png"
    }

    /** Vertical pixel offset baked into a base frame, read from the manifest's bobPx table. */
    fun bobFor(motion: MotionMode, phase: Int): Int {
        if (motion == MotionMode.OFF) return 0
        val table = (if (motion == MotionMode.BRAKING) bobPx["brake"] else null) ?: bobPx[motion.baseSlug]
        return table?.getOrNull(phase.coerceIn(0, 3)) ?: 0
    }

    fun resolveLightOverlay(key: String): String? = lightOverlays[key]
    fun resolveWiperOverlay(phase: Int): String? = wiperOverlays["wiper_f0${phase.coerceIn(0, 3) + 1}"]
    fun resolveDoorOverlay(key: String): String? = doorOverlays[key]
    fun resolveObdOverlay(key: String): String? = obdOverlays[key]

    companion object {
        const val ASSET_DIR = "jeep_sprites_iso"
        const val ASSET_PATH = "$ASSET_DIR/manifest.json"

        private fun jsonToMap(obj: JSONObject?): Map<String, String> {
            if (obj == null) return emptyMap()
            val out = LinkedHashMap<String, String>(obj.length())
            for (k in obj.keys()) out[k] = obj.getString(k)
            return out
        }

        fun parse(jsonText: String): JeepSpriteManifest {
            val root = JSONObject(jsonText)
            val ov = root.optJSONObject("overlays")
            val bob = LinkedHashMap<String, IntArray>()
            root.optJSONObject("bobPx")?.let { b ->
                for (k in b.keys()) {
                    val arr = b.getJSONArray(k)
                    bob[k] = IntArray(arr.length()) { arr.getInt(it) }
                }
            }
            return JeepSpriteManifest(
                tileWidth = root.optInt("tileWidth", 144),
                tileHeight = root.optInt("tileHeight", 128),
                base = jsonToMap(root.optJSONObject("base")),
                lightOverlays = jsonToMap(ov?.optJSONObject("lights")),
                wiperOverlays = jsonToMap(ov?.optJSONObject("wipers")),
                doorOverlays = jsonToMap(ov?.optJSONObject("doors")),
                obdOverlays = jsonToMap(ov?.optJSONObject("obd")),
                bobPx = bob,
            )
        }
    }
}

/**
 * Pure telemetry-to-sprite frame & overlay state machine, independent of Android Views.
 */
class JeepSpriteEngine(var manifest: JeepSpriteManifest = JeepSpriteManifest()) {
    private var idleAccum = 0.0
    private var driveAccum = 0.0
    private var vfxAccum = 0.0
    private var alertClock = 0.0
    private var wiperAngleNorm = 0f // 0..1..0 continuous sweep
    private var wiperDir = 1
    private var blinkClock = 0.0
    private var prevAnyBlink = false
    private var latchedSteer = SteerState.CENTER

    fun resetClocks() {
        idleAccum = 0.0
        driveAccum = 0.0
        vfxAccum = 0.0
        alertClock = 0.0
        wiperAngleNorm = 0f
        wiperDir = 1
        blinkClock = 0.0
        prevAnyBlink = false
        latchedSteer = SteerState.CENTER
    }

    fun step(dtSec: Double, state: VehicleVisualState): ResolvedSpriteFrame {
        val dt = dtSec.coerceIn(0.0, 0.25)

        // 1. Steering state with hysteresis (prevents GPS heading flicker near +/-0.22)
        latchedSteer = when (latchedSteer) {
            SteerState.LEFT -> if (state.steerTarget > -0.14f) SteerState.CENTER else SteerState.LEFT
            SteerState.RIGHT -> if (state.steerTarget < 0.14f) SteerState.CENTER else SteerState.RIGHT
            SteerState.CENTER -> SteerState.CENTER
        }
        if (state.steerTarget <= -0.22f) latchedSteer = SteerState.LEFT
        if (state.steerTarget >= 0.22f) latchedSteer = SteerState.RIGHT

        // 2. Motion mode from speed, RPM, reverse gear, brake & accel-G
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

        // 3. Telemetry-synced frame clock (OFF=still, IDLE=RPM-scaled, DRIVE=tire-speed wheel spin)
        val animPhase = when (motionMode) {
            MotionMode.OFF -> 0
            MotionMode.IDLE -> {
                val idleFps = (7.0 + max(0.0, state.rpm - 650.0) / 300.0).coerceIn(6.0, 18.0)
                idleAccum += dt * idleFps
                idleAccum.toInt() and 3
            }
            MotionMode.DRIVE, MotionMode.BRAKING, MotionMode.REVERSE -> {
                val circM = PI * state.tireDiameterIn.coerceIn(24.0, 44.0) * 0.0254
                val wheelRps = (state.speedKph / 3.6) / circM
                val driveFps = (wheelRps * 20.0).coerceIn(4.0, 32.0)
                driveAccum += dt * driveFps
                val rawPhase = driveAccum.toInt() and 3
                if (motionMode == MotionMode.REVERSE) (3 - rawPhase) else rawPhase
            }
        }

        // 4. Blinker / hazard 1.5 Hz flash (instantly ON when switched)
        val anyBlink = state.hazardsOn || state.blinkLeftOn || state.blinkRightOn
        if (anyBlink && !prevAnyBlink) blinkClock = 0.0
        prevAnyBlink = anyBlink
        val blinkPulseOn = if (anyBlink) {
            blinkClock = (blinkClock + dt) % BLINK_PERIOD_SEC
            blinkClock < (BLINK_PERIOD_SEC * 0.5)
        } else {
            blinkClock = 0.0
            false
        }

        // 5. Wiper sweep (1=low, 2=high); parks smoothly when switched off
        if (state.wiperMode > 0) {
            val sweepRate = if (state.wiperMode >= 2) 4.4 else 2.2
            wiperAngleNorm += (wiperDir * dt * sweepRate).toFloat()
            if (wiperAngleNorm >= 1f) {
                wiperAngleNorm = 1f; wiperDir = -1
            } else if (wiperAngleNorm <= 0f) {
                wiperAngleNorm = 0f; wiperDir = 1
            }
        } else if (wiperAngleNorm > 0f) {
            wiperAngleNorm = max(0f, wiperAngleNorm - (dt * 3.0).toFloat())
            wiperDir = 1
        }
        val wiperPhase = (wiperAngleNorm * 3.99f).toInt().coerceIn(0, 3)

        vfxAccum += dt * 7.5
        val vfxPhase = vfxAccum.toInt() and 3
        val vfxTag = "f0${vfxPhase + 1}"
        alertClock = (alertClock + dt) % 1.0
        val alertPulseOn = alertClock < 0.72

        // 6. Overlays, in draw order within each layer
        val doorCombo = DoorCombo.fromFlags(state.doorFLOpen, state.doorFROpen, state.tailgateOpen)
        val overlays = ArrayList<OverlaySpec>(16)
        fun door(kind: OverlayKind, key: String, layer: OverlayLayer) {
            overlays += OverlaySpec(kind, key, 0, manifest.resolveDoorOverlay(key), layer)
        }
        if (state.doorFROpen) {
            door(OverlayKind.DOOR_PASSENGER_OPEN, "door_passenger_behind", OverlayLayer.BEHIND)
            door(OverlayKind.DOOR_PASSENGER_OPEN, "door_passenger_erase_mask", OverlayLayer.ERASE)
        }
        if (state.tailgateOpen) {
            door(OverlayKind.TAILGATE_OPEN, "door_tailgate_behind", OverlayLayer.BEHIND)
            door(OverlayKind.TAILGATE_OPEN, "door_tailgate_erase_mask", OverlayLayer.ERASE)
            door(OverlayKind.TAILGATE_OPEN, "door_tailgate_seam", OverlayLayer.OVER)
        }
        if (state.rearGlassOpen) door(OverlayKind.REAR_GLASS_OPEN, "rear_glass_open", OverlayLayer.OVER)
        if (state.hoodOpen) door(OverlayKind.HOOD_OPEN, "hood_open", OverlayLayer.OVER)
        if (state.doorFLOpen) door(OverlayKind.DOOR_DRIVER_OPEN, "door_driver_open", OverlayLayer.OVER)

        if (state.wiperMode > 0 || wiperAngleNorm > 0.02f) {
            overlays += OverlaySpec(
                OverlayKind.WIPERS, "wiper_f0${wiperPhase + 1}", wiperPhase, manifest.resolveWiperOverlay(wiperPhase),
            )
        }
        fun light(kind: OverlayKind, key: String) {
            overlays += OverlaySpec(kind, key, 0, manifest.resolveLightOverlay(key))
        }
        if (state.highBeamsOn) light(OverlayKind.HEADLIGHTS_HIGH, "headlights_high")
        else if (state.headlightsOn) light(OverlayKind.HEADLIGHTS_LOW, "headlights_low")
        if (state.fogLightsOn) light(OverlayKind.FOG_LIGHTS, "fog_lights")
        if (brakingNow) light(OverlayKind.BRAKE_LIGHTS, "brake_lights")
        if (isReverse) light(OverlayKind.REVERSE_LIGHTS, "reverse_lights")
        if ((state.blinkLeftOn || state.hazardsOn) && blinkPulseOn) light(OverlayKind.BLINK_LEFT, "blink_left")
        if ((state.blinkRightOn || state.hazardsOn) && blinkPulseOn) light(OverlayKind.BLINK_RIGHT, "blink_right")

        // 7. OBD-II effects & alert badges (drawn once approved art for them is synced)
        fun obd(kind: OverlayKind, key: String, phase: Int = 0) {
            overlays += OverlaySpec(kind, key, phase, manifest.resolveObdOverlay(key))
        }
        val engineOn = motionMode != MotionMode.OFF
        val moving = motionMode == MotionMode.DRIVE || motionMode == MotionMode.REVERSE || motionMode == MotionMode.BRAKING
        if (engineOn && state.coolantC < 50.0) obd(OverlayKind.COLD_EXHAUST, "cold_exhaust_$vfxTag", vfxPhase)
        if (engineOn && (state.rpm >= 4500.0 || state.throttlePct >= 75.0 || state.engineLoadPct >= 80.0)) {
            obd(OverlayKind.HIGH_LOAD_EXHAUST, "high_load_$vfxTag", vfxPhase)
        }
        if (state.coolantC >= 105.0) obd(OverlayKind.OVERHEAT_STEAM, "overheat_$vfxTag", vfxPhase)
        val fourLoNow = state.fourLoActive || state.gearText.endsWith("L", ignoreCase = true)
        if (moving && fourLoNow) obd(OverlayKind.FOUR_LO_DUST, "four_lo_f0${animPhase + 1}", animPhase)
        if (state.milActive && alertPulseOn) obd(OverlayKind.BADGE_MIL, "badge_mil")
        if (state.fuelPct in 0.0..15.0 && alertPulseOn) obd(OverlayKind.BADGE_LOW_FUEL, "badge_low_fuel")
        val lowBatt = state.batteryV > 0.0 &&
            ((!engineOn && state.batteryV < 11.8) || (engineOn && state.batteryV < 12.6))
        if (lowBatt && alertPulseOn) obd(OverlayKind.BADGE_LOW_BATT, "badge_low_batt")

        return ResolvedSpriteFrame(
            motionMode = motionMode,
            steerState = latchedSteer,
            doorCombo = doorCombo,
            animPhase = animPhase,
            bobPx = manifest.bobFor(motionMode, animPhase),
            wiperPhase = wiperPhase,
            wiperAngleNorm = wiperAngleNorm,
            blinkPulseOn = blinkPulseOn,
            autoBrakeActive = autoBrakeActive,
            baseAssetPath = manifest.resolveBase(motionMode, latchedSteer, animPhase),
            overlays = overlays,
        )
    }

    companion object {
        const val BLINK_PERIOD_SEC = 0.666

        /** Luma of the Sahara Blue midtone #365A7E, the reference shade for the tint ramp. */
        private const val MID_LUMA = 0.299 * 0x36 + 0.587 * 0x5A + 0.114 * 0x7E

        /**
         * True for Sahara Blue body paint. The approved art uses ~16 slightly different blues, so this
         * matches by hue instead of exact colors. Glass and trim are greyer (red/blue >= 0.57) and
         * stay untouched, as do tires, chrome, lights and dust.
         */
        fun isBodyPaint(r: Int, g: Int, b: Int): Boolean =
            b >= 45 && b - r >= 25 && r * 100 < b * 55 && g * 100 >= b * 55 && g * 100 <= b * 82

        /** Map one body-paint pixel onto [bodyColor], keeping its shade relative to the midtone. */
        fun tintPixel(argb: Int, bodyColor: Int): Int {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            if (!isBodyPaint(r, g, b)) return argb
            val f = (0.299 * r + 0.587 * g + 0.114 * b) / MID_LUMA
            fun ch(t: Int): Int = (if (f <= 1.0) t * f else t + (255 - t) * ((f - 1.0) * 0.58))
                .roundToInt().coerceIn(0, 255)
            val tr = (bodyColor ushr 16) and 0xFF
            val tg = (bodyColor ushr 8) and 0xFF
            val tb = bodyColor and 0xFF
            return (argb and 0xFF000000.toInt()) or (ch(tr) shl 16) or (ch(tg) shl 8) or ch(tb)
        }

        /** Recolor only the body paint in place; bodyColor 0 keeps the original artwork. */
        fun recolorPixels(pixels: IntArray, bodyColor: Int) {
            if (bodyColor == 0) return
            for (i in pixels.indices) {
                val p = pixels[i]
                if ((p ushr 24) != 0) pixels[i] = tintPixel(p, bodyColor)
            }
        }
    }
}
