package io.binnacle.obd.ui

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import io.binnacle.obd.MainActivity
import io.binnacle.obd.core.Live
import io.binnacle.obd.core.ObdSession
import io.binnacle.obd.core.Units
import io.binnacle.obd.data.CustomPid
import io.binnacle.obd.data.DtcRecord
import io.binnacle.obd.obd.*
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.*

class DiagnosticsPanel(act: MainActivity) : Panel(act) {
    private val root = act.vbox(12)
    override val view: View = act.scroll(root)
    private lateinit var out: LinearLayout
    private var consoleView: TextView? = null
    private var scanJob: Job? = null

    override fun onShow() = build()

    private fun build() {
        root.removeAllViews()
        val info = Live.info.value
        root.add(act.title("Vehicle"))
        root.add(act.card().apply {
            add(act.kv("Profile", act.profile.title))
            add(act.kv("VIN", info.vin.ifBlank { act.profile.vin.ifBlank { "–" } }))
            add(act.kv("Adapter", info.elmVersion.ifBlank { "–" }))
            add(act.kv("Protocol", info.protocol.ifBlank { "–" }))
            add(act.kv("ECUs responding", info.ecus.joinToString().ifBlank { "–" }))
            add(act.kv("Mode 01 PIDs supported", if (info.supported.isEmpty()) "–" else "${info.supported.count { Pids.byPid.containsKey(it) }}"))
            add(act.kv("Battery", Live.values["ATRV"]?.let { "%.1f V".format(it) } ?: "–"))
        })

        root.add(act.title("Tools"))
        val tools = listOf(
            "Read codes" to { readCodes() },
            "Clear codes" to { clearCodes() },
            "Readiness" to { readiness() },
            "Freeze frame" to { freezeFrame() },
            "Vehicle info" to { vehicleInfo() },
            "Mode 06 tests" to { mode06() },
            "Enhanced PIDs" to { enhancedScanner() },
            "Terminal" to { terminal() },
        ).map { (l, f) -> act.button(l) { f() } as View }
        root.add(act.grid(tools, 2))

        out = act.vbox()
        root.add(out)
        history()
    }

    private fun section(title: String): LinearLayout {
        out.removeAllViews(); consoleView = null; Live.consoleEnabled = false
        out.add(act.title(title))
        return out.add(act.card())
    }

    private fun op(title: String, block: suspend (Elm327, LinearLayout) -> Unit) {
        val box = section(title)
        if (!ObdSession.connected) { box.add(act.text("Connect to the adapter first (Connect button, top right).", 14f, C.DIM)); return }
        val status = box.add(act.text("Working…", 14f, C.DIM))
        act.scope.launch {
            try {
                ObdSession.use { elm -> block(elm, box) }
                box.removeView(status)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                status.text = "Error: ${e.message}"; status.setTextColor(C.BAD)
            }
        }
    }

    private fun codeRow(box: LinearLayout, code: String, kind: String, ecu: String) {
        box.add(act.vbox().apply {
            val h = act.hbox()
            h.add(act.text(code, 17f, if (kind == "Pending") C.ACCENT else C.BAD, bold = true, mono = true), 0, WRAP, 1f)
            h.add(act.text("$kind · ECU $ecu", 12f, C.DIM))
            add(h)
            add(act.text(Dtc.describe(code), 14f), top = 2)
            setPadding(0, act.dp(6), 0, act.dp(6))
        })
    }

    private fun readCodes() = op("Trouble codes") { elm, box ->
        val profileId = act.profile.id
        elm.mode01(0x01)?.let { Readiness.decode(it) }?.let { s ->
            box.add(act.kv("Check engine light", if (s.mil) "ON" else "Off", if (s.mil) C.BAD else C.GOOD))
            box.add(act.kv("Stored code count", "${s.dtcCount}"))
        }
        var total = 0
        val now = System.currentTimeMillis()
        for ((mode, kind) in listOf("03" to "Stored", "07" to "Pending", "0A" to "Permanent")) {
            val r = elm.request(mode, 5000)
            for (e in r) {
                if (e.isNegative || e.data.isEmpty()) continue
                for (code in Dtc.parseList(e.data, elm.isCan)) {
                    total++
                    codeRow(box, code, kind, e.ecu)
                    withContext(Dispatchers.IO) { act.db.insertDtc(profileId, DtcRecord(now, code, kind, Dtc.describe(code), e.ecu)) }
                }
            }
        }
        if (total == 0) box.add(act.text("No stored, pending or permanent codes. ✓", 15f, C.GOOD), top = 6)
    }

    private fun clearCodes() {
        act.confirm("Clear trouble codes?",
            "Engine OFF, ignition ON. This turns off the check-engine light, erases freeze frame data and resets all readiness monitors " +
                "(the vehicle will not pass an emissions test until they complete again).", "Clear") {
            op("Clear codes") { elm, box ->
                val r = elm.request("04", 8000)
                val ok = r.any { it.data.firstOrNull() == 0x44 }
                box.add(act.text(if (ok) "Codes cleared. ✓" else "The ECU did not confirm (response: ${r.joinToString { it.data.joinToString(" ") { b -> "%02X".format(b) } }.ifBlank { "none" }}).", 15f, if (ok) C.GOOD else C.BAD))
            }
        }
    }

    private fun readiness() = op("Emissions readiness") { elm, box ->
        val s = elm.mode01(0x01)?.let { Readiness.decode(it) } ?: run { box.add(act.text("No response to PID 01.", 14f, C.BAD)); return@op }
        box.add(act.kv("Check engine light", if (s.mil) "ON" else "Off", if (s.mil) C.BAD else C.GOOD))
        box.add(act.kv("Codes stored", "${s.dtcCount}"))
        box.add(act.kv("Ignition type", if (s.diesel) "Compression (diesel)" else "Spark (gasoline)"))
        box.add(act.title("Since codes cleared"))
        for (m in s.monitors) box.add(act.kv(m.name, if (!m.supported) "n/a" else if (m.complete) "Complete ✓" else "Incomplete", if (!m.supported) C.DIM else if (m.complete) C.GOOD else C.ACCENT))
        elm.mode01(0x41)?.let { Readiness.decode(it) }?.let { t ->
            box.add(act.title("This drive cycle"))
            for (m in t.monitors.filter { it.supported }) box.add(act.kv(m.name, if (m.complete) "Complete ✓" else "Incomplete", if (m.complete) C.GOOD else C.ACCENT))
        }
        val inc = s.monitors.count { it.supported && !it.complete }
        box.add(act.text(if (inc == 0) "All supported monitors complete – ready for inspection." else
            "$inc monitor(s) incomplete. Most states allow 1 incomplete (2001+) – drive a mixed city/highway cycle to finish them.", 13f, C.DIM), top = 8)
        elm.mode01(0x30)?.let { box.add(act.kv("Warm-ups since clear", "${it[0]}")) }
        elm.mode01(0x31)?.let { box.add(act.kv("Distance since clear", Units.dist((it[0] * 256 + it[1]) * 1000.0, act.profile.imperial))) }
    }

    private fun freezeFrame() = op("Freeze frame") { elm, box ->
        val r = elm.request("020200").firstOrNull { it.data.size >= 5 && it.data[0] == 0x42 }
        val code = r?.let { Dtc.decode(it.data[3], it.data[4]) }
        if (code == null) { box.add(act.text("No freeze frame stored (no emissions code has set the MIL).", 14f, C.DIM)); return@op }
        box.add(act.text("Captured for $code – ${Dtc.describe(code)}", 15f, C.ACCENT, bold = true), bottom = 6)
        val sup = runCatching { elm.supported(2, "00") }.getOrDefault(emptySet()).ifEmpty { Live.info.value.supported }
        val imp = act.profile.imperial
        for (pid in sup.sorted()) {
            val def = Pids.byPid[pid] ?: continue
            if (pid == 0x02 || def.decode == null) continue
            val resp = elm.request("02%02X00".format(pid)).firstOrNull { it.data.size > 3 && it.data[0] == 0x42 && it.data[1] == pid } ?: continue
            val vals = def.decode.invoke(resp.data.drop(3).toIntArray()) ?: continue
            def.channels.forEachIndexed { i, ch ->
                val v = vals.getOrNull(i) ?: return@forEachIndexed
                if (v.isNaN()) return@forEachIndexed
                val unit = if (ch.fmt != null) "" else " " + Units.convert(ch.unit, 0.0, imp).second
                box.add(act.kv(ch.name, Units.format(ch, v, imp) + unit))
            }
        }
    }

    private fun ascii(d: List<Int>) = d.filter { it in 0x20..0x7E }.map { it.toChar() }.joinToString("").trim()

    private fun vehicleInfo() = op("Vehicle information (mode 09)") { elm, box ->
        val sup = runCatching { elm.supported(9) }.getOrDefault(emptySet())
        val skip = if (elm.isCan) 3 else 2
        suspend fun all(pid: Int) = elm.request("09%02X".format(pid), 6000).filter { it.data.size > 2 && it.data[0] == 0x49 && it.data[1] == pid }
        if (sup.isEmpty() || 0x02 in sup) for (e in all(0x02)) {
            val vin = ascii(e.data.drop(skip)).takeLast(17)
            box.add(act.kv("VIN (${e.ecu})", vin))
            vinDecode(vin).forEach { (k, v) -> box.add(act.kv("  $k", v)) }
        }
        if (0x04 in sup) for (e in all(0x04)) ascii(e.data.drop(skip)).chunked(16).forEach { box.add(act.kv("Calibration ID (${e.ecu})", it.trim())) }
        if (0x06 in sup) for (e in all(0x06)) e.data.drop(skip).chunked(4).forEach { box.add(act.kv("CVN (${e.ecu})", it.joinToString("") { b -> "%02X".format(b) })) }
        if (0x0A in sup) for (e in all(0x0A)) box.add(act.kv("ECU name (${e.ecu})", ascii(e.data.drop(skip))))
        for (pid in listOf(0x08, 0x0B)) if (pid in sup) for (e in all(pid)) {
            val d = e.data.drop(skip)
            val names = if (pid == 0x08) listOf("OBD monitoring conditions", "Ignition cycles", "Catalyst B1 comp", "Catalyst B1 cond", "Catalyst B2 comp", "Catalyst B2 cond",
                "O2 B1 comp", "O2 B1 cond", "O2 B2 comp", "O2 B2 cond", "EGR/VVT comp", "EGR/VVT cond", "Air comp", "Air cond", "EVAP comp", "EVAP cond",
                "O2 sec B1 comp", "O2 sec B1 cond", "O2 sec B2 comp", "O2 sec B2 cond")
            else listOf("OBD monitoring conditions", "Ignition cycles", "NMHC comp", "NMHC cond", "NOx cat comp", "NOx cat cond", "NOx abs comp", "NOx abs cond",
                "PM comp", "PM cond", "Exhaust sensor comp", "Exhaust sensor cond", "EGR/VVT comp", "EGR/VVT cond", "Boost comp", "Boost cond")
            box.add(act.title("In-use performance tracking (${e.ecu})"))
            d.chunked(2).forEachIndexed { i, b -> if (b.size == 2) box.add(act.kv(names.getOrElse(i) { "Counter ${i + 1}" }, "${b[0] * 256 + b[1]}")) }
        }
        box.add(act.text("Supported mode 09 items: ${sup.joinToString { "%02X".format(it) }.ifBlank { "unknown" }}", 12f, C.DIM), top = 6)
    }

    private fun vinDecode(vin: String): List<Pair<String, String>> {
        if (vin.length != 17) return emptyList()
        val years = "ABCDEFGHJKLMNPRSTVWXY123456789"
        val yi = years.indexOf(vin[9])
        val year = if (yi < 0) "?" else { val y = 2010 + yi; if (y > Calendar.getInstance().get(Calendar.YEAR) + 1) "${y - 30}" else "$y" }
        val wmi = mapOf("1C4" to "Chrysler/Jeep (USA)", "1J4" to "Jeep (USA)", "1J8" to "Jeep (USA)", "1C6" to "Ram (USA)", "1FT" to "Ford truck (USA)",
            "1G1" to "Chevrolet (USA)", "1GC" to "Chevrolet truck (USA)", "JTD" to "Toyota (Japan)", "5TF" to "Toyota truck (USA)", "1HG" to "Honda (USA)")
        return listOf("Model year" to year, "Manufacturer" to (wmi[vin.take(3)] ?: vin.take(3)), "Serial" to vin.takeLast(6))
    }

    private fun mode06() = op("On-board monitor tests (mode 06)") { elm, box ->
        if (!elm.isCan) { box.add(act.text("Mode 06 decoding is implemented for CAN vehicles (2008+).", 14f, C.DIM)); return@op }
        val mids = elm.supported(6).filter { it % 0x20 != 0 }
        if (mids.isEmpty()) { box.add(act.text("No mode 06 monitors reported.", 14f, C.DIM)); return@op }
        for (mid in mids) {
            val r = elm.request("06%02X".format(mid), 5000).firstOrNull { it.data.firstOrNull() == 0x46 } ?: continue
            val tests = Mode06.parse(r.data)
            if (tests.isEmpty()) continue
            box.add(act.text(Mode06.midName(mid), 15f, C.ACCENT, bold = true), top = 10)
            for (t in tests) {
                val col = if (t.passed) C.GOOD else C.BAD
                box.add(act.kv("${Mode06.tidName(mid, t.tid)}  [${Units.num(t.min)}–${Units.num(t.max)}]", "${Units.num(t.value)} ${t.unit} ${if (t.passed) "✓" else "✗"}", col))
            }
        }
        box.add(act.text("Misfire monitors show counts per cylinder – a cylinder with growing counts but no code yet is an early warning.", 12f, C.DIM), top = 8)
    }

    private fun enhancedScanner() {
        val box = section("Enhanced PID scanner")
        box.add(act.text("Probes manufacturer mode 22 PIDs on one module to discover what responds (e.g. TCM 7E1 for transmission data). " +
            "Use with the vehicle parked. Found PIDs can be added to the profile as custom gauges with a formula.", 13f, C.DIM))
        val header = act.input("Header (7E0 ECM, 7E1 TCM)", "7E1")
        val start = act.input("Start PID (hex)", "2000")
        val end = act.input("End PID (hex)", "20FF")
        val row = act.hbox()
        row.add(header, 0, WRAP, 1f, end = 6); row.add(start, 0, WRAP, 1f, end = 6); row.add(end, 0, WRAP, 1f)
        box.add(row, top = 8)
        val results = act.vbox()
        val status = act.text("", 13f, C.DIM)
        val btns = act.hbox()
        btns.add(act.button("Scan", primary = true) {
            if (!ObdSession.connected) { status.text = "Connect first."; return@button }
            val s = start.text.toString().toIntOrNull(16) ?: return@button
            val e = end.text.toString().toIntOrNull(16) ?: return@button
            val h = header.text.toString().trim().uppercase()
            results.removeAllViews()
            scanJob?.cancel()
            scanJob = act.scope.launch {
                var found = 0
                for (pid in s..minOf(e, s + 0x3FF)) {
                    status.text = "Scanning 22%04X… found $found".format(pid)
                    val cmd = "22%04X".format(pid)
                    val resp = try {
                        ObdSession.use { elm -> elm.setHeader(h); try { elm.request(cmd, 1500) } finally { elm.resetHeader() } }
                    } catch (ex: CancellationException) { throw ex } catch (ex: Exception) { status.text = "Stopped: ${ex.message}"; return@launch }
                    val ok = resp.firstOrNull { !it.isNegative && it.data.size > 3 && it.data[0] == 0x62 } ?: continue
                    found++
                    val bytes = ok.data.drop(3)
                    results.add(act.hbox().apply {
                        add(act.text(cmd, 15f, C.ACCENT, bold = true, mono = true), WRAP, WRAP, end = 10)
                        add(act.text(bytes.joinToString(" ") { "%02X".format(it) }, 14f, mono = true), 0, WRAP, 1f)
                        add(act.button("Add") { addCustom(h, cmd) }, WRAP, WRAP)
                        setPadding(0, act.dp(4), 0, act.dp(4))
                    })
                }
                status.text = "Done. $found PID(s) responded."
            }
        }, 0, WRAP, 1f, end = 6)
        btns.add(act.button("Stop") { scanJob?.cancel(); status.text = "Stopped." }, 0, WRAP, 1f)
        box.add(btns, top = 8)
        box.add(status, top = 6)
        box.add(results, top = 6)
    }

    fun addCustom(header: String, cmd: String) {
        val v = act.vbox(16)
        val name = act.input("Name (e.g. Transmission temp)", ""); val short = act.input("Short label", "")
        val unit = act.input("Unit (°C, kPa, %, …)", ""); val formula = act.input("Formula (A,B,… bytes) e.g. A-40", "A")
        val min = act.input("Gauge min", "0", numeric = true); val max = act.input("Gauge max", "255", numeric = true)
        listOf(name, short, unit, formula, min, max).forEach { v.add(it, bottom = 8) }
        AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Add $header $cmd").setView(act.scroll(v))
            .setPositiveButton("Add") { _, _ ->
                val f = formula.text.toString().ifBlank { "A" }
                if (runCatching { Expr(f).eval(IntArray(8) { 1 }) }.isFailure) { act.toast("Invalid formula"); return@setPositiveButton }
                val p = act.profile
                val cp = CustomPid(name.text.toString().ifBlank { "$header $cmd" }, short.text.toString(), unit.text.toString(), header, cmd, f,
                    min.text.toString().toDoubleOrNull() ?: 0.0, max.text.toString().toDoubleOrNull() ?: 255.0)
                act.db.saveProfile(p.copy(customPids = p.customPids.filter { it.key != cp.key } + cp, gauges = p.gauges + cp.key))
                act.toast("Added to ${p.title} and the Gauges panel")
            }.setNegativeButton("Cancel", null).show()
    }

    private fun terminal() {
        val box = section("Terminal")
        Live.consoleEnabled = true
        box.add(act.text("Send raw AT / OBD commands. Polling pauses while a command runs. Avoid writes (modes 04/08/2E/31) unless you know what they do.", 12f, C.DIM))
        val input = act.input("e.g. ATRV, 0100, 0902, ATSH7E1", "")
        val row = act.hbox()
        row.add(input, 0, WRAP, 1f, end = 6)
        row.add(act.button("Send", primary = true) {
            val cmd = input.text.toString().trim()
            if (cmd.isEmpty()) return@button
            if (!ObdSession.connected) { act.toast("Connect first"); return@button }
            act.scope.launch {
                try { ObdSession.use { it.raw(cmd, 8000) } } catch (e: Exception) { Live.log("ERROR: ${e.message}") }
            }
        }, WRAP, WRAP)
        box.add(row, top = 8)
        val quick = act.hbox()
        listOf("ATRV", "ATDP", "0100", "0101", "0902").forEach { c -> quick.add(act.button(c) { input.setText(c); input.setSelection(c.length) }, 0, WRAP, 1f, end = 4) }
        box.add(quick, top = 6)
        box.add(act.button("Clear log") { Live.clearConsole() }, top = 6)
        consoleView = box.add(act.text("", 12f, C.TEXT, mono = true).apply { setTextIsSelectable(true) }, top = 8)
    }

    private fun history() {
        val h = act.db.dtcHistory(act.profile.id)
        if (h.isEmpty()) return
        root.add(act.title("Code history"))
        val box = root.add(act.card())
        val f = SimpleDateFormat("MMM d yyyy", Locale.getDefault())
        h.distinctBy { it.code + it.kind + f.format(Date(it.ts)) }.take(40).forEach { r ->
            box.add(act.hbox().apply {
                add(act.text(r.code, 14f, C.ACCENT, bold = true, mono = true), act.dp(64), WRAP)
                add(act.text(r.description, 13f), 0, WRAP, 1f)
                add(act.text("${r.kind}\n${f.format(Date(r.ts))}", 11f, C.DIM).apply { gravity = Gravity.END })
                setPadding(0, act.dp(4), 0, act.dp(4))
            })
        }
    }

    override fun onTick() {
        consoleView?.let { it.text = Live.consoleText().takeLast(6000) }
    }
}
