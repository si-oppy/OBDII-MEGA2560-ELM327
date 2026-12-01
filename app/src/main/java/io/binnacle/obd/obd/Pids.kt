package io.binnacle.obd.obd

/**
 * A single numeric value produced by a PID. Most PIDs produce one channel; some
 * (O2 sensors, multi-sensor temps, torque maps) produce several.
 * Keys look like "010C" or "0114.1" (second value of PID 0x14).
 */
data class Channel(
    val key: String,
    val name: String,
    val short: String,
    val unit: String,
    val min: Double,
    val max: Double,
    val fmt: ((Double) -> String)? = null,
)

class Pid(
    val pid: Int,
    val name: String,
    /** Expected data byte count (after "41 PP"); -1 = variable / unknown. */
    val bytes: Int,
    val channels: List<Channel>,
    val decode: ((IntArray) -> DoubleArray?)?,
) {
    val hex: String get() = "%02X".format(pid)
}

object Pids {
    private fun a(d: IntArray) = d.getOrElse(0) { 0 }
    private fun b(d: IntArray) = d.getOrElse(1) { 0 }
    private fun c(d: IntArray) = d.getOrElse(2) { 0 }
    private fun dd(d: IntArray) = d.getOrElse(3) { 0 }
    private fun ab(d: IntArray) = a(d) * 256 + b(d)
    private fun cd(d: IntArray) = c(d) * 256 + dd(d)

    private val list = mutableListOf<Pid>()
    val byPid: Map<Int, Pid> by lazy { list.associateBy { it.pid } }
    val all: List<Pid> get() = list

    /** Every channel indexed by key. */
    val channels: Map<String, Channel> by lazy {
        list.flatMap { it.channels }.associateBy { it.key }
    }

    private fun key(pid: Int, idx: Int = 0) = if (idx == 0) "01%02X".format(pid) else "01%02X.%d".format(pid, idx)

    private fun single(
        pid: Int, name: String, short: String, unit: String, bytes: Int,
        min: Double, max: Double, fmt: ((Double) -> String)? = null, f: (IntArray) -> Double,
    ) {
        list += Pid(pid, name, bytes, listOf(Channel(key(pid), name, short, unit, min, max, fmt))) { d -> doubleArrayOf(f(d)) }
    }

    private fun multi(pid: Int, name: String, bytes: Int, chans: List<Triple<String, String, String>>, ranges: List<Pair<Double, Double>>, f: (IntArray) -> DoubleArray?) {
        val cs = chans.mapIndexed { i, (n, s, u) -> Channel(key(pid, i), n, s, u, ranges[i].first, ranges[i].second) }
        list += Pid(pid, name, bytes, cs, f)
    }

    private fun raw(pid: Int, name: String, bytes: Int = -1) {
        list += Pid(pid, name, bytes, emptyList(), null)
    }

    private val fuelSys = mapOf(
        0 to "Off", 1 to "Open loop (cold)", 2 to "Closed loop", 4 to "Open loop (load/decel)",
        8 to "Open loop (fault)", 16 to "Closed loop (fault)",
    )
    private val obdStd = mapOf(
        1 to "OBD-II (CARB)", 2 to "OBD (EPA)", 3 to "OBD + OBD-II", 4 to "OBD-I", 5 to "Not OBD",
        6 to "EOBD", 7 to "EOBD + OBD-II", 8 to "EOBD + OBD", 9 to "EOBD + OBD + OBD-II", 10 to "JOBD",
        11 to "JOBD + OBD-II", 12 to "JOBD + EOBD", 13 to "JOBD + EOBD + OBD-II", 17 to "EMD", 18 to "EMD+",
        19 to "HD OBD-C", 20 to "HD OBD", 21 to "WWH OBD", 23 to "HD EOBD-I", 25 to "HD EOBD-II",
        28 to "Brazil OBD 1", 29 to "Brazil OBD 2", 30 to "KOBD", 31 to "IOBD I", 32 to "IOBD II", 33 to "HD EOBD-VI",
    )
    private val fuelType = mapOf(
        0 to "N/A", 1 to "Gasoline", 2 to "Methanol", 3 to "Ethanol", 4 to "Diesel", 5 to "LPG", 6 to "CNG",
        7 to "Propane", 8 to "Electric", 9 to "Bifuel gasoline", 10 to "Bifuel methanol", 11 to "Bifuel ethanol",
        12 to "Bifuel LPG", 13 to "Bifuel CNG", 14 to "Bifuel propane", 15 to "Bifuel electric",
        16 to "Bifuel gas/electric", 17 to "Hybrid gasoline", 18 to "Hybrid ethanol", 19 to "Hybrid diesel",
        20 to "Hybrid electric", 21 to "Hybrid mixed", 22 to "Hybrid regenerative", 23 to "Bifuel diesel",
    )
    private val secAir = mapOf(1 to "Upstream", 2 to "Downstream of cat", 4 to "Outside air/off", 8 to "Pump on (diag)")

    private fun enumFmt(m: Map<Int, String>): (Double) -> String = { v -> m[v.toInt()] ?: "Code ${v.toInt()}" }
    private fun signed16(v: Int) = if (v >= 32768) v - 65536 else v

    init {
        val pct = "%"
        single(0x03, "Fuel system status", "FuelSys", "", 2, 0.0, 16.0, enumFmt(fuelSys)) { a(it).toDouble() }
        single(0x04, "Calculated engine load", "Load", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x05, "Engine coolant temperature", "Coolant", "°C", 1, -40.0, 130.0) { a(it) - 40.0 }
        single(0x06, "Short term fuel trim B1", "STFT1", pct, 1, -25.0, 25.0) { (a(it) - 128) * 100.0 / 128 }
        single(0x07, "Long term fuel trim B1", "LTFT1", pct, 1, -25.0, 25.0) { (a(it) - 128) * 100.0 / 128 }
        single(0x08, "Short term fuel trim B2", "STFT2", pct, 1, -25.0, 25.0) { (a(it) - 128) * 100.0 / 128 }
        single(0x09, "Long term fuel trim B2", "LTFT2", pct, 1, -25.0, 25.0) { (a(it) - 128) * 100.0 / 128 }
        single(0x0A, "Fuel pressure (gauge)", "FuelP", "kPa", 1, 0.0, 765.0) { a(it) * 3.0 }
        single(0x0B, "Intake manifold pressure", "MAP", "kPa", 1, 0.0, 255.0) { a(it).toDouble() }
        single(0x0C, "Engine RPM", "RPM", "rpm", 2, 0.0, 7000.0) { ab(it) / 4.0 }
        single(0x0D, "Vehicle speed", "Speed", "km/h", 1, 0.0, 200.0) { a(it).toDouble() }
        single(0x0E, "Timing advance", "Timing", "°", 1, -64.0, 64.0) { a(it) / 2.0 - 64 }
        single(0x0F, "Intake air temperature", "IAT", "°C", 1, -40.0, 100.0) { a(it) - 40.0 }
        single(0x10, "Mass air flow rate", "MAF", "g/s", 2, 0.0, 300.0) { ab(it) / 100.0 }
        single(0x11, "Throttle position", "Throttle", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x12, "Commanded secondary air", "SecAir", "", 1, 0.0, 8.0, enumFmt(secAir)) { a(it).toDouble() }
        raw(0x13, "O2 sensors present (2 banks)", 1)
        for (i in 0 until 8) {
            val bank = i / 4 + 1; val s = i % 4 + 1
            multi(0x14 + i, "O2 B${bank}S$s voltage / trim", 2,
                listOf(Triple("O2 B${bank}S$s voltage", "O2 B${bank}S$s", "V"), Triple("O2 B${bank}S$s fuel trim", "O2T B${bank}S$s", pct)),
                listOf(0.0 to 1.275, -100.0 to 100.0)) { d ->
                doubleArrayOf(a(d) / 200.0, if (b(d) == 0xFF) Double.NaN else (b(d) - 128) * 100.0 / 128)
            }
        }
        single(0x1C, "OBD standard", "OBDStd", "", 1, 0.0, 255.0, enumFmt(obdStd)) { a(it).toDouble() }
        raw(0x1D, "O2 sensors present (4 banks)", 1)
        single(0x1E, "PTO / auxiliary input", "PTO", "", 1, 0.0, 1.0, { if (it > 0) "Active" else "Off" }) { (a(it) and 1).toDouble() }
        single(0x1F, "Run time since engine start", "RunTime", "s", 2, 0.0, 65535.0) { ab(it).toDouble() }
        single(0x21, "Distance with MIL on", "MILDist", "km", 2, 0.0, 65535.0) { ab(it).toDouble() }
        single(0x22, "Fuel rail pressure (rel. vacuum)", "FRP", "kPa", 2, 0.0, 5177.0) { ab(it) * 0.079 }
        single(0x23, "Fuel rail gauge pressure", "FRPg", "kPa", 2, 0.0, 655350.0) { ab(it) * 10.0 }
        for (i in 0 until 8) {
            val bank = i / 4 + 1; val s = i % 4 + 1
            multi(0x24 + i, "O2 B${bank}S$s lambda / voltage", 4,
                listOf(Triple("O2 B${bank}S$s lambda", "λ B${bank}S$s", "λ"), Triple("O2 B${bank}S$s WR voltage", "O2V B${bank}S$s", "V")),
                listOf(0.0 to 2.0, 0.0 to 8.0)) { d -> doubleArrayOf(ab(d) * 2.0 / 65536, cd(d) * 8.0 / 65536) }
        }
        single(0x2C, "Commanded EGR", "EGR", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x2D, "EGR error", "EGRErr", pct, 1, -100.0, 100.0) { a(it) * 100.0 / 128 - 100 }
        single(0x2E, "Commanded evaporative purge", "Purge", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x2F, "Fuel tank level", "Fuel", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x30, "Warm-ups since codes cleared", "WarmUps", "", 1, 0.0, 255.0) { a(it).toDouble() }
        single(0x31, "Distance since codes cleared", "ClrDist", "km", 2, 0.0, 65535.0) { ab(it).toDouble() }
        single(0x32, "Evap system vapor pressure", "EvapP", "Pa", 2, -8192.0, 8192.0) { signed16(ab(it)) / 4.0 }
        single(0x33, "Barometric pressure", "Baro", "kPa", 1, 0.0, 255.0) { a(it).toDouble() }
        for (i in 0 until 8) {
            val bank = i / 4 + 1; val s = i % 4 + 1
            multi(0x34 + i, "O2 B${bank}S$s lambda / current", 4,
                listOf(Triple("O2 B${bank}S$s lambda (I)", "λI B${bank}S$s", "λ"), Triple("O2 B${bank}S$s current", "O2mA B${bank}S$s", "mA")),
                listOf(0.0 to 2.0, -128.0 to 128.0)) { d -> doubleArrayOf(ab(d) * 2.0 / 65536, cd(d) / 256.0 - 128) }
        }
        single(0x3C, "Catalyst temp B1S1", "CatB1S1", "°C", 2, -40.0, 1000.0) { ab(it) / 10.0 - 40 }
        single(0x3D, "Catalyst temp B2S1", "CatB2S1", "°C", 2, -40.0, 1000.0) { ab(it) / 10.0 - 40 }
        single(0x3E, "Catalyst temp B1S2", "CatB1S2", "°C", 2, -40.0, 1000.0) { ab(it) / 10.0 - 40 }
        single(0x3F, "Catalyst temp B2S2", "CatB2S2", "°C", 2, -40.0, 1000.0) { ab(it) / 10.0 - 40 }
        raw(0x41, "Monitor status this drive cycle", 4)
        single(0x42, "Control module voltage", "ECU V", "V", 2, 0.0, 18.0) { ab(it) / 1000.0 }
        single(0x43, "Absolute load", "AbsLoad", pct, 2, 0.0, 400.0) { ab(it) * 100.0 / 255 }
        single(0x44, "Commanded air-fuel equivalence", "CmdλAFR", "λ", 2, 0.0, 2.0) { ab(it) * 2.0 / 65536 }
        single(0x45, "Relative throttle position", "RelThr", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x46, "Ambient air temperature", "Ambient", "°C", 1, -40.0, 60.0) { a(it) - 40.0 }
        single(0x47, "Absolute throttle position B", "ThrB", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x48, "Absolute throttle position C", "ThrC", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x49, "Accelerator pedal position D", "PedalD", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x4A, "Accelerator pedal position E", "PedalE", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x4B, "Accelerator pedal position F", "PedalF", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x4C, "Commanded throttle actuator", "CmdThr", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x4D, "Time run with MIL on", "MILTime", "min", 2, 0.0, 65535.0) { ab(it).toDouble() }
        single(0x4E, "Time since codes cleared", "ClrTime", "min", 2, 0.0, 65535.0) { ab(it).toDouble() }
        multi(0x4F, "Maximum values", 4,
            listOf(Triple("Max equivalence ratio", "MaxΛ", ""), Triple("Max O2 voltage", "MaxO2V", "V"), Triple("Max O2 current", "MaxO2I", "mA"), Triple("Max MAP", "MaxMAP", "kPa")),
            listOf(0.0 to 255.0, 0.0 to 255.0, 0.0 to 255.0, 0.0 to 2550.0)) { d -> doubleArrayOf(a(d).toDouble(), b(d).toDouble(), c(d).toDouble(), dd(d) * 10.0) }
        single(0x50, "Maximum MAF rate", "MaxMAF", "g/s", 4, 0.0, 2550.0) { a(it) * 10.0 }
        single(0x51, "Fuel type", "FuelType", "", 1, 0.0, 23.0, enumFmt(fuelType)) { a(it).toDouble() }
        single(0x52, "Ethanol fuel %", "Ethanol", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x53, "Absolute evap vapor pressure", "AbsEvap", "kPa", 2, 0.0, 327.675) { ab(it) / 200.0 }
        single(0x54, "Evap vapor pressure (wide)", "EvapP2", "Pa", 2, -32767.0, 32768.0) { signed16(ab(it)).toDouble() }
        for ((p, n) in listOf(0x55 to "Short term secondary O2 trim", 0x56 to "Long term secondary O2 trim", 0x57 to "Short term secondary O2 trim", 0x58 to "Long term secondary O2 trim")) {
            val banks = if (p <= 0x56) "B1" to "B3" else "B2" to "B4"
            multi(p, "$n ${banks.first}/${banks.second}", 2,
                listOf(Triple("$n ${banks.first}", "O2Trim ${banks.first}", pct), Triple("$n ${banks.second}", "O2Trim ${banks.second}", pct)),
                listOf(-100.0 to 100.0, -100.0 to 100.0)) { d -> doubleArrayOf((a(d) - 128) * 100.0 / 128, (b(d) - 128) * 100.0 / 128) }
        }
        single(0x59, "Fuel rail absolute pressure", "FRPAbs", "kPa", 2, 0.0, 655350.0) { ab(it) * 10.0 }
        single(0x5A, "Relative accelerator pedal", "RelPedal", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x5B, "Hybrid battery remaining", "HybBatt", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x5C, "Engine oil temperature", "OilTemp", "°C", 1, -40.0, 160.0) { a(it) - 40.0 }
        single(0x5D, "Fuel injection timing", "InjTiming", "°", 2, -210.0, 302.0) { ab(it) / 128.0 - 210 }
        single(0x5E, "Engine fuel rate", "FuelRate", "L/h", 2, 0.0, 50.0) { ab(it) / 20.0 }
        raw(0x5F, "Emission requirements", 1)
        single(0x61, "Driver demand torque", "DmdTq", pct, 1, -125.0, 130.0) { a(it) - 125.0 }
        single(0x62, "Actual engine torque", "ActTq", pct, 1, -125.0, 130.0) { a(it) - 125.0 }
        single(0x63, "Engine reference torque", "RefTq", "Nm", 2, 0.0, 65535.0) { ab(it).toDouble() }
        multi(0x64, "Engine percent torque data", 5,
            listOf(Triple("Torque idle", "TqIdle", pct), Triple("Torque point 1", "TqP1", pct), Triple("Torque point 2", "TqP2", pct), Triple("Torque point 3", "TqP3", pct), Triple("Torque point 4", "TqP4", pct)),
            List(5) { -125.0 to 130.0 }) { d -> DoubleArray(5) { (d.getOrElse(it) { 125 }) - 125.0 } }
        raw(0x65, "Auxiliary I/O supported", 2)
        multi(0x66, "MAF sensor A/B", 5, listOf(Triple("MAF sensor A", "MAF A", "g/s"), Triple("MAF sensor B", "MAF B", "g/s")),
            listOf(0.0 to 2048.0, 0.0 to 2048.0)) { d -> doubleArrayOf(if (a(d) and 1 != 0) (b(d) * 256 + c(d)) / 32.0 else Double.NaN, if (a(d) and 2 != 0) (dd(d) * 256 + d.getOrElse(4) { 0 }) / 32.0 else Double.NaN) }
        multi(0x67, "Coolant temp sensors", 3, listOf(Triple("Coolant sensor 1", "ECT1", "°C"), Triple("Coolant sensor 2", "ECT2", "°C")),
            listOf(-40.0 to 215.0, -40.0 to 215.0)) { d -> doubleArrayOf(if (a(d) and 1 != 0) b(d) - 40.0 else Double.NaN, if (a(d) and 2 != 0) c(d) - 40.0 else Double.NaN) }
        multi(0x68, "Intake air temp sensors", 3, listOf(Triple("IAT sensor 1", "IAT1", "°C"), Triple("IAT sensor 2", "IAT2", "°C")),
            listOf(-40.0 to 215.0, -40.0 to 215.0)) { d -> doubleArrayOf(if (a(d) and 1 != 0) b(d) - 40.0 else Double.NaN, if (a(d) and 2 != 0) c(d) - 40.0 else Double.NaN) }
        raw(0x69, "Commanded / actual EGR", 7)
        raw(0x6A, "Diesel intake air flow control", 5)
        raw(0x6B, "EGR temperature", 5)
        raw(0x6C, "Throttle actuator control", 5)
        raw(0x6D, "Fuel pressure control", 6)
        raw(0x6E, "Injection pressure control", 5)
        multi(0x6F, "Turbo compressor inlet pressure", 3, listOf(Triple("Turbo inlet pressure A", "TurboInA", "kPa"), Triple("Turbo inlet pressure B", "TurboInB", "kPa")),
            listOf(0.0 to 255.0, 0.0 to 255.0)) { d -> doubleArrayOf(if (a(d) and 1 != 0) b(d).toDouble() else Double.NaN, if (a(d) and 2 != 0) c(d).toDouble() else Double.NaN) }
        raw(0x70, "Boost pressure control", 9)
        raw(0x71, "Variable geometry turbo control", 5)
        raw(0x72, "Wastegate control", 5)
        raw(0x73, "Exhaust pressure", 5)
        multi(0x74, "Turbocharger RPM", 5, listOf(Triple("Turbo A RPM", "TurboA", "rpm"), Triple("Turbo B RPM", "TurboB", "rpm")),
            listOf(0.0 to 200000.0, 0.0 to 200000.0)) { d -> doubleArrayOf((b(d) * 256 + c(d)).toDouble(), (dd(d) * 256 + d.getOrElse(4) { 0 }).toDouble()) }
        raw(0x75, "Turbocharger A temperature", 7)
        raw(0x76, "Turbocharger B temperature", 7)
        raw(0x77, "Charge air cooler temperature", 5)
        for ((p, bank) in listOf(0x78 to 1, 0x79 to 2)) {
            multi(p, "Exhaust gas temp bank $bank", 9, (1..4).map { Triple("EGT B${bank}S$it", "EGT B${bank}S$it", "°C") }, List(4) { -40.0 to 1000.0 }) { d ->
                DoubleArray(4) { i -> if (a(d) shr i and 1 != 0) (d.getOrElse(1 + i * 2) { 0 } * 256 + d.getOrElse(2 + i * 2) { 0 }) / 10.0 - 40 else Double.NaN }
            }
        }
        raw(0x7A, "DPF differential pressure B1", 7)
        raw(0x7B, "DPF differential pressure B2", 7)
        raw(0x7C, "Diesel particulate filter temp", 9)
        raw(0x7D, "NOx NTE control area status", 1)
        raw(0x7E, "PM NTE control area status", 1)
        multi(0x7F, "Engine run time (total/idle/PTO)", 13, listOf(Triple("Total engine run time", "EngTotal", "s"), Triple("Total idle run time", "EngIdle", "s"), Triple("Total PTO run time", "EngPTO", "s")),
            List(3) { 0.0 to 4.3e9 }) { d ->
            fun u32(o: Int) = ((d.getOrElse(o) { 0 }.toLong() shl 24) or (d.getOrElse(o + 1) { 0 }.toLong() shl 16) or (d.getOrElse(o + 2) { 0 }.toLong() shl 8) or d.getOrElse(o + 3) { 0 }.toLong()).toDouble()
            doubleArrayOf(if (a(d) and 1 != 0) u32(1) else Double.NaN, if (a(d) and 2 != 0) u32(5) else Double.NaN, if (a(d) and 4 != 0) u32(9) else Double.NaN)
        }
        raw(0x81, "Run time for AECD #1-#5", 21)
        raw(0x82, "Run time for AECD #6-#10", 21)
        raw(0x83, "NOx sensor", 5)
        single(0x84, "Manifold surface temperature", "ManifT", "°C", 1, -40.0, 215.0) { a(it) - 40.0 }
        raw(0x85, "NOx reagent system", 10)
        raw(0x86, "Particulate matter sensor", 5)
        multi(0x87, "Intake manifold absolute pressure", 5, listOf(Triple("MAP sensor A", "MAP A", "kPa"), Triple("MAP sensor B", "MAP B", "kPa")),
            listOf(0.0 to 2048.0, 0.0 to 2048.0)) { d -> doubleArrayOf(if (a(d) and 1 != 0) (b(d) * 256 + c(d)) / 32.0 else Double.NaN, if (a(d) and 2 != 0) (dd(d) * 256 + d.getOrElse(4) { 0 }) / 32.0 else Double.NaN) }
        raw(0x88, "SCR induce system", 13)
        raw(0x89, "Run time for AECD #11-#15", 41)
        raw(0x8A, "Run time for AECD #16-#20", 41)
        raw(0x8B, "Diesel aftertreatment", 7)
        raw(0x8C, "O2 sensor (wide range)", 17)
        single(0x8D, "Throttle position G", "ThrG", pct, 1, 0.0, 100.0) { a(it) * 100.0 / 255 }
        single(0x8E, "Engine friction percent torque", "FricTq", pct, 1, -125.0, 130.0) { a(it) - 125.0 }
        raw(0x8F, "PM sensor bank 1 & 2", 7)
        raw(0x90, "WWH-OBD vehicle OBD system info", 3)
        raw(0x91, "WWH-OBD ECU OBD system info", 5)
        raw(0x92, "Fuel system control", 2)
        raw(0x93, "WWH-OBD counters support", 3)
        raw(0x94, "NOx warning and inducement", 12)
        raw(0x98, "Exhaust gas temperature sensor", 9)
        raw(0x99, "Exhaust gas temperature sensor", 9)
        raw(0x9A, "Hybrid/EV system data", 6)
        raw(0x9B, "Diesel exhaust fluid sensor data", 4)
        raw(0x9C, "O2 sensor data", 17)
        single(0x9D, "Engine fuel rate (mass)", "FuelMass", "g/s", 4, 0.0, 1300.0) { ab(it) * 0.02 }
        single(0x9E, "Engine exhaust flow rate", "ExhFlow", "kg/h", 2, 0.0, 13107.0) { ab(it) * 0.2 }
        raw(0x9F, "Fuel system percentage use", 9)
        raw(0xA1, "NOx sensor corrected data", 9)
        single(0xA2, "Cylinder fuel rate", "CylFuel", "mg/st", 2, 0.0, 2048.0) { ab(it) / 32.0 }
        raw(0xA3, "Evap system vapor pressure", 9)
        multi(0xA4, "Transmission actual gear", 4, listOf(Triple("Transmission gear", "TransGear", ""), Triple("Transmission gear ratio", "GearRatio", ":1")),
            listOf(0.0 to 10.0, 0.0 to 10.0)) { d -> doubleArrayOf(if (a(d) and 2 != 0) (b(d) shr 4).toDouble() else Double.NaN, if (a(d) and 1 != 0) (c(d) * 256 + dd(d)) / 1000.0 else Double.NaN) }
        raw(0xA5, "Commanded DEF dosing", 4)
        single(0xA6, "Odometer", "Odometer", "km", 4, 0.0, 4.3e8) {
            ((a(it).toLong() shl 24) or (b(it).toLong() shl 16) or (c(it).toLong() shl 8) or dd(it).toLong()) / 10.0
        }
        raw(0xA7, "NOx sensor concentration 3/4", 4)
        raw(0xA8, "NOx sensor corrected concentration 3/4", 4)
        raw(0xA9, "ABS disable switch state", 2)
        raw(0xC3, "Fuel level input A/B", 2)
        raw(0xC4, "Exhaust particulate control system diagnostic time/count", 8)
        raw(0xC5, "Fuel pressure A and B", 5)
        raw(0xC6, "Byte 1 - particular control - driver inducement system status", 7)
        raw(0xC7, "Distance since reflash or module replacement", 2)
        raw(0xC8, "NOx control diagnostic and PM control diagnostic warning lamp status", 1)
    }

    /** PIDs 0x00, 0x20, ... that return support bitmasks. */
    val supportPids = (0..0xE0 step 0x20).toList()

    fun decodeSupport(base: Int, data: IntArray): List<Int> {
        val out = mutableListOf<Int>()
        for (i in 0 until 32) {
            val byte = data.getOrElse(i / 8) { 0 }
            if (byte and (0x80 shr (i % 8)) != 0) out += base + i + 1
        }
        return out
    }
}
