package io.binnacle.obd.core

import io.binnacle.obd.data.Profile
import io.binnacle.obd.obd.Channel
import io.binnacle.obd.obd.Pids

/** Derived (computed) channels and the unified lookup for PID, derived and custom channels. */
object Channels {
    private val gearFmt: (Double) -> String = { v -> if (v.isNaN()) "–" else if (v >= 10) "${(v - 10).toInt()}L" else if (v < 1) "N" else v.toInt().toString() }

    val derived = listOf(
        Channel("X:SPEED", "Speed (tire corrected)", "Speed", "km/h", 0.0, 180.0),
        Channel("ATRV", "Battery voltage (adapter)", "Battery", "V", 10.0, 16.0),
        Channel("X:MPG", "Instant fuel economy", "Economy", "MPG", 0.0, 40.0),
        Channel("X:AVGMPG", "Trip average economy", "Trip avg", "MPG", 0.0, 40.0),
        Channel("X:FUELRATE", "Fuel flow (calculated)", "Fuel flow", "L/h", 0.0, 40.0),
        Channel("X:FUELUSED", "Trip fuel used", "Used", "L", 0.0, 80.0),
        Channel("X:RANGE", "Estimated range", "Range", "km", 0.0, 800.0),
        Channel("X:GEAR", "Estimated gear", "Gear", "", 0.0, 6.0, gearFmt),
        Channel("X:VAC", "Manifold vacuum", "Vacuum", "kPa", 0.0, 100.0),
        Channel("X:MAF", "Air flow (calculated)", "Air flow", "g/s", 0.0, 250.0),
        Channel("X:HP", "Estimated power", "Power", "hp", 0.0, 300.0),
        Channel("X:ACCEL", "Longitudinal acceleration", "Accel", "g", -1.0, 1.0),
        Channel("X:GPSSPD", "GPS speed", "GPS spd", "km/h", 0.0, 180.0),
        Channel("X:ALT", "GPS altitude", "Altitude", "m", 0.0, 4000.0),
        Channel("X:HEAD", "GPS heading", "Heading", "°", 0.0, 360.0),
        Channel("X:SCORE", "Trip driving score", "Score", "", 0.0, 100.0),
    ).associateBy { it.key }

    fun get(key: String, p: Profile?): Channel? {
        derived[key]?.let { return it }
        Pids.channels[key]?.let { return it }
        p?.customPids?.firstOrNull { it.key == key }?.let { return Channel(it.key, it.name, it.short.ifBlank { it.name }, it.unit, it.min, it.max) }
        return null
    }

    /** Channels available given the PIDs the vehicle supports. */
    fun available(supported: Set<Int>, p: Profile?): List<Channel> {
        val pidCh = Pids.all.filter { it.pid in supported }.flatMap { it.channels }
        val custom = p?.customPids?.map { Channel(it.key, it.name, it.short.ifBlank { it.name }, it.unit, it.min, it.max) } ?: emptyList()
        return derived.values.toList() + pidCh + custom
    }
}

object Units {
    data class Shown(val value: Double, val unit: String, val min: Double, val max: Double)

    fun convert(unit: String, v: Double, imperial: Boolean): Pair<Double, String> {
        if (!imperial) return when (unit) { "MPG" -> (if (v > 0.1) 235.215 / v else 0.0) to "L/100" else -> v to unit }
        return when (unit) {
            "km/h" -> v * 0.621371 to "mph"
            "km" -> v * 0.621371 to "mi"
            "°C" -> v * 9 / 5 + 32 to "°F"
            "kPa" -> v * 0.145038 to "psi"
            "L/h" -> v * 0.264172 to "gal/h"
            "L" -> v * 0.264172 to "gal"
            "m" -> v * 3.28084 to "ft"
            "Nm" -> v * 0.737562 to "lb·ft"
            "Pa" -> v * 0.00401463 to "inH₂O"
            else -> v to unit
        }
    }

    fun shown(ch: Channel, v: Double, imperial: Boolean): Shown {
        val (cv, u) = convert(ch.unit, v, imperial)
        var mn = convert(ch.unit, ch.min, imperial).first
        var mx = convert(ch.unit, ch.max, imperial).first
        if (ch.unit == "MPG" && !imperial) { mn = 0.0; mx = 30.0 }
        return Shown(cv, u, minOf(mn, mx), maxOf(mn, mx))
    }

    fun format(ch: Channel, v: Double?, imperial: Boolean): String {
        if (v == null || v.isNaN()) return "–"
        ch.fmt?.let { return it(v) }
        val s = shown(ch, v, imperial)
        return num(s.value)
    }

    fun num(v: Double): String = when {
        v.isNaN() -> "–"
        kotlin.math.abs(v) >= 1000 -> "%.0f".format(v)
        kotlin.math.abs(v) >= 100 -> "%.0f".format(v)
        kotlin.math.abs(v) >= 10 -> "%.1f".format(v)
        else -> "%.2f".format(v)
    }

    fun dist(m: Double, imperial: Boolean) = if (imperial) "%.1f mi".format(m / 1609.344) else "%.1f km".format(m / 1000)
    fun speed(kph: Double, imperial: Boolean) = if (imperial) "%.0f mph".format(kph * 0.621371) else "%.0f km/h".format(kph)
    fun fuel(l: Double, imperial: Boolean) = if (imperial) "%.2f gal".format(l * 0.264172) else "%.1f L".format(l)
    fun economy(mpg: Double, imperial: Boolean) = if (mpg.isNaN() || mpg <= 0) "–" else if (imperial) "%.1f mpg".format(mpg) else "%.1f L/100km".format(235.215 / mpg)
    fun temp(c: Double, imperial: Boolean) = if (imperial) "%.0f°F".format(c * 9 / 5 + 32) else "%.0f°C".format(c)
    fun duration(s: Double): String {
        val t = s.toLong(); val h = t / 3600; val m = (t % 3600) / 60; val sec = t % 60
        return if (h > 0) "%dh %02dm".format(h, m) else "%dm %02ds".format(m, sec)
    }
}
