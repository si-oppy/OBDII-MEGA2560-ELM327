package io.binnacle.obd.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import io.binnacle.obd.MainActivity
import io.binnacle.obd.core.AdapterType
import io.binnacle.obd.core.ConnState
import io.binnacle.obd.core.Live
import io.binnacle.obd.core.LoggerService
import io.binnacle.obd.core.Updater
import io.binnacle.obd.data.CustomPid
import io.binnacle.obd.data.Profile
import kotlinx.coroutines.launch

class ProfilesPanel(act: MainActivity) : Panel(act) {
    private val root = act.vbox(12)
    override val view: View = act.scroll(root)

    override fun onShow() = build()

    private fun build() {
        root.removeAllViews()
        val active = act.prefs.activeProfileId
        root.add(act.title("Vehicles"))
        for (p in act.db.profiles()) {
            val isActive = p.id == active
            root.add(act.card(12).apply {
                background = act.rounded(C.CARD, 14, if (isActive) C.ACCENT else 0)
                val top = act.hbox()
                top.add(act.text(p.title, 16f, C.TEXT, bold = true), 0, WRAP, 1f)
                if (isActive) top.add(act.text("ACTIVE", 11f, C.ACCENT, bold = true))
                add(top)
                add(act.text("${p.engineLiters}L ${p.cylinders}-cyl · ${p.transmission} · ${p.finalDrive} axle · ${p.tireDiameterIn}\" tires", 13f, C.DIM), top = 2)
                if (p.vin.isNotBlank()) add(act.text("VIN ${p.vin}", 12f, C.DIM, mono = true), top = 2)
                val b = act.hbox()
                if (!isActive) b.add(act.button("Use") {
                    if (Live.state.value != ConnState.DISCONNECTED) act.toast("Disconnect first to switch vehicles")
                    else { act.prefs.activeProfileId = p.id; act.refreshAll(); build() }
                }, 0, WRAP, 1f, end = 6)
                b.add(act.button("Edit") { edit(p) }, 0, WRAP, 1f, end = 6)
                b.add(act.button("Duplicate") { act.db.saveProfile(p.copy(id = 0, name = p.title + " (copy)", vin = "")); build() }, 0, WRAP, 1f, end = 6)
                if (!isActive) b.add(act.button("Delete", color = C.BAD) {
                    act.confirm("Delete ${p.title}?", "All trips, samples and code history for this vehicle will be deleted.", "Delete") { act.db.deleteProfile(p.id); build() }
                }, 0, WRAP, 1f)
                add(b, top = 10)
            }, bottom = 10)
        }
        root.add(act.button("+ Add vehicle") {
            edit(Profile(name = "", year = 2020, make = "", model = "", trim = "", engineLiters = 2.0, cylinders = 4, tankGallons = 15.0,
                transmission = "Automatic", gearRatios = emptyList(), finalDrive = 3.5, tireDiameterIn = 28.0, stockTireDiameterIn = 28.0, protocol = "0"))
        })

        root.add(act.title("OBD adapter"))
        val ad = act.card()
        val type = act.prefs.adapterType
        val types = act.hbox()
        AdapterType.values().forEach { t ->
            types.add(act.button(t.label.substringBefore(" (").replace("Bluetooth", "BT").replace("Demo simulator", "Demo"), primary = t == type) {
                if (act.prefs.adapterType != t) {
                    if (Live.state.value != ConnState.DISCONNECTED) LoggerService.stop(act)
                    Live.reset()
                    act.prefs.adapterType = t
                    act.refreshAll()
                    build()
                }
            }, 0, WRAP, 1f, end = 4)
        }
        ad.add(types)
        val devLabel = if (act.prefs.btAddress.isBlank()) "None selected"
            else "${act.prefs.btName.ifBlank { "Adapter" }} (${act.prefs.btAddress})"
        when (type) {
            AdapterType.BT_CLASSIC -> {
                ad.add(act.kv("Device", devLabel), top = 8)
                val btnRow = act.hbox()
                btnRow.add(act.button("Choose paired") { pickBonded() }, 0, WRAP, 1f, end = 6)
                if (act.prefs.btAddress.isNotBlank()) {
                    btnRow.add(act.button("Connect", primary = true) { connectAdapter() }, WRAP, WRAP)
                }
                ad.add(btnRow, top = 6)
                ad.add(act.text("Pair the ELM327 or Arduino HC-05/HC-06 in Android Bluetooth settings first (PIN is usually 1234 or 0000).", 12f, C.DIM), top = 6)
            }
            AdapterType.BLE -> {
                ad.add(act.kv("Device", devLabel), top = 8)
                val btnRow = act.hbox()
                btnRow.add(act.button("Scan BLE") { scanBle() }, 0, WRAP, 1f, end = 6)
                if (act.prefs.btAddress.isNotBlank()) {
                    btnRow.add(act.button("Connect", primary = true) { connectAdapter() }, WRAP, WRAP)
                }
                ad.add(btnRow, top = 6)
            }
            AdapterType.WIFI -> {
                val host = act.input("Host", act.prefs.wifiHost)
                val port = act.input("Port", act.prefs.wifiPort.toString(), numeric = true, decimal = false)
                ad.add(host, top = 8); ad.add(port, top = 6)
                ad.add(act.button("Save") { act.prefs.wifiHost = host.text.toString().trim(); act.prefs.wifiPort = port.text.toString().toIntOrNull() ?: 35000; act.toast("Saved") }, top = 6)
                ad.add(act.text("Join the adapter's WiFi network first (usually \"WiFi_OBDII\", 192.168.0.10:35000).", 12f, C.DIM), top = 6)
            }
            AdapterType.DEMO -> ad.add(act.text("Simulated ELM327 + 2015 Wrangler drive cycle with a fake GPS track. Switch to BT or BLE above for a real vehicle.", 13f, C.DIM), top = 8)
        }
        val stCol = when (Live.state.value) {
            ConnState.CONNECTED -> C.GOOD
            ConnState.ERROR -> C.BAD
            ConnState.CONNECTING -> C.ACCENT
            else -> C.DIM
        }
        ad.add(act.kv("Status", Live.message, stCol), top = 6)
        root.add(ad)

        root.add(act.title("App"))
        val app = act.card()
        fun check(label: String, value: Boolean, set: (Boolean) -> Unit) = app.add(CheckBox(act).apply {
            text = label; isChecked = value; setTextColor(C.TEXT); setOnCheckedChangeListener { _, b -> set(b) }
        })
        check("Auto-reconnect when the adapter drops", act.prefs.autoReconnect) { act.prefs.autoReconnect = it }
        check("Keep screen on", act.prefs.keepScreenOn) {
            act.prefs.keepScreenOn = it
            if (it) act.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else act.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val cols = act.hbox()
        cols.add(act.text("Gauge columns", 14f), 0, WRAP, 1f)
        (1..3).forEach { n -> cols.add(act.button("$n", primary = act.prefs.gaugeColumns == n) { act.prefs.gaugeColumns = n; build() }, WRAP, WRAP, start = 6) }
        app.add(cols, top = 6)
        app.add(act.divider(), MATCH, act.dp(1), top = 12, bottom = 10)
        app.add(act.kv("Version", "v${Updater.currentVersion(act)}"))
        app.add(act.button("Check for GitHub updates", primary = false) { checkForUpdates() }, top = 6)
        root.add(app)
        root.add(act.text("Omnifarious OBDII · logs ELM327 / Arduino MEGA2560 data + GPS to build driving statistics over time.", 12f, C.DIM), top = 16, bottom = 20)
    }

    private fun connectAdapter() {
        if (!btOk()) return
        if (Live.state.value != ConnState.DISCONNECTED) LoggerService.stop(act)
        Live.reset()
        LoggerService.start(act)
        act.toast("Connecting to ${act.prefs.btName.ifBlank { act.prefs.btAddress }}…")
        build()
    }

    private fun checkForUpdates() {
        act.toast("Checking GitHub releases…")
        act.scope.launch {
            try {
                val rel = Updater.checkLatest(act)
                val sizeMb = "%.1f MB".format(rel.apkSize / (1024.0 * 1024.0))
                val msg = buildString {
                    append(if (rel.isNewer) "Update available: ${rel.tag} ($sizeMb)" else "You have the latest version (${rel.tag}).")
                    if (rel.notes.isNotBlank()) append("\n\n${rel.notes.take(400)}")
                }
                val actionLabel = if (rel.isNewer) "Download & Install" else "Reinstall"
                act.confirm(rel.title, msg, actionLabel) {
                    downloadAndInstall(rel.apkUrl, rel.tag)
                }
            } catch (e: Exception) {
                act.toast("Update check failed: ${e.message}")
            }
        }
    }

    private fun downloadAndInstall(url: String, tag: String) {
        val statusTv = act.text("Downloading $tag… 0%", 15f, C.TEXT).apply { setPadding(act.dp(20), act.dp(16), act.dp(20), act.dp(16)) }
        val dlg = AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Updating Omnifarious OBDII")
            .setView(statusTv)
            .setCancelable(false)
            .show()
        act.scope.launch {
            try {
                val apk = Updater.downloadApk(act, url) { pct ->
                    act.runOnUiThread { statusTv.text = "Downloading $tag… $pct%" }
                }
                dlg.dismiss()
                if (!Updater.installApk(act, apk)) {
                    act.toast("Allow \"Install unknown apps\" for Omnifarious OBDII, then tap Check for updates again")
                }
            } catch (e: Exception) {
                dlg.dismiss()
                act.toast("Download failed: ${e.message}")
            }
        }
    }

    private fun btOk(): Boolean {
        if (Build.VERSION.SDK_INT >= 31) {
            val need = listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
                .filter { act.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (need.isNotEmpty()) {
                act.requestPermissions(need.toTypedArray(), 2)
                act.toast("Grant Bluetooth permissions, then tap again")
                return false
            }
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun pickBonded() {
        if (!btOk()) return
        val adapter = act.getSystemService(BluetoothManager::class.java)?.adapter ?: run { act.toast("No Bluetooth"); return }
        val devs = adapter.bondedDevices.toList().sortedByDescending { d -> listOf("OBD", "ELM", "V-LINK", "VEEPEAK", "OBDLINK", "VGATE").any { (d.name ?: "").uppercase().contains(it) } }
        if (devs.isEmpty()) { act.toast("No paired devices"); return }
        act.pick("Paired devices", devs.map { "${it.name ?: "Unknown"}  (${it.address})" }) { i ->
            act.prefs.btAddress = devs[i].address; act.prefs.btName = devs[i].name ?: devs[i].address; build()
        }
    }

    @SuppressLint("MissingPermission")
    private fun scanBle() {
        if (!btOk()) return
        val scanner = act.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: run { act.toast("Bluetooth off"); return }
        val found = LinkedHashMap<String, String>()
        val names = mutableListOf<String>()
        val adapterList = android.widget.ArrayAdapter(act, android.R.layout.simple_list_item_1, names)
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val addr = result.device.address
                if (addr in found) return
                found[addr] = result.device.name ?: result.scanRecord?.deviceName ?: "Unknown"
                names.add("${found[addr]}  ($addr, ${result.rssi} dBm)")
                adapterList.notifyDataSetChanged()
            }
        }
        val dlg = AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Scanning for BLE adapters…")
            .setAdapter(adapterList) { _, i ->
                val addr = found.keys.elementAt(i)
                act.prefs.btAddress = addr; act.prefs.btName = found[addr] ?: addr; build()
            }.setNegativeButton("Cancel", null).create()
        dlg.setOnDismissListener { runCatching { scanner.stopScan(cb) } }
        dlg.show()
        scanner.startScan(cb)
        Handler(Looper.getMainLooper()).postDelayed({ runCatching { scanner.stopScan(cb) }; dlg.setTitle("Select adapter") }, 10000)
    }

    private fun edit(p: Profile) {
        val v = act.vbox(16)
        val fields = linkedMapOf<String, EditText>()
        fun f(key: String, label: String, value: String, numeric: Boolean = false) {
            v.add(act.text(label, 12f, C.DIM), top = 6)
            fields[key] = v.add(act.input(label, value, numeric), top = 2)
        }
        fun n(d: Double) = if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString()
        f("name", "Display name", p.name)
        f("year", "Year", p.year.toString(), true); f("make", "Make", p.make); f("model", "Model", p.model); f("trim", "Trim", p.trim)
        f("vin", "VIN (auto-filled on connect)", p.vin)
        f("engine", "Engine displacement (L)", n(p.engineLiters), true); f("cyl", "Cylinders", p.cylinders.toString(), true)
        f("fuelType", "Fuel type (Gasoline / Diesel)", p.fuelType)
        f("tank", "Fuel tank (US gal)", n(p.tankGallons), true)
        f("ve", "Volumetric efficiency (MAP-based fuel calc, 0.75–0.95)", n(p.volumetricEff), true)
        f("trans", "Transmission", p.transmission)
        f("gears", "Gear ratios (comma separated)", p.gearRatios.joinToString(", ") { n(it) })
        f("final", "Axle / final drive ratio", n(p.finalDrive), true)
        f("low", "Transfer case low ratio (0 = none)", n(p.transferLowRatio), true)
        f("tire", "Actual tire diameter (in)", n(p.tireDiameterIn), true)
        f("stock", "Stock tire diameter (in) – speedometer basis", n(p.stockTireDiameterIn), true)
        f("redline", "Redline (rpm)", p.redlineRpm.toString(), true)
        f("shift", "Over-rev alert (rpm)", p.shiftAlertRpm.toString(), true)
        f("speed", "Speed alert (${if (p.imperial) "mph" else "km/h"})", n(Math.round(if (p.imperial) p.speedAlertKph * 0.621371 else p.speedAlertKph).toDouble()), true)
        f("idle", "Long idle alert (minutes)", n(p.idleAlertMin), true)
        f("protocol", "OBD protocol (0 = auto, 6 = CAN 11-bit 500k)", p.protocol)
        f("notes", "Notes", p.notes)
        val imperial = v.add(CheckBox(act).apply { text = "Imperial units (mph, °F, gal)"; isChecked = p.imperial; setTextColor(C.TEXT) }, top = 6)

        v.add(act.title("Custom / enhanced PIDs"))
        val custom = p.customPids.toMutableList()
        val customBox = v.add(act.vbox())
        fun renderCustom() {
            customBox.removeAllViews()
            if (custom.isEmpty()) customBox.add(act.text("None. Add one here or discover them with Diagnostics → Enhanced PIDs.", 12f, C.DIM))
            custom.toList().forEach { c ->
                customBox.add(act.hbox().apply {
                    add(act.text("${c.name}\n${c.header} ${c.command} → ${c.formula} ${c.unit}", 13f), 0, WRAP, 1f)
                    add(act.button("✕", color = C.BAD) { custom.remove(c); renderCustom() }, WRAP, WRAP)
                    setPadding(0, act.dp(4), 0, act.dp(4))
                })
            }
        }
        renderCustom()
        v.add(act.button("+ Add custom PID") {
            val cv = act.vbox(16)
            val name = act.input("Name", ""); val hdr = act.input("Header (blank = broadcast, 7E0 ECM, 7E1 TCM)", "")
            val cmd = act.input("Command, e.g. 015C or 22xxxx", ""); val formula = act.input("Formula, e.g. A-40 or (A*256+B)/4", "A")
            val unit = act.input("Unit", ""); val mn = act.input("Min", "0", true); val mx = act.input("Max", "255", true)
            listOf(name, hdr, cmd, formula, unit, mn, mx).forEach { cv.add(it, bottom = 8) }
            AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Custom PID").setView(act.scroll(cv))
                .setPositiveButton("Add") { _, _ ->
                    val c = cmd.text.toString().trim().uppercase()
                    if (c.length < 4 || c.any { it !in "0123456789ABCDEF" }) { act.toast("Command must be hex"); return@setPositiveButton }
                    if (runCatching { io.binnacle.obd.obd.Expr(formula.text.toString()).eval(IntArray(8) { 1 }) }.isFailure) { act.toast("Invalid formula"); return@setPositiveButton }
                    custom += CustomPid(name.text.toString().ifBlank { c }, "", unit.text.toString(), hdr.text.toString().trim().uppercase(), c,
                        formula.text.toString(), mn.text.toString().toDoubleOrNull() ?: 0.0, mx.text.toString().toDoubleOrNull() ?: 255.0)
                    renderCustom()
                }.setNegativeButton("Cancel", null).show()
        }, top = 6)

        AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(if (p.id == 0L) "New vehicle" else "Edit vehicle").setView(act.scroll(v))
            .setPositiveButton("Save") { _, _ ->
                fun s(k: String) = fields[k]!!.text.toString().trim()
                fun d(k: String, def: Double) = s(k).toDoubleOrNull() ?: def
                fun i(k: String, def: Int) = s(k).toIntOrNull() ?: def
                val imp = imperial.isChecked
                val speedIn = d("speed", 75.0)
                val np = p.copy(
                    name = s("name"), year = i("year", p.year), make = s("make"), model = s("model"), trim = s("trim"), vin = s("vin").uppercase(),
                    engineLiters = d("engine", p.engineLiters), cylinders = i("cyl", p.cylinders), fuelType = s("fuelType").ifBlank { "Gasoline" },
                    tankGallons = d("tank", p.tankGallons), volumetricEff = d("ve", p.volumetricEff).coerceIn(0.4, 1.2), transmission = s("trans"),
                    gearRatios = s("gears").split(',', ' ').mapNotNull { it.trim().toDoubleOrNull() }, finalDrive = d("final", p.finalDrive),
                    transferLowRatio = d("low", 0.0), tireDiameterIn = d("tire", p.tireDiameterIn), stockTireDiameterIn = d("stock", p.stockTireDiameterIn),
                    redlineRpm = i("redline", p.redlineRpm), shiftAlertRpm = i("shift", p.shiftAlertRpm),
                    speedAlertKph = if (p.imperial) speedIn / 0.621371 else speedIn, idleAlertMin = d("idle", p.idleAlertMin),
                    protocol = s("protocol").ifBlank { "0" }.uppercase(), imperial = imp, notes = s("notes"), customPids = custom.toList(),
                )
                val id = act.db.saveProfile(np)
                if (act.db.profiles().size == 1) act.prefs.activeProfileId = id
                build(); act.refreshAll()
            }.setNegativeButton("Cancel", null).show()
    }
}
