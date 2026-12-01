package io.binnacle.obd.core

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import io.binnacle.obd.MainActivity
import io.binnacle.obd.data.*
import io.binnacle.obd.obd.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

class LoggerService : Service() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        private const val CHANNEL = "logging"
        private const val NOTIF_ID = 7

        fun start(ctx: Context) {
            val i = Intent(ctx, LoggerService::class.java).setAction(ACTION_START)
            ctx.startForegroundService(i)
        }
        fun stop(ctx: Context) { ctx.startService(Intent(ctx, LoggerService::class.java).setAction(ACTION_STOP)) }

        /** PIDs polled every cycle (drive-critical). */
        private val FAST = listOf(0x0C, 0x0D, 0x04, 0x11, 0x0B, 0x10, 0x5E, 0x03)
        /** Raw/static PIDs read once per connection. */
        private val ONCE = setOf(0x13, 0x1C, 0x1D, 0x1E, 0x51, 0x5F, 0x65, 0x4F, 0x50, 0x63)
        private val SKIP = setOf(0x01, 0x02, 0x41) + Pids.supportPids.toSet()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private lateinit var db: Db
    private lateinit var prefs: Prefs
    private var wake: PowerManager.WakeLock? = null
    private var locMgr: LocationManager? = null
    private val locListener = LocationListener { l -> if (prefs.adapterType != AdapterType.DEMO) Live.location = l }
    private val simGps = SimGps()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        db = Db.get(this); prefs = Prefs(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Trip logging", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, LoggerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Omnifarious OBDII").setContentText(text).setContentIntent(pi).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Disconnect", stop).build())
            .build()
    }

    private fun hasLocation() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { shutdown(); return START_NOT_STICKY }
        var type = 0
        if (Build.VERSION.SDK_INT >= 29) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (hasLocation()) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, notification("Connecting…"), type)
            else startForeground(NOTIF_ID, notification("Connecting…"))
        } catch (e: Exception) {
            // e.g. connectedDevice type without BT permission on a WiFi/demo connection: fall back to location only.
            runCatching { if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, notification("Connecting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) }
        }
        if (job?.isActive != true) job = scope.launch { runLoop() }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        if (!hasLocation()) return
        locMgr = getSystemService(LocationManager::class.java)
        Handler(Looper.getMainLooper()).post {
            runCatching { locMgr?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locListener, Looper.getMainLooper()) }
            runCatching { locMgr?.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { Live.location = it } }
        }
    }

    private fun makeTransport(): Transport = when (prefs.adapterType) {
        AdapterType.BT_CLASSIC -> BtClassicTransport(this, prefs.btAddress.ifBlank { error("Pick a Bluetooth adapter in Profiles → Adapter") })
        AdapterType.BLE -> BleTransport(this, prefs.btAddress.ifBlank { error("Pick a BLE adapter in Profiles → Adapter") })
        AdapterType.WIFI -> WifiTransport(prefs.wifiHost, prefs.wifiPort)
        AdapterType.DEMO -> SimTransport()
    }

    private fun updateNotif(text: String) = getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))

    private suspend fun runLoop() {
        wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "binnacle:log").apply { acquire(12 * 3600_000L) }
        startGps()
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            var transport: Transport? = null
            try {
                Live.reset()
                Live.state.value = ConnState.CONNECTING
                Live.message = "Connecting to ${prefs.adapterType.label}…"
                Live.log("Connecting: ${prefs.adapterType.label} (${prefs.btAddress.ifBlank { prefs.wifiHost }})")
                transport = makeTransport()
                transport.open()
                Live.message = "Initializing adapter…"
                val elm = Elm327(transport) { if (Live.consoleEnabled) Live.log(it) }
                val profile = db.profile(prefs.activeProfileId) ?: db.profiles().first()
                elm.init(profile.protocol)
                ObdSession.elm = elm
                attempt = 0
                session(elm, transport)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Live.reset()
                Live.state.value = ConnState.ERROR
                Live.message = e.message ?: e.javaClass.simpleName
                Live.log("ERROR: ${Live.message}")
            } finally {
                ObdSession.elm = null
                runCatching { transport?.close() }
            }
            if (!prefs.autoReconnect) break
            attempt++
            updateNotif("Reconnecting… (${Live.message})")
            delay((3000L * attempt).coerceAtMost(30000L))
        }
        shutdown()
    }

    private suspend fun session(elm: Elm327, transport: Transport) {
        var profile = db.profile(prefs.activeProfileId) ?: db.profiles().first()
        Live.reset()
        Live.message = "Reading supported PIDs…"
        val supported = ObdSession.mutex.withLock { elm.supported(1) }
        val ecus = ObdSession.mutex.withLock { elm.request("0100").map { it.ecu } }
        // VIN (mode 09) – store on the profile the first time we see it.
        val vin = runCatching { ObdSession.mutex.withLock { readVin(elm) } }.getOrDefault("")
        if (vin.isNotBlank() && profile.vin.isBlank()) { profile = profile.copy(vin = vin); db.saveProfile(profile) }
        Live.info.value = VehicleInfo(elm.version, elm.protocolName, vin, supported, ecus)
        // Static PIDs once.
        ObdSession.mutex.withLock {
            for (p in supported.filter { it in ONCE || Pids.byPid[it]?.decode == null }.filter { it !in SKIP }) {
                runCatching { elm.mode01(p)?.let { store(p, it) } }
            }
        }
        Live.state.value = ConnState.CONNECTED
        Live.message = "Connected · ${elm.protocolName}"
        updateNotif("Connected · ${profile.title}")

        val fast = FAST.filter { it in supported }
        val slow = supported.filter { it !in SKIP && it !in ONCE && it !in FAST && Pids.byPid[it]?.decode != null }
        var slowIdx = 0
        var customIdx = 0
        var batching = elm.isCan
        var cycle = 0
        var tracker: TripTracker? = null
        var engineOffSince = 0L
        var lastSampleTs = 0L
        var lastTripSave = 0L
        val pending = mutableListOf<SampleRow>()
        var hzWindowStart = System.currentTimeMillis(); var hzCount = 0

        try {
            while (currentCoroutineContext().isActive) {
                if (transport.disconnected) throw IllegalStateException("Adapter disconnected")
                profile = db.profile(profile.id) ?: profile
                val batch = fast + List(minOf(3, slow.size)) { slow[(slowIdx + it) % slow.size.coerceAtLeast(1)] }
                slowIdx = if (slow.isEmpty()) 0 else (slowIdx + 3) % slow.size
                var gotAny = false
                ObdSession.mutex.withLock {
                    if (batching) {
                        for (chunk in batch.distinct().chunked(6)) {
                            val r = elm.mode01Multi(chunk)
                            if (r.isEmpty() && cycle < 3) { batching = false; break }
                            r.forEach { (p, d) -> store(p, d); gotAny = true }
                        }
                    }
                    if (!batching) for (p in batch.distinct()) elm.mode01(p)?.let { store(p, it); gotAny = true }
                    if (cycle % 5 == 0) elm.voltage()?.let { Live.values["ATRV"] = it }
                    if (profile.customPids.isNotEmpty() && cycle % 3 == 0) {
                        val cp = profile.customPids[customIdx++ % profile.customPids.size]
                        readCustom(elm, cp)?.let { Live.values[cp.key] = it }
                    }
                }
                cycle++; hzCount++
                val now = System.currentTimeMillis()
                if (now - hzWindowStart > 2000) { Live.pollHz = hzCount * 1000.0 / (now - hzWindowStart); hzCount = 0; hzWindowStart = now }

                // Derived values
                if (elm.transport is SimTransport) simGps.step(now, Live.values["010D"] ?: 0.0)
                val loc = Live.location?.takeIf { now - it.time < 5000 }
                val gpsKph = loc?.takeIf { it.hasSpeed() }?.speed?.times(3.6)?.toDouble()
                val snapshot = HashMap(Live.values)
                Derived.compute(snapshot, profile, gpsKph, tracker?.lastAccelG, tracker?.snapshot())
                loc?.let { snapshot["X:ALT"] = it.altitude; if (it.hasBearing()) snapshot["X:HEAD"] = it.bearing.toDouble() }
                Live.values.putAll(snapshot)

                // Trip lifecycle: engine running => trip open; 90 s of engine off closes it.
                val rpm = snapshot["010C"]
                val running = if (rpm != null) rpm > 300 else (snapshot["X:SPEED"] ?: 0.0) > 1 || (snapshot["ATRV"] ?: 0.0) > 13.3
                if (running && gotAny) {
                    engineOffSince = 0
                    if (tracker == null) {
                        val id = db.startTrip(profile.id, now)
                        tracker = TripTracker(profile, id, now)
                        updateNotif("Recording trip · ${profile.title}")
                    }
                } else if (tracker != null) {
                    if (engineOffSince == 0L) engineOffSince = now
                    if (now - engineOffSince > 90_000) { finishTrip(tracker, pending); tracker = null; updateNotif("Connected · engine off") }
                }

                val t = tracker
                if (t != null && now - lastSampleTs >= 1000) {
                    lastSampleTs = now
                    val evs = t.onSample(now, snapshot["X:SPEED"], rpm, snapshot["0105"], snapshot["X:FUELRATE"], loc)
                    evs.forEach { db.insertEvent(it) }
                    pending += sampleRow(now, snapshot, loc, t.lastAccelG, supported)
                    Live.trip = t.snapshot()
                    if (pending.size >= 10) { db.insertSamples(t.tripId, pending.toList()); pending.clear() }
                    if (now - lastTripSave > 10_000) { db.updateTrip(t.snapshot()); lastTripSave = now }
                }
                if (!gotAny) delay(250) else if (elm.transport is SimTransport) delay(120)
            }
        } finally {
            tracker?.let { withContext(NonCancellable) { finishTrip(it, pending) } }
        }
    }

    private fun finishTrip(t: TripTracker, pending: MutableList<SampleRow>) {
        db.insertSamples(t.tripId, pending.toList()); pending.clear()
        db.updateTrip(t.snapshot())
        db.pruneTinyTrip(t.tripId)
        Live.trip = null
    }

    private fun store(pid: Int, data: IntArray) {
        val def = Pids.byPid[pid]
        val dec = def?.decode
        if (dec == null || def.channels.isEmpty()) { Live.rawPids[pid] = data.joinToString(" ") { "%02X".format(it) }; return }
        val vals = runCatching { dec(data) }.getOrNull() ?: return
        def.channels.forEachIndexed { i, ch -> vals.getOrNull(i)?.let { if (!it.isNaN()) Live.values[ch.key] = it } }
    }

    private suspend fun readCustom(elm: Elm327, cp: CustomPid): Double? {
        return try {
            if (cp.header.isNotBlank()) elm.setHeader(cp.header)
            val r = elm.request(cp.command)
            val skip = cp.command.length / 2
            val d = r.firstOrNull { it.data.isNotEmpty() && !it.isNegative }?.data ?: return null
            Expr(cp.formula).eval(d.drop(skip).toIntArray())
        } catch (e: Exception) { null } finally {
            if (cp.header.isNotBlank()) runCatching { elm.resetHeader() }
        }
    }

    private suspend fun readVin(elm: Elm327): String {
        val r = elm.request("0902", 5000).firstOrNull { it.data.size > 3 && it.data[0] == 0x49 } ?: return ""
        val bytes = if (elm.isCan) r.data.drop(3) else r.data.drop(2)
        return bytes.filter { it in 0x30..0x5A }.map { it.toChar() }.joinToString("").takeLast(17)
    }

    private fun sampleRow(ts: Long, v: Map<String, Double>, loc: Location?, accelG: Double, supported: Set<Int>): SampleRow {
        fun g(k: String) = v[k] ?: Double.NaN
        val core = setOf("X:SPEED", "010C", "0104", "0111", "0105", "010F", "010B", "X:MAF", "X:FUELRATE", "012F", "ATRV", "X:GEAR")
        val extra = JSONObject()
        for ((k, value) in v) if (k !in core && !k.startsWith("X:") && !value.isNaN()) extra.put(k, "%.3f".format(value).toDouble())
        return SampleRow(
            ts, loc?.latitude ?: Double.NaN, loc?.longitude ?: Double.NaN, loc?.altitude ?: Double.NaN,
            loc?.takeIf { it.hasSpeed() }?.speed?.times(3.6)?.toDouble() ?: Double.NaN,
            loc?.takeIf { it.hasBearing() }?.bearing?.toDouble() ?: Double.NaN, loc?.accuracy?.toDouble() ?: Double.NaN,
            g("X:SPEED"), g("010C"), g("0104"), g("0111"), g("0105"), g("010F"), g("010B"), g("X:MAF"), g("X:FUELRATE"),
            g("012F"), g("ATRV"), g("X:GEAR"), accelG, extra.toString(),
        )
    }

    private fun shutdown() {
        job?.cancel()
        runCatching { locMgr?.removeUpdates(locListener) }
        runCatching { wake?.release() }
        ObdSession.elm = null
        Live.reset()
        Live.state.value = ConnState.DISCONNECTED
        Live.message = "Not connected"
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}

/** Fake GPS track for demo mode: drives a winding loop starting near Moab, UT. */
private class SimGps {
    private var lat = 38.5733; private var lon = -109.5498
    private var heading = 20.0; private var last = 0L
    fun step(now: Long, kph: Double) {
        val dt = if (last == 0L) 0.0 else (now - last) / 1000.0
        last = now
        val mps = kph / 3.6
        heading = (heading + dt * (if ((now / 20000) % 2 == 0L) 2.5 else -1.8)) % 360
        val d = mps * dt
        lat += d * Math.cos(Math.toRadians(heading)) / 111_320.0
        lon += d * Math.sin(Math.toRadians(heading)) / (111_320.0 * Math.cos(Math.toRadians(lat)))
        Live.location = Location("sim").apply {
            latitude = lat; longitude = lon; altitude = 1230.0 + 40 * Math.sin(now / 60000.0); time = now
            speed = mps.toFloat(); bearing = heading.toFloat(); accuracy = 5f
        }
    }
}
