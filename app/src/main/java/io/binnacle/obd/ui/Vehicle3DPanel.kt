package io.binnacle.obd.ui

import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import io.binnacle.obd.MainActivity
import io.binnacle.obd.core.ConnState
import io.binnacle.obd.core.Live
import io.binnacle.obd.data.Profile
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class Vehicle3DPanel(act: MainActivity) : Panel(act) {
    private val root = act.vbox(10)
    override val view: View = act.scroll(root)

    private val view3d = Vehicle3DView(act)
    private var controlsBuilt = false

    // Manual / test overrides (merged with live CAN/Arduino sensors)
    private var manualHeadlights = false
    private var manualHighBeams = false
    private var manualBrake = false
    private var manualHazards = false
    private var manualBlinkL = false
    private var manualBlinkR = false
    private var manualReverse = false
    private var manualWiperMode = 0 // 0=Off, 1=Low, 2=High
    private var manualDriver = false
    private var manualPassenger = false
    private var manualTailgate = false
    private var manualHood = false
    private var manualRearGlass = false
    private var manualFog = false
    private var manualFourLo = false
    private var manualAlertsDemo = false
    private var manualSteer = 0f // -1..+1
    private var previewMode = 0 // 0=Off, 1=Idle + Smoke, 2=Drive + Dust

    private var previewTime = 0.0
    private var lastHeadDeg = Double.NaN
    private var lastHeadTs = 0L
    private var derivedSteer = 0f

    private lateinit var fogChip: TextView
    private lateinit var hoodChip: TextView
    private lateinit var glassChip: TextView
    private lateinit var fourLoChip: TextView
    private lateinit var alertsChip: TextView
    private lateinit var previewChip: TextView
    private lateinit var hlChip: TextView
    private lateinit var hbChip: TextView
    private lateinit var brkChip: TextView
    private lateinit var hazChip: TextView
    private lateinit var blChip: TextView
    private lateinit var brChip: TextView
    private lateinit var wipChip: TextView
    private lateinit var revChip: TextView
    private lateinit var drvChip: TextView
    private lateinit var pasChip: TextView
    private lateinit var gateChip: TextView
    private lateinit var allDoorChip: TextView
    private lateinit var steerBar: SeekBar
    private lateinit var steerLabel: TextView

    // 0 = original 2015 Sahara slate/hydro blue (#2F4466); others recolor body paint only
    private val palette = listOf(
        0 to 0xFF2F4466.toInt(),                 // Original Sahara Blue
        0xFFC62828.toInt() to 0xFFC62828.toInt(), // Firecracker Red
        0xFF4A6B43.toInt() to 0xFF4A6B43.toInt(), // Sarge Green
        0xFFC8B589.toInt() to 0xFFC8B589.toInt(), // Sahara Tan
        0xFF6B7785.toInt() to 0xFF6B7785.toInt(), // Anvil Gray
        0xFFE5E9EE.toInt() to 0xFFE5E9EE.toInt(), // Bright White
    )

    override fun onShow() {
        syncModelProfile(act.profile)
        if (!controlsBuilt) {
            build()
            controlsBuilt = true
        }
        view3d.startAnim()
        onTick()
    }

    private fun syncModelProfile(p: Profile) {
        view3d.modelType = Vehicle3DView.ModelType.JEEP_JK
        val saved = act.prefs.vehicleColor
        view3d.bodyColor = if (palette.any { it.first == saved }) saved else 0
        view3d.imperial = p.imperial
        view3d.tireDiameterIn = p.tireDiameterIn
    }

    private fun build() {
        root.removeAllViews()

        val vh = (act.resources.displayMetrics.heightPixels * 0.44f).toInt()
            .coerceIn(act.dp(260), act.dp(420))
        root.add(view3d, MATCH, vh, bottom = 8)

        // Extras & Live OBD-II Visual Effect Triggers
        val extraRow = act.hbox()
        fogChip = extraRow.add(act.chip("Fog") { manualFog = !manualFog; refreshChips(); onTick() }, 0, WRAP, 1f, end = 4)
        hoodChip = extraRow.add(act.chip("Hood") { manualHood = !manualHood; refreshChips(); onTick() }, 0, WRAP, 1f, end = 4)
        glassChip = extraRow.add(act.chip("Glass") { manualRearGlass = !manualRearGlass; refreshChips(); onTick() }, 0, WRAP, 1f, end = 4)
        fourLoChip = extraRow.add(act.chip("4LO") { manualFourLo = !manualFourLo; refreshChips(); onTick() }, 0, WRAP, 1f, end = 4)
        alertsChip = extraRow.add(act.chip("Alerts") { manualAlertsDemo = !manualAlertsDemo; refreshChips(); onTick() }, 0, WRAP, 1f)
        root.add(extraRow, bottom = 8)

        // Doors, Lights, Wipers & Steering controls
        val card = act.card(12)

        val headRow = act.hbox()
        headRow.add(act.text("VEHICLE MIRROR & TEST", 12f, C.DIM, bold = true).apply { letterSpacing = 0.08f }, 0, WRAP, 1f)
        previewChip = headRow.add(act.chip("Preview: Off") {
            previewMode = (previewMode + 1) % 3
            refreshChips()
            onTick()
        }, WRAP, WRAP)
        card.add(headRow, bottom = 8)

        val lightsRow = act.hbox()
        hlChip = lightsRow.add(act.chip("Headlights") { manualHeadlights = !manualHeadlights; refreshChips() }, 0, WRAP, 1f, end = 4)
        hbChip = lightsRow.add(act.chip("High") {
            manualHighBeams = !manualHighBeams
            if (manualHighBeams) manualHeadlights = true
            refreshChips()
        }, 0, WRAP, 1f, end = 4)
        brkChip = lightsRow.add(act.chip("Brake") { manualBrake = !manualBrake; refreshChips() }, 0, WRAP, 1f, end = 4)
        hazChip = lightsRow.add(act.chip("Hazards") { manualHazards = !manualHazards; refreshChips() }, 0, WRAP, 1f)
        card.add(lightsRow, bottom = 6)

        val fxRow = act.hbox()
        blChip = fxRow.add(act.chip("Turn L") {
            manualBlinkL = !manualBlinkL
            if (manualBlinkL) manualBlinkR = false
            refreshChips()
        }, 0, WRAP, 1f, end = 4)
        brChip = fxRow.add(act.chip("Turn R") {
            manualBlinkR = !manualBlinkR
            if (manualBlinkR) manualBlinkL = false
            refreshChips()
        }, 0, WRAP, 1f, end = 4)
        wipChip = fxRow.add(act.chip("Wiper") {
            manualWiperMode = (manualWiperMode + 1) % 3
            refreshChips()
        }, 0, WRAP, 1f, end = 4)
        revChip = fxRow.add(act.chip("Rev") { manualReverse = !manualReverse; refreshChips() }, 0, WRAP, 1f)
        card.add(fxRow, bottom = 6)

        val doorsRow = act.hbox()
        drvChip = doorsRow.add(act.chip("Driver") { manualDriver = !manualDriver; refreshChips() }, 0, WRAP, 1f, end = 4)
        pasChip = doorsRow.add(act.chip("Pass") { manualPassenger = !manualPassenger; refreshChips() }, 0, WRAP, 1f, end = 4)
        gateChip = doorsRow.add(act.chip("Gate") { manualTailgate = !manualTailgate; refreshChips() }, 0, WRAP, 1f, end = 4)
        allDoorChip = doorsRow.add(act.chip("All") {
            val allNow = manualDriver && manualPassenger && manualTailgate
            manualDriver = !allNow; manualPassenger = !allNow; manualTailgate = !allNow
            refreshChips()
        }, 0, WRAP, 1f)
        card.add(doorsRow, bottom = 10)

        // Live / manual steering wheel slider (-32° .. +32°)
        val steerHead = act.hbox()
        steerHead.add(act.text("STEERING ANGLE", 11f, C.DIM, bold = true).apply { letterSpacing = 0.08f }, 0, WRAP, 1f)
        steerLabel = steerHead.add(act.text("0°", 11f, C.TEXT, bold = true), WRAP, WRAP, end = 6)
        steerHead.add(act.chip("Center") {
            manualSteer = 0f
            steerBar.progress = 32
            onTick()
        }, WRAP, WRAP)
        card.add(steerHead, bottom = 4)

        steerBar = SeekBar(act).apply {
            max = 64
            progress = 32
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        manualSteer = ((p - 32) / 32f).coerceIn(-1f, 1f)
                        view3d.steerTarget = manualSteer
                        steerLabel.text = "${p - 32}°"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        card.add(steerBar, bottom = 10)

        // Paint tint swatches (body panels only)
        card.add(act.text("PAINT COLOR", 11f, C.DIM, bold = true).apply { letterSpacing = 0.08f }, bottom = 6)
        val paintRow = act.hbox()
        palette.forEachIndexed { idx, (tintVal, previewCol) ->
            val swatch = View(act).apply {
                background = act.rounded(previewCol, 14, if (view3d.bodyColor == tintVal) C.ACCENT else C.LINE)
                isClickable = true; isFocusable = true
                setOnClickListener {
                    act.prefs.vehicleColor = tintVal
                    view3d.bodyColor = tintVal
                    for (j in 0 until paintRow.childCount) {
                        val (tv, pc) = palette[j]
                        paintRow.getChildAt(j).background = act.rounded(pc, 14, if (tv == tintVal) C.ACCENT else C.LINE)
                    }
                }
            }
            paintRow.add(swatch, 0, act.dp(32), 1f, end = if (idx < palette.lastIndex) 6 else 0)
        }
        card.add(paintRow)

        card.add(
            act.text(
                "Pixel-art 2015 Jeep Wrangler JK Sahara follows live speed, RPM, steering, doors, tailgate, hood, rear glass, lights, blinkers and wipers. 4LO and OBD-II alerts (overheat, MIL, low fuel, low battery) show in the HUD.",
                12f, C.DIM
            ),
            top = 10
        )
        root.add(card, bottom = 12)
        refreshChips()
    }

    private fun styleChip(tv: TextView, active: Boolean, activeColor: Int = C.ACCENT) {
        tv.setTextColor(if (active) C.BG else C.TEXT)
        tv.background = if (active) act.rounded(activeColor, 18) else act.rounded(C.CARD2, 18, C.LINE)
    }

    private fun refreshChips() {
        if (!controlsBuilt) return
        styleChip(fogChip, view3d.fogLightsOn || manualFog)
        styleChip(hoodChip, view3d.hoodOpen || manualHood)
        styleChip(glassChip, view3d.rearGlassOpen || manualRearGlass)
        styleChip(fourLoChip, view3d.fourLoActive || manualFourLo, C.GOOD)
        styleChip(alertsChip, manualAlertsDemo || view3d.milActive || view3d.coolantC >= 105.0, C.BAD)
        previewChip.text = when (previewMode) {
            1 -> "Preview: Idle"
            2 -> "Preview: Drive"
            else -> "Preview: Off"
        }
        styleChip(previewChip, previewMode > 0, if (previewMode == 1) C.BLUE else C.GOOD)
        styleChip(hlChip, view3d.headlightsOn || manualHeadlights)
        styleChip(hbChip, view3d.highBeamsOn || manualHighBeams, C.BLUE)
        styleChip(brkChip, view3d.brakeOn || manualBrake, C.BAD)
        styleChip(hazChip, view3d.hazardsOn || manualHazards)
        styleChip(blChip, view3d.blinkLeftOn || manualBlinkL)
        styleChip(brChip, view3d.blinkRightOn || manualBlinkR)

        val wm = view3d.wiperMode
        wipChip.text = when (wm) { 1 -> "Wiper Lo"; 2 -> "Wiper Hi"; else -> "Wiper" }
        styleChip(wipChip, wm > 0, C.BLUE)
        styleChip(revChip, view3d.reverseOn || manualReverse, C.TEXT)

        styleChip(drvChip, view3d.doorFLOpen)
        styleChip(pasChip, view3d.doorFROpen)
        styleChip(gateChip, view3d.tailgateOpen)
        styleChip(allDoorChip, view3d.doorFLOpen && view3d.doorFROpen && view3d.tailgateOpen)

        val deg = (view3d.steerTarget * 28f).roundToInt()
        steerLabel.text = "${deg}°"
        if (!steerBar.isPressed) steerBar.progress = ((view3d.steerTarget * 32f).roundToInt() + 32).coerceIn(0, 64)
    }

    private fun sensorVal(p: Profile, directKey: String, vararg nameTokens: String): Double? {
        Live.values[directKey]?.let { return it }
        for (cp in p.customPids) {
            val n = cp.name.lowercase()
            if (nameTokens.all { n.contains(it) }) {
                Live.values[cp.key]?.let { return it }
            }
        }
        return null
    }

    private fun sensorBool(p: Profile, directKey: String, vararg nameTokens: String): Boolean =
        (sensorVal(p, directKey, *nameTokens) ?: 0.0) > 0.5

    override fun onTick() {
        val p = act.profile
        syncModelProfile(p)

        val connected = Live.state.value == ConnState.CONNECTED
        var previewBlinkL = false
        var previewBlinkR = false
        var previewBrake = false
        var previewSteer = 0f

        var autoBrake = false
        if (connected) {
            previewMode = 0
            val spd = Live.values["X:SPEED"] ?: Live.values["010D"] ?: 0.0
            val rpm = Live.values["010C"] ?: 0.0
            val thr = Live.values["0111"] ?: 0.0
            val load = Live.values["0104"] ?: 0.0
            val cool = Live.values["0105"] ?: 85.0
            val fuel = Live.values["012F"] ?: -1.0
            val batt = Live.values["0142"] ?: -1.0
            val milDist = Live.values["0121"] ?: 0.0
            val acc = Live.values["X:ACCEL"] ?: 0.0
            val gearVal = Live.values["X:GEAR"]

            view3d.speedKph = spd
            view3d.rpm = rpm
            view3d.throttlePct = thr
            view3d.engineLoadPct = load
            view3d.coolantC = if (manualAlertsDemo) 110.0 else cool
            view3d.fuelPct = if (manualAlertsDemo) 9.0 else fuel
            view3d.batteryV = if (manualAlertsDemo) 11.3 else batt
            view3d.milActive = manualAlertsDemo || milDist > 0.5 || sensorBool(p, "S:MIL", "mil") || sensorBool(p, "S:CEL", "check", "engine")
            view3d.fourLoActive = manualFourLo || (gearVal != null && !gearVal.isNaN() && gearVal >= 10.0)
            view3d.accelG = acc
            autoBrake = spd > 3.0 && acc < -0.14
            view3d.gearText = when {
                gearVal == null || gearVal.isNaN() -> "–"
                gearVal >= 10 -> "${(gearVal - 10).toInt()}L"
                gearVal < 1 -> "N"
                else -> gearVal.toInt().toString()
            }

            // Live steering from custom CAN/Arduino PID or GPS heading turn rate
            val rawSteer = sensorVal(p, "S:STEER", "steer")
            if (rawSteer != null && !rawSteer.isNaN()) {
                val norm = if (abs(rawSteer) <= 1.2) rawSteer.toFloat() else (rawSteer / 32.0).toFloat()
                derivedSteer = norm.coerceIn(-1f, 1f)
            } else {
                val head = Live.values["X:HEAD"]
                val now = System.currentTimeMillis()
                if (head != null && !head.isNaN() && spd > 4.0) {
                    if (!lastHeadDeg.isNaN() && now - lastHeadTs in 150..2500) {
                        var dh = head - lastHeadDeg
                        if (dh > 180.0) dh -= 360.0
                        if (dh < -180.0) dh += 360.0
                        val dtS = (now - lastHeadTs) / 1000.0
                        val yawRate = dh / dtS
                        derivedSteer = (yawRate / 25.0).toFloat().coerceIn(-1f, 1f)
                    }
                    lastHeadDeg = head
                    lastHeadTs = now
                } else {
                    derivedSteer *= 0.7f
                    lastHeadDeg = Double.NaN
                }
            }
        } else if (previewMode == 1) {
            previewTime += 0.3
            view3d.speedKph = 0.0
            view3d.rpm = 720.0 + sin(previewTime * 0.9) * 35.0
            view3d.throttlePct = 0.0
            view3d.engineLoadPct = 18.0
            view3d.coolantC = if (manualAlertsDemo) 110.0 else 89.0
            view3d.fuelPct = if (manualAlertsDemo) 9.0 else 68.0
            view3d.batteryV = if (manualAlertsDemo) 11.4 else 14.1
            view3d.milActive = manualAlertsDemo
            view3d.fourLoActive = manualFourLo
            view3d.accelG = 0.0
            view3d.gearText = if (manualReverse) "R" else "P"
            previewSteer = (sin(previewTime * 0.45) * 0.85).toFloat()
        } else if (previewMode == 2) {
            previewTime += 0.3
            val wave = sin(previewTime * 0.45)
            val turnWave = sin(previewTime * 0.35)
            view3d.speedKph = 48.0 + wave * 32.0
            view3d.rpm = 1850.0 + (wave + 1.0) * 950.0
            view3d.throttlePct = 35.0 + (wave + 1.0) * 25.0
            view3d.engineLoadPct = 42.0 + (wave + 1.0) * 22.0
            view3d.coolantC = if (manualAlertsDemo) 110.0 else 92.0
            view3d.fuelPct = if (manualAlertsDemo) 9.0 else 65.0
            view3d.batteryV = if (manualAlertsDemo) 11.4 else 14.2
            view3d.milActive = manualAlertsDemo
            view3d.fourLoActive = manualFourLo
            view3d.accelG = cos(previewTime * 0.45) * 0.24
            view3d.gearText = when {
                manualFourLo -> "2L"
                view3d.speedKph > 55 -> "4"
                else -> "3"
            }
            previewSteer = turnWave.toFloat()
            previewBrake = view3d.accelG < -0.14
            previewBlinkL = turnWave < -0.45
            previewBlinkR = turnWave > 0.45
        } else {
            view3d.speedKph = 0.0
            view3d.rpm = 0.0
            view3d.throttlePct = 0.0
            view3d.engineLoadPct = 0.0
            view3d.coolantC = if (manualAlertsDemo) 110.0 else 85.0
            view3d.fuelPct = if (manualAlertsDemo) 9.0 else -1.0
            view3d.batteryV = if (manualAlertsDemo) 11.4 else -1.0
            view3d.milActive = manualAlertsDemo
            view3d.fourLoActive = manualFourLo
            view3d.accelG = 0.0
            view3d.gearText = if (manualReverse) "R" else "P"
            derivedSteer = 0f
        }

        // Merge manual overrides with live CAN / Arduino / Preview signals
        view3d.steerTarget = when {
            abs(manualSteer) > 0.02f -> manualSteer
            previewMode > 0 -> previewSteer
            else -> derivedSteer
        }

        val sensorWiper = (sensorVal(p, "S:WIPERS", "wiper") ?: sensorVal(p, "S:WIPER", "wiper") ?: 0.0).roundToInt().coerceIn(0, 2)
        view3d.wiperMode = if (manualWiperMode > 0) manualWiperMode else if (previewMode == 2) 1 else sensorWiper

        view3d.headlightsOn = manualHeadlights || (previewMode == 2) || sensorBool(p, "S:HEADLIGHTS", "headlight")
        view3d.highBeamsOn = manualHighBeams || sensorBool(p, "S:HIGHBEAMS", "high", "beam")
        view3d.fogLightsOn = manualFog || sensorBool(p, "S:FOG", "fog")
        view3d.brakeOn = manualBrake || previewBrake || autoBrake || sensorBool(p, "S:BRAKE", "brake")
        view3d.hazardsOn = manualHazards || sensorBool(p, "S:HAZARDS", "hazard")
        view3d.blinkLeftOn = manualBlinkL || previewBlinkL || sensorBool(p, "S:BLINK_L", "left", "turn")
        view3d.blinkRightOn = manualBlinkR || previewBlinkR || sensorBool(p, "S:BLINK_R", "right", "turn")
        view3d.reverseOn = manualReverse || sensorBool(p, "S:REVERSE", "reverse") || view3d.gearText == "R"

        view3d.doorFLOpen = manualDriver || sensorBool(p, "S:DOOR_FL", "door", "fl") || sensorBool(p, "S:DOOR_FL", "driver", "door")
        view3d.doorFROpen = manualPassenger || sensorBool(p, "S:DOOR_FR", "door", "fr") || sensorBool(p, "S:DOOR_FR", "passenger", "door")
        view3d.tailgateOpen = manualTailgate || sensorBool(p, "S:DOOR_TAIL", "tailgate") || sensorBool(p, "S:DOOR_TAIL", "trunk")
        view3d.rearGlassOpen = manualRearGlass || sensorBool(p, "S:DOOR_GLASS", "rear", "glass")
        view3d.hoodOpen = manualHood || sensorBool(p, "S:HOOD", "hood")

        view3d.refreshHud()
        refreshChips()
    }
}
