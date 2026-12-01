package io.binnacle.obd.ui

import android.view.View
import android.widget.TextView
import io.binnacle.obd.MainActivity
import io.binnacle.obd.core.ConnState
import io.binnacle.obd.core.Live
import io.binnacle.obd.data.Profile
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
    private var manualDriver = false
    private var manualPassenger = false
    private var manualTailgate = false
    private var previewDrive = false

    private var previewTime = 0.0

    private lateinit var orbitChip: TextView
    private lateinit var previewChip: TextView
    private lateinit var hlChip: TextView
    private lateinit var hbChip: TextView
    private lateinit var brkChip: TextView
    private lateinit var hazChip: TextView
    private lateinit var drvChip: TextView
    private lateinit var pasChip: TextView
    private lateinit var gateChip: TextView
    private lateinit var allDoorChip: TextView

    // 0 = original sprite-sheet slate blue; others apply a clean hue shift
    private val palette = listOf(
        0 to 0xFF3E5F7E.toInt(),          // Original Jeep blue
        0xFFC62828.toInt() to 0xFFC62828.toInt(), // Red
        0xFF4A6B43.toInt() to 0xFF4A6B43.toInt(), // Sarge Green
        0xFFC89B3C.toInt() to 0xFFC89B3C.toInt(), // Sand / Gold
        0xFF2B8A8A.toInt() to 0xFF2B8A8A.toInt(), // Teal
        0xFF6B4C8A.toInt() to 0xFF6B4C8A.toInt(), // Purple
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
        // If user previously had an old Sahara Tan default from before sprite sheets, treat as original
        view3d.bodyColor = if (palette.any { it.first == saved }) saved else 0
        view3d.imperial = p.imperial
    }

    private fun build() {
        root.removeAllViews()

        val vh = (act.resources.displayMetrics.heightPixels * 0.44f).toInt()
            .coerceIn(act.dp(260), act.dp(420))
        root.add(view3d, MATCH, vh, bottom = 8)

        // Camera presets matching the 8-angle turntable indices
        val camRow = act.hbox()
        camRow.add(act.chip("3/4") { view3d.setCameraPreset(1.0f); refreshChips() }, 0, WRAP, 1f, end = 4)
        camRow.add(act.chip("Front") { view3d.setCameraPreset(0.0f); refreshChips() }, 0, WRAP, 1f, end = 4)
        camRow.add(act.chip("Side") { view3d.setCameraPreset(2.0f); refreshChips() }, 0, WRAP, 1f, end = 4)
        camRow.add(act.chip("Rear") { view3d.setCameraPreset(4.0f); refreshChips() }, 0, WRAP, 1f, end = 4)
        orbitChip = camRow.add(act.chip("Spin") { view3d.autoOrbit = !view3d.autoOrbit; refreshChips() }, 0, WRAP, 1f)
        root.add(camRow, bottom = 8)

        // Doors & Lights interactive / sensor-linked controls
        val card = act.card(12)

        val headRow = act.hbox()
        headRow.add(act.text("DOORS & LIGHTS", 12f, C.DIM, bold = true).apply { letterSpacing = 0.08f }, 0, WRAP, 1f)
        previewChip = headRow.add(act.chip("Preview Drive") {
            previewDrive = !previewDrive
            refreshChips()
        }, WRAP, WRAP)
        card.add(headRow, bottom = 8)

        val lightsRow = act.hbox()
        hlChip = lightsRow.add(act.chip("Headlights") { manualHeadlights = !manualHeadlights; refreshChips() }, 0, WRAP, 1f, end = 4)
        hbChip = lightsRow.add(act.chip("High") { manualHighBeams = !manualHighBeams; if (manualHighBeams) manualHeadlights = true; refreshChips() }, 0, WRAP, 1f, end = 4)
        brkChip = lightsRow.add(act.chip("Brake") { manualBrake = !manualBrake; refreshChips() }, 0, WRAP, 1f, end = 4)
        hazChip = lightsRow.add(act.chip("Hazards") { manualHazards = !manualHazards; refreshChips() }, 0, WRAP, 1f)
        card.add(lightsRow, bottom = 8)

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

        // Paint tint swatches
        card.add(act.text("PAINT TINT", 11f, C.DIM, bold = true).apply { letterSpacing = 0.08f }, bottom = 6)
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
                "Sprite-sheet turntable reacts live to speed (dust/debris), RPM (idle exhaust), doors, rear gate, lights & G-force.",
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
        styleChip(orbitChip, view3d.autoOrbit)
        styleChip(previewChip, previewDrive, C.GOOD)
        styleChip(hlChip, view3d.headlightsOn || manualHeadlights)
        styleChip(hbChip, view3d.highBeamsOn || manualHighBeams, C.BLUE)
        styleChip(brkChip, view3d.brakeOn || manualBrake, C.BAD)
        styleChip(hazChip, view3d.hazardsOn || manualHazards)
        styleChip(drvChip, view3d.doorFLOpen)
        styleChip(pasChip, view3d.doorFROpen)
        styleChip(gateChip, view3d.tailgateOpen)
        styleChip(allDoorChip, view3d.doorFLOpen && view3d.doorFROpen && view3d.tailgateOpen)
    }

    private fun sensorBool(p: Profile, directKey: String, vararg nameTokens: String): Boolean {
        Live.values[directKey]?.let { if (it > 0.5) return true }
        for (cp in p.customPids) {
            val n = cp.name.lowercase()
            if (nameTokens.all { n.contains(it) }) {
                val v = Live.values[cp.key]
                if (v != null && v > 0.5) return true
            }
        }
        return false
    }

    override fun onTick() {
        val p = act.profile
        syncModelProfile(p)

        val connected = Live.state.value == ConnState.CONNECTED
        if (connected) {
            previewDrive = false
            val spd = Live.values["X:SPEED"] ?: Live.values["010D"] ?: 0.0
            val rpm = Live.values["010C"] ?: 0.0
            val thr = Live.values["0111"] ?: 0.0
            val cool = Live.values["0105"] ?: 85.0
            val acc = Live.values["X:ACCEL"] ?: 0.0
            val gearVal = Live.values["X:GEAR"]

            view3d.speedKph = spd
            view3d.rpm = rpm
            view3d.throttlePct = thr
            view3d.coolantC = cool
            view3d.accelG = acc
            view3d.gearText = when {
                gearVal == null || gearVal.isNaN() -> "–"
                gearVal >= 10 -> "${(gearVal - 10).toInt()}L"
                gearVal < 1 -> "N"
                else -> gearVal.toInt().toString()
            }
        } else if (previewDrive) {
            previewTime += 0.3
            val wave = sin(previewTime * 0.45)
            view3d.speedKph = 48.0 + wave * 28.0
            view3d.rpm = 1800.0 + (wave + 1.0) * 900.0
            view3d.throttlePct = 35.0 + (wave + 1.0) * 25.0
            view3d.coolantC = 92.0
            view3d.accelG = kotlin.math.cos(previewTime * 0.45) * 0.22
            view3d.gearText = if (view3d.speedKph > 55) "4" else "3"
        } else {
            view3d.speedKph = 0.0
            view3d.rpm = 0.0
            view3d.throttlePct = 0.0
            view3d.accelG = 0.0
            view3d.gearText = "P"
        }

        // Merge manual toggles with live CAN / Arduino sensors
        view3d.headlightsOn = manualHeadlights || sensorBool(p, "S:HEADLIGHTS", "headlight")
        view3d.highBeamsOn = manualHighBeams || sensorBool(p, "S:HIGHBEAMS", "high", "beam")
        view3d.brakeOn = manualBrake || sensorBool(p, "S:BRAKE", "brake")
        view3d.hazardsOn = manualHazards || sensorBool(p, "S:HAZARDS", "hazard")
        view3d.blinkLeftOn = sensorBool(p, "S:BLINK_L", "left", "turn")
        view3d.blinkRightOn = sensorBool(p, "S:BLINK_R", "right", "turn")

        view3d.doorFLOpen = manualDriver || sensorBool(p, "S:DOOR_FL", "door", "fl") || sensorBool(p, "S:DOOR_FL", "driver", "door")
        view3d.doorFROpen = manualPassenger || sensorBool(p, "S:DOOR_FR", "door", "fr") || sensorBool(p, "S:DOOR_FR", "passenger", "door")
        view3d.tailgateOpen = manualTailgate || sensorBool(p, "S:DOOR_TAIL", "tailgate") || sensorBool(p, "S:DOOR_TAIL", "trunk")

        refreshChips()
    }
}
