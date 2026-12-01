package io.binnacle.obd.obd

object Dtc {
    fun decode(a: Int, b: Int): String? {
        if (a == 0 && b == 0) return null
        val sys = "PCBU"[(a shr 6) and 3]
        return "%c%d%X%02X".format(sys, (a shr 4) and 3, a and 0x0F, b)
    }

    /** Parse a mode 03/07/0A payload ("43 [count] AA BB ...") into DTC strings. */
    fun parseList(data: IntArray, can: Boolean): List<String> {
        if (data.isEmpty()) return emptyList()
        // On CAN the byte after the SID is the DTC count; legacy has no count byte.
        val start = if (can) 2 else 1
        val out = mutableListOf<String>()
        var i = start
        while (i + 1 < data.size) { decode(data[i], data[i + 1])?.let { out += it }; i += 2 }
        return out.distinct()
    }

    fun describe(code: String): String {
        Codes.map[code]?.let { return it }
        if (code.length != 5) return "Unknown"
        val n = code.substring(1).toIntOrNull(16) ?: return "Unknown"
        val sys = code[0]
        val manuf = code[1] == '1' || code[1] == '3' && sys == 'P' && code[2] < '4'
        // Misfire P0301-P0312
        if (code.startsWith("P030")) return "Cylinder ${code.last().digitToInt(16)} misfire detected"
        if (code.startsWith("P031") && code[4] in '0'..'2') return "Cylinder ${10 + code[4].digitToInt()} misfire detected"
        val group = when (sys) {
            'P' -> when ((n shr 8) and 0xF) {
                0x0, 0x1 -> "Fuel and air metering"
                0x2 -> "Fuel and air metering (injector circuit)"
                0x3 -> "Ignition system or misfire"
                0x4 -> "Auxiliary emission controls"
                0x5 -> "Vehicle speed, idle control, auxiliary inputs"
                0x6 -> "Computer and output circuits"
                0x7, 0x8, 0x9 -> "Transmission"
                0xA -> "Hybrid propulsion"
                else -> "Powertrain"
            }
            'C' -> "Chassis (ABS / traction / steering)"
            'B' -> "Body (airbags / climate / lighting)"
            else -> "Network / communication"
        }
        return (if (manuf) "Manufacturer specific – " else "") + group
    }
}

object Readiness {
    data class Monitor(val name: String, val supported: Boolean, val complete: Boolean)
    data class Status(val mil: Boolean, val dtcCount: Int, val diesel: Boolean, val monitors: List<Monitor>)

    fun decode(d: IntArray): Status? {
        if (d.size < 4) return null
        val a = d[0]; val b = d[1]; val c = d[2]; val dd = d[3]
        val diesel = b and 0x08 != 0
        val mons = mutableListOf(
            Monitor("Misfire", b and 0x01 != 0, b and 0x10 == 0),
            Monitor("Fuel system", b and 0x02 != 0, b and 0x20 == 0),
            Monitor("Components", b and 0x04 != 0, b and 0x40 == 0),
        )
        val names = if (diesel) listOf("NMHC catalyst", "NOx/SCR aftertreatment", "-", "Boost pressure", "-", "Exhaust gas sensor", "PM filter", "EGR/VVT")
        else listOf("Catalyst", "Heated catalyst", "Evaporative system", "Secondary air", "A/C refrigerant", "O2 sensor", "O2 sensor heater", "EGR/VVT system")
        for (i in 0 until 8) if (names[i] != "-") mons += Monitor(names[i], c shr i and 1 != 0, dd shr i and 1 == 0)
        return Status(a and 0x80 != 0, a and 0x7F, diesel, mons)
    }
}

/** Mode 06 on-board monitoring test results (CAN format). */
object Mode06 {
    data class Test(val mid: Int, val tid: Int, val uasid: Int, val value: Double, val min: Double, val max: Double, val unit: String) {
        val passed get() = value in min..max
    }

    fun midName(mid: Int): String = when (mid) {
        in 0x01..0x10 -> "O2 sensor B${(mid - 1) / 4 + 1}S${(mid - 1) % 4 + 1}"
        0x21 -> "Catalyst B1"; 0x22 -> "Catalyst B2"; 0x23 -> "Catalyst B3"; 0x24 -> "Catalyst B4"
        0x31 -> "EGR monitor B1"; 0x32 -> "EGR monitor B2"
        0x35 -> "VVT monitor B1"; 0x36 -> "VVT monitor B2"
        0x39 -> "EVAP (cap off / 0.150\")"; 0x3A -> "EVAP (0.090\")"; 0x3B -> "EVAP (0.040\")"; 0x3C -> "EVAP (0.020\")"; 0x3D -> "Purge flow"
        in 0x41..0x50 -> "O2 heater B${(mid - 0x41) / 4 + 1}S${(mid - 0x41) % 4 + 1}"
        in 0x61..0x64 -> "Heated catalyst B${mid - 0x60}"
        in 0x71..0x74 -> "Secondary air ${mid - 0x70}"
        0x81 -> "Fuel system B1"; 0x82 -> "Fuel system B2"; 0x83 -> "Fuel system B3"; 0x84 -> "Fuel system B4"
        0x85 -> "Boost pressure B1"; 0x86 -> "Boost pressure B2"
        0x90 -> "NOx absorber B1"; 0x91 -> "NOx absorber B2"; 0x98 -> "NOx catalyst B1"; 0x99 -> "NOx catalyst B2"
        0xA1 -> "Misfire – general"
        in 0xA2..0xAD -> "Misfire – cylinder ${mid - 0xA1}"
        0xB0 -> "PM filter B1"; 0xB1 -> "PM filter B2"
        else -> "Monitor 0x%02X".format(mid)
    }

    fun tidName(mid: Int, tid: Int): String = when {
        mid in 0xA1..0xAD && tid == 0x0B -> "Misfires (avg last 10 cycles)"
        mid in 0xA1..0xAD && tid == 0x0C -> "Misfires (last/current cycle)"
        tid == 0x01 -> "Rich→lean threshold"; tid == 0x02 -> "Lean→rich threshold"
        tid == 0x05 -> "Rich→lean switch time"; tid == 0x06 -> "Lean→rich switch time"
        tid == 0x07 -> "Min sensor voltage"; tid == 0x08 -> "Max sensor voltage"
        tid == 0x09 -> "Time between transitions"
        else -> "Test 0x%02X".format(tid)
    }

    /** Scale per SAE J1979 unit and scaling ID (subset; unknown IDs show raw). */
    private fun scale(uasid: Int, raw: Int): Pair<Double, String> {
        val s = if (raw >= 32768) raw - 65536 else raw
        return when (uasid) {
            0x01 -> raw.toDouble() to ""
            0x02 -> raw * 0.1 to ""
            0x03 -> raw * 0.01 to ""
            0x04 -> raw * 0.001 to ""
            0x05 -> raw * 0.0000305 to ""
            0x06 -> raw * 0.000305 to ""
            0x07 -> raw * 0.25 to "rpm"
            0x08 -> raw * 0.01 to "km/h"
            0x09 -> raw.toDouble() to "km/h"
            0x0A -> raw * 0.122 to "mV"
            0x0B -> raw * 0.001 to "V"
            0x0C -> raw * 0.01 to "V"
            0x0D -> raw * 0.00390625 to "mA"
            0x0E -> raw * 0.001 to "A"
            0x0F -> raw * 0.01 to "A"
            0x10 -> raw.toDouble() to "ms"
            0x11 -> raw * 100.0 to "ms"
            0x12 -> raw.toDouble() to "s"
            0x13 -> raw.toDouble() to "mΩ"
            0x14 -> raw.toDouble() to "Ω"
            0x15 -> raw.toDouble() to "kΩ"
            0x16 -> raw * 0.1 - 40 to "°C"
            0x17 -> raw * 0.01 to "kPa"
            0x18 -> raw * 0.0117 to "kPa"
            0x19 -> raw * 0.079 to "kPa"
            0x1A -> raw.toDouble() to "kPa"
            0x1B -> raw * 10.0 to "kPa"
            0x1C -> raw * 0.01 to "°"
            0x1D -> raw * 0.5 to "°"
            0x1E -> raw * 0.0000305 to "λ"
            0x1F -> raw * 0.05 to "AFR"
            0x20 -> raw * 0.0039062 to ""
            0x21 -> raw.toDouble() to "mHz"
            0x22 -> raw.toDouble() to "Hz"
            0x23 -> raw.toDouble() to "kHz"
            0x24 -> raw.toDouble() to "counts"
            0x25 -> raw.toDouble() to "km"
            0x26 -> raw * 0.1 to "mV/ms"
            0x27 -> raw * 0.01 to "g/s"
            0x28 -> raw.toDouble() to "g/s"
            0x29 -> raw * 0.25 to "Pa/s"
            0x2A -> raw * 0.001 to "kg/h"
            0x2B -> raw.toDouble() to "switches"
            0x2C -> raw * 0.01 to "g/cyl"
            0x2D -> raw * 0.01 to "mg/stroke"
            0x2E -> raw.toDouble() to "bool"
            0x2F -> raw * 0.01 to "%"
            0x30 -> raw * 0.001526 to "%"
            0x31 -> raw * 0.001 to "L"
            0x32 -> raw * 0.0000305 to "in"
            0x33 -> raw * 0.00024414 to "λ"
            0x34 -> raw.toDouble() to "min"
            0x35 -> raw * 10.0 to "ms"
            0x36 -> raw * 0.01 to "g"
            0x37 -> raw * 0.1 to "g"
            0x38 -> raw.toDouble() to "g"
            0x39 -> raw * 0.01 - 327.68 to "%"
            0x3A -> raw * 0.001 to "g"
            0x3B -> raw * 0.01 to "g"
            0x3C -> raw * 0.1 to "µs"
            0x3D -> raw * 0.01 to "mA"
            0x3E -> raw * 0.00006103516 to "mm²"
            0x3F -> raw * 0.01 to "L"
            0x40 -> raw.toDouble() to "ppm"
            0x41 -> raw * 0.01 to "µA"
            0x81 -> s.toDouble() to ""
            0x82 -> s * 0.1 to ""
            0x83 -> s * 0.01 to ""
            0x84 -> s * 0.001 to ""
            0x85 -> s * 0.0000305 to ""
            0x86 -> s * 0.000305 to ""
            0x8A -> s * 0.122 to "mV"
            0x8B -> s * 0.001 to "V"
            0x8C -> s * 0.01 to "V"
            0x8D -> s * 0.00390625 to "mA"
            0x8E -> s * 0.001 to "A"
            0x90 -> s.toDouble() to "ms"
            0x96 -> s * 0.1 to "°C"
            0x99 -> s * 0.1 to "kPa"
            0x9C -> s * 0.01 to "°"
            0x9D -> s * 0.5 to "°"
            0xA8 -> s.toDouble() to "g/s"
            0xA9 -> s * 0.25 to "Pa/s"
            0xAD -> s * 0.01 to "mg/stroke"
            0xAE -> s * 0.1 to "mg/stroke"
            0xAF -> s * 0.01 to "%"
            0xB0 -> s * 0.003052 to "%"
            0xB1 -> s * 2.0 to "mV/s"
            0xFC -> s * 0.01 to "kPa"
            0xFD -> s * 0.001 to "kPa"
            0xFE -> s * 0.25 to "Pa"
            else -> raw.toDouble() to "(raw)"
        }
    }

    fun parse(data: IntArray): List<Test> {
        // 46 MID TID UASID VH VL MINH MINL MAXH MAXL [repeat MID TID ...]
        val out = mutableListOf<Test>()
        var i = 1
        while (i + 8 < data.size) {
            val mid = data[i]; val tid = data[i + 1]; val u = data[i + 2]
            val (v, unit) = scale(u, data[i + 3] * 256 + data[i + 4])
            val (mn, _) = scale(u, data[i + 5] * 256 + data[i + 6])
            val (mx, _) = scale(u, data[i + 7] * 256 + data[i + 8])
            out += Test(mid, tid, u, v, mn, mx, unit)
            i += 9
        }
        return out
    }
}
