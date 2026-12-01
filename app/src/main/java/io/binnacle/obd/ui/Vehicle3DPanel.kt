package io.binnacle.obd.ui

import android.view.View
import android.widget.LinearLayout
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

    // Manual / test overrides (OR'd with live CAN/Arduino sensors)
    private var manualHeadlights = false
    private var manualHighBeams = false
    private var manualBrake = false
    private var manualHazards = false
    private var manualFL = false
    private var manualFR = false
    private var manualRL = false
    private var manualRR = false
    private var manualTailgate = false
    private var previewDrive = false

    private var lastHeading: Double? = null
    private var previewTime = 0.0

    // Dynamic chips so we can highlight state without rebuilding the 3D view
    private lateinit var orbitChip: TextView
    private lateinit var previewChip: TextView
    private lateinit var hlChip: TextView
    private lateinit var hbChip: TextView
    private lateinit var brkChip: TextView
    private lateinit var hazChip: TextView
    private lateinit var flChip: TextView
    private lateinit var frChip: TextView
    private lateinit var rlChip: TextView
    private lateinit var rrChip: TextView
    private lateinit var gateChip: TextView

    private val palette = listOf(
        "Tan" to 0xFFC8B589.toInt(),
        "Red" to 0xFFC62828.toInt(),
        "Blue" to 0xFF1E6BB8.toInt(),
        "Green" to 0xFF4A5D43.toInt(),
        "Anvil" to 0xFF5D6A75.toInt(),
        "White" to 0xFFDCE1E8.toInt(),
        "Black" to 0xFF2B3038.toInt(),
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
        val desc = "${p.make} ${p.model} ${p.name}".lowercase()
        view3d.modelType = if (desc.contains("jeep") || desc.contains("wrangler") || desc.contains("jk")) {
            Vehicle3DView.ModelType.JEEP_JK
        } else {
            Vehicle3DView.ModelType.GENERIC_SUV
        }
        view3d.bodyColor = act.prefs.vehicleColor
        view3d.imperial = p.imperial
    }

    private fun build() {
        root.removeAllViews()

        val vh = (act.resources.displayMetrics.heightPixels * 0.44f).toInt()
            .coerceIn(act.dp(260), act.dp(420))
        root.add(view3d, MATCH, vh, bottom = 8)

        // Camera presets + Preview Drive row
        val camRow = act.hbox()
        camRow.add(act.chip("3/4") { view3d.setCameraPreset(0.62f, 0.28f); refreshChips() }, 0, WRAP, 1f, end = 4)
        camRow.add(act.chip("Front") { view3d.setCameraPreset(1.72f, 0.22f); refreshChips() }, 0, WRAP, 1f, end = 4)
        camRow.add(act.chip("Side") { view3d.setCameraPreset(0.15f, 0.20f); refreshChips() }, 0, WRAP, 1f, end = 4)
        camRow.add(act.chip("Rear") { view3d.setCameraPreset(-1.42f, 0.26f); refreshChips() }, 0, WRAP, 1f, end = 4)
        orbitChip = camRow.add(act.chip("Orbit") { view3d.autoOrbit = !view3d.autoOrbit; refreshChips() }, 0, WRAP, 1f)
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
        flChip = doorsRow.add(act.chip("FL") { manualFL = !manualFL; refreshChips() }, 0, WRAP, 1f, end = 4)
        frChip = doorsRow.add(act.chip("FR") { manualFR = !manualFR; refreshChips() }, 0, WRAP, 1f, end = 4)
        rlChip = doorsRow.add(act.chip("RL") { manualRL = !manualRL; refreshChips() }, 0, WRAP, 1f, end = 4)
        rrChip = doorsRow.add(act.chip("RR") { manualRR = !manualRR; refreshChips() }, 0, WRAP, 1f, end = 4)
        gateChip = doorsRow.add(act.chip("Gate") { manualTailgate = !manualTailgate; refreshChips() }, 0, WRAP, 1f)
        card.add(doorsRow, bottom = 10)

        // Paint swatches
        card.add(act.text("PAINT", 11f, C.DIM, bold = true).apply { letterSpacing = 0.08f }, bottom = 6)
        val paintRow = act.hbox()
        palette.forEachIndexed { idx, (_, col) ->
            val swatch = View(act).apply {
                background = act.rounded(col, 14, if (act.prefs.vehicleColor == col) C.ACCENT else C.LINE)
                isClickable = true; isFocusable = true
                setOnClickListener {
                    act.prefs.vehicleColor = col
                    view3d.bodyColor = col
                    // Refresh borders on swatches
                    for (j in 0 until paintRow.childCount) {
                        val c = palette[j].second
                        paintRow.getChildAt(j).background = act.rounded(c, 14, if (c == col) C.ACCENT else C.LINE)
                    }
                }
            }
            paintRow.add(swatch, 0, act.dp(32), 1f, end = if (idx < palette.lastIndex) 6 else 0)
        }
        card.add(paintRow)

        card.add(
            act.text(
                "Reacts live to speed, RPM, gear, throttle, coolant & G-force. Also binds custom CAN/Arduino door & light PIDs automatically.",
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
        styleChip(flChip, view3d.doorFLOpen)
        styleChip(frChip, view3d.doorFROpen)
        styleChip(rlChip, view3d.doorRLOpen)
        styleChip(rrChip, view3d.doorRROpen)
        styleChip(gateChip, view3d.tailgateOpen)
    }

    /** Reads a boolean sensor from standard S:* keys or any matching custom PID. */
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

            // Gentle front-wheel steering visual from GPS heading rate
            val hd = Live.values["X:HEAD"]
            if (hd != null && lastHeading != null && spd > 5.0) {
                var dh = hd - lastHeading!!
                if (dh > 180) dh -= 360
                if (dh < -180) dh += 360
                view3d.steerTarget = (dh.toFloat() * 0.03f).coerceIn(-0.42f, 0.42f)
            } else {
                view3d.steerTarget = 0f
            }
            lastHeading = hd
        } else if (previewDrive) {
            // Smooth offline driving preview so user can see dust, debris, spin & pitch
            previewTime += 0.3
            val wave = sin(previewTime * 0.45)
            view3d.speedKph = 48.0 + wave * 28.0
            view3d.rpm = 1800.0 + (wave + 1.0) * 900.0
            view3d.throttlePct = 35.0 + (wave + 1.0) * 25.0
            view3d.coolantC = 92.0
            view3d.accelG = kotlin.math.cos(previewTime * 0.45) * 0.22
            view3d.gearText = if (view3d.speedKph > 55) "4" else "3"
            view3d.steerTarget = (sin(previewTime * 0.35) * 0.22).toFloat()
        } else {
            view3d.speedKph = 0.0
            view3d.rpm = 0.0
            view3d.throttlePct = 0.0
            view3d.accelG = 0.0
            view3d.gearText = "P"
            view3d.steerTarget = 0f
        }

        // Merge manual toggles with live CAN / Arduino sensors
        view3d.headlightsOn = manualHeadlights || sensorBool(p, "S:HEADLIGHTS", "headlight")
        view3d.highBeamsOn = manualHighBeams || sensorBool(p, "S:HIGHBEAMS", "high", "beam")
        view3d.brakeOn = manualBrake || sensorBool(p, "S:BRAKE", "brake")
        view3d.hazardsOn = manualHazards || sensorBool(p, "S:HAZARDS", "hazard")
        view3d.blinkLeftOn = sensorBool(p, "S:BLINK_L", "left", "turn")
        view3d.blinkRightOn = sensorBool(p, "S:BLINK_R", "right", "turn")

        view3d.doorFLOpen = manualFL || sensorBool(p, "S:DOOR_FL", "door", "fl") || sensorBool(p, "S:DOOR_FL", "driver", "door")
        view3d.doorFROpen = manualFR || sensorBool(p, "S:DOOR_FR", "door", "fr") || sensorBool(p, "S:DOOR_FR", "passenger", "door")
        view3d.doorRLOpen = manualRL || sensorBool(p, "S:DOOR_RL", "door", "rl")
        view3d.doorRROpen = manualRR || sensorBool(p, "S:DOOR_RR", "door", "rr")
        view3d.tailgateOpen = manualTailgate || sensorBool(p, "S:DOOR_TAIL", "tailgate") || sensorBool(p, "S:DOOR_TAIL", "trunk")

        refreshChips()
    }
}
