package io.binnacle.obd.core

import android.location.Location
import io.binnacle.obd.data.Profile
import io.binnacle.obd.data.Trip
import io.binnacle.obd.data.TripEvent
import kotlin.math.*

/**
 * Accumulates trip statistics and detects driving-behaviour events from 1 Hz samples.
 * Thresholds follow common telematics conventions (~0.30 g accel, ~0.35 g braking, ~0.40 g cornering).
 */
class TripTracker(private val profile: Profile, val tripId: Long, private val startTs: Long) {
    companion object {
        const val HARD_ACCEL = "hard_accel"
        const val HARD_BRAKE = "hard_brake"
        const val HARD_CORNER = "hard_corner"
        const val SPEEDING = "speeding"
        const val OVER_REV = "over_rev"
        const val LONG_IDLE = "long_idle"
        const val HIGH_COOLANT = "high_coolant"
        val LABELS = mapOf(
            HARD_ACCEL to "Hard acceleration", HARD_BRAKE to "Hard braking", HARD_CORNER to "Harsh cornering",
            SPEEDING to "Speeding", OVER_REV to "Over-rev", LONG_IDLE to "Long idle", HIGH_COOLANT to "High coolant temp",
        )
        private const val ACCEL_MS2 = 2.94   // 0.30 g
        private const val BRAKE_MS2 = -3.43  // 0.35 g
        private const val CORNER_MS2 = 3.92  // 0.40 g
    }

    private var lastTs = startTs
    private var lastSpeed = Double.NaN
    private var lastFix: Location? = null
    private val cooldown = HashMap<String, Long>()

    var distanceM = 0.0; private set
    var gpsDistanceM = 0.0; private set
    private var movingS = 0.0
    private var idleS = 0.0
    private var idleEpisode = 0.0
    private var idleFlagged = false
    private var maxSpeed = 0.0
    private var maxRpm = 0.0
    var fuelL = 0.0; private set
    private var maxCoolant = -100.0
    private val counts = HashMap<String, Int>()
    private var speedingS = 0.0
    private var speeding = false
    private var overRev = false
    private var hot = false
    private var startLat = Double.NaN
    private var startLon = Double.NaN
    private var endLat = Double.NaN
    private var endLon = Double.NaN
    var lastAccelG = 0.0; private set

    private fun fire(type: String, ts: Long, value: Double, loc: Location?, out: MutableList<TripEvent>, cooldownMs: Long = 5000) {
        val last = cooldown[type] ?: 0
        if (ts - last < cooldownMs) return
        cooldown[type] = ts
        counts[type] = (counts[type] ?: 0) + 1
        out += TripEvent(tripId, ts, type, value, loc?.latitude ?: Double.NaN, loc?.longitude ?: Double.NaN)
    }

    /** Feed one sample. speedKph should already be tire-corrected. Returns new events. */
    fun onSample(ts: Long, speedKph: Double?, rpm: Double?, coolantC: Double?, fuelRateLph: Double?, loc: Location?): List<TripEvent> {
        val out = mutableListOf<TripEvent>()
        val dt = ((ts - lastTs) / 1000.0).coerceIn(0.0, 5.0)
        lastTs = ts
        val v = speedKph ?: loc?.takeIf { it.hasSpeed() }?.speed?.times(3.6)?.toDouble()

        if (loc != null && loc.accuracy < 35) {
            if (startLat.isNaN()) { startLat = loc.latitude; startLon = loc.longitude }
            endLat = loc.latitude; endLon = loc.longitude
            lastFix?.let { prev ->
                val d = prev.distanceTo(loc).toDouble()
                val gdt = (loc.time - prev.time) / 1000.0
                if (gdt in 0.2..10.0 && d / gdt < 90) gpsDistanceM += d
                // Lateral acceleration from heading change rate.
                if (gdt in 0.5..2.5 && prev.hasBearing() && loc.hasBearing() && (v ?: 0.0) > 20) {
                    var dh = loc.bearing - prev.bearing
                    if (dh > 180) dh -= 360f; if (dh < -180) dh += 360f
                    val lat = (v!! / 3.6) * Math.toRadians(dh.toDouble()) / gdt
                    if (abs(lat) > CORNER_MS2) fire(HARD_CORNER, ts, abs(lat) / 9.81, loc, out)
                }
            }
            lastFix = loc
        }

        if (v != null) {
            distanceM += v / 3.6 * dt
            maxSpeed = max(maxSpeed, v)
            if (!lastSpeed.isNaN() && dt > 0.3) {
                val a = (v - lastSpeed) / 3.6 / dt
                lastAccelG = a / 9.81
                if (a > ACCEL_MS2) fire(HARD_ACCEL, ts, a / 9.81, loc, out)
                if (a < BRAKE_MS2) fire(HARD_BRAKE, ts, -a / 9.81, loc, out)
            }
            lastSpeed = v
            if (v > 2) { movingS += dt; idleEpisode = 0.0; idleFlagged = false }
            val sp = v > profile.speedAlertKph
            if (sp) { speedingS += dt; if (!speeding) fire(SPEEDING, ts, v, loc, out, 30000) }
            speeding = sp
        }
        val engineRunning = (rpm ?: 0.0) > 300
        if ((v ?: 0.0) <= 2 && engineRunning) {
            idleS += dt; idleEpisode += dt
            if (!idleFlagged && idleEpisode > profile.idleAlertMin * 60) { idleFlagged = true; fire(LONG_IDLE, ts, idleEpisode / 60, loc, out, 0) }
        }
        rpm?.let {
            maxRpm = max(maxRpm, it)
            val over = it > profile.shiftAlertRpm
            if (over && !overRev) fire(OVER_REV, ts, it, loc, out, 10000)
            overRev = over
        }
        coolantC?.let {
            maxCoolant = max(maxCoolant, it)
            val h = it > 110
            if (h && !hot) fire(HIGH_COOLANT, ts, it, loc, out, 60000)
            hot = h
        }
        fuelRateLph?.let { fuelL += it * dt / 3600.0 }
        return out
    }

    fun score(): Double {
        val km = max(distanceM / 1000.0, 10.0)
        val pen = 5.0 * (counts[HARD_BRAKE] ?: 0) + 4.0 * (counts[HARD_ACCEL] ?: 0) + 3.0 * (counts[HARD_CORNER] ?: 0) +
            2.0 * (counts[OVER_REV] ?: 0) + 2.0 * (counts[SPEEDING] ?: 0)
        val dur = max((lastTs - startTs) / 1000.0, 1.0)
        val s = 100 - pen * 10 / km - 30 * (speedingS / dur) - 10 * (idleS / dur)
        return s.coerceIn(0.0, 100.0)
    }

    fun snapshot(): Trip = Trip(
        tripId, profile.id, startTs, lastTs, distanceM, gpsDistanceM, (lastTs - startTs) / 1000.0, movingS, idleS, maxSpeed, maxRpm,
        fuelL, if (maxCoolant < -50) 0.0 else maxCoolant, counts[HARD_ACCEL] ?: 0, counts[HARD_BRAKE] ?: 0, counts[HARD_CORNER] ?: 0,
        speedingS, counts[OVER_REV] ?: 0, score(), startLat, startLon, endLat, endLon,
    )
}
