package io.binnacle.obd.obd

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** One ECU's reassembled response payload (starts with the response SID, e.g. 0x41). */
data class EcuResponse(val ecu: String, val data: IntArray) {
    val isNegative get() = data.isNotEmpty() && data[0] == 0x7F
}

class ElmException(msg: String) : Exception(msg)

/**
 * ELM327 protocol driver. Runs with headers on (ATH1) and spaces on (ATS1) so that
 * responses from multiple ECUs (e.g. ECM 7E8 and TCM 7E9 on a Wrangler) can be separated.
 */
class Elm327(val transport: Transport, private val log: (String) -> Unit = {}) {
    var version = ""; private set
    var protocolNumber = ""; private set
    var protocolName = ""; private set
    val isCan get() = protocolNumber.trimStart('A').let { it in setOf("6", "7", "8", "9", "A", "B", "C") }
    private val is29bit get() = protocolNumber.trimStart('A').let { it == "7" || it == "9" }
    private var currentHeader = ""

    /** Runs on the IO dispatcher so callers on the main thread never touch sockets directly. */
    suspend fun raw(cmd: String, timeoutMs: Long = 4000): String = withContext(Dispatchers.IO) { rawIo(cmd, timeoutMs) }

    private suspend fun rawIo(cmd: String, timeoutMs: Long): String {
        transport.clearInput()
        log("> $cmd")
        transport.write((cmd + "\r").toByteArray())
        val r = transport.readUntilPrompt(timeoutMs)
        val clean = r.replace("\r", "\n").lines().map { it.trim() }.filter { it.isNotEmpty() && it != cmd }.joinToString("\n")
        log(clean.ifEmpty { "(empty)" })
        return clean
    }

    suspend fun init(protocol: String = "0"): String {
        // Wake + reset. Some clones / Arduino bridges need a CR first to flush partial input.
        runCatching { transport.write("\r".toByteArray()); transport.readUntilPrompt(1500) }
        version = runCatching { raw("ATZ", 5000) }.getOrDefault("").lines().lastOrNull { it.contains("ELM", true) || it.isNotBlank() } ?: ""
        delay(500)
        for (c in listOf("ATE0", "ATL0", "ATS1", "ATH1")) raw(c)
        for (c in listOf("ATAT1", "ATST96", "ATSP$protocol")) runCatching { raw(c, 2500) }
        if (version.isBlank()) version = runCatching { raw("ATI", 2500) }.getOrDefault("ELM327")
        // Force the bus search now so later commands are fast.
        val probe = raw("0100", 15000)
        if (probe.contains("UNABLE TO CONNECT") || probe.contains("BUS INIT") && probe.contains("ERROR"))
            throw ElmException("Adapter connected ($version) but vehicle ECU did not respond (ignition on?)")
        protocolNumber = runCatching { raw("ATDPN", 2500).trim() }.getOrDefault("6")
        protocolName = runCatching { raw("ATDP", 2500).trim().removePrefix("AUTO, ") }.getOrDefault("AUTO")
        currentHeader = ""
        return probe
    }

    suspend fun setHeader(h: String) {
        if (h == currentHeader) return
        raw("ATSH$h")
        currentHeader = h
    }

    suspend fun resetHeader() {
        if (currentHeader.isEmpty()) return
        if (isCan) raw(if (is29bit) "ATSH18DB33F1" else "ATSH7DF") else raw("ATSH686AF1")
        currentHeader = ""
    }

    suspend fun voltage(): Double? = raw("ATRV").trim().removeSuffix("V").removeSuffix("v").toDoubleOrNull()

    /** Send an OBD request (hex string like "010C") and return reassembled payloads per ECU. */
    suspend fun request(cmd: String, timeoutMs: Long = 4000): List<EcuResponse> {
        val text = raw(cmd, timeoutMs)
        return parse(text, cmd)
    }

    fun parse(text: String, cmd: String = ""): List<EcuResponse> {
        val errors = listOf("NO DATA", "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "BUS BUSY", "FB ERROR", "DATA ERROR", "STOPPED", "?", "ERR")
        val lines = text.lines().map { it.trim() }.filter { l ->
            l.isNotEmpty() && !l.startsWith("SEARCHING") && !l.startsWith("BUS INIT") && errors.none { e -> l == e || l.startsWith(e) && e.length > 2 && l.length < 30 }
        }
        if (lines.isEmpty()) return emptyList()
        return if (isCan) parseCan(lines) else parseLegacy(lines, cmd)
    }

    /** Split a response line into tokens, coping with clones that ignore ATS1 (no spaces). */
    private fun tokens(l: String): List<String> {
        val t = l.split(' ').filter { it.isNotEmpty() }
        if (t.size > 1 || l.length < 6 || l.any { it !in "0123456789ABCDEFabcdef" }) return t
        return if (isCan) {
            val hl = if (is29bit) 8 else 3
            (if (is29bit) l.take(8).chunked(2) else listOf(l.take(3))) + l.drop(hl).chunked(2)
        } else l.chunked(2)
    }

    private fun parseCan(lines: List<String>): List<EcuResponse> {
        class Asm(var expected: Int, val buf: MutableList<Int>)
        val asm = linkedMapOf<String, Asm>()
        val done = mutableListOf<EcuResponse>()
        for (l in lines) {
            val t = tokens(l)
            if (t.isEmpty()) continue
            val headerLen = if (is29bit) 4 else 1
            if (t.size <= headerLen) continue
            val ecu = t.take(headerLen).joinToString("")
            val bytes = t.drop(headerLen).mapNotNull { it.toIntOrNull(16) }
            if (bytes.isEmpty()) continue
            val pci = bytes[0]
            when (pci shr 4) {
                0 -> done += EcuResponse(ecu, bytes.drop(1).take(pci and 0x0F).toIntArray())
                1 -> {
                    val len = ((pci and 0x0F) shl 8) or bytes.getOrElse(1) { 0 }
                    asm[ecu] = Asm(len, bytes.drop(2).toMutableList())
                }
                2 -> asm[ecu]?.buf?.addAll(bytes.drop(1))
            }
        }
        for ((ecu, a) in asm) done += EcuResponse(ecu, a.buf.take(a.expected).toIntArray())
        return done.sortedBy { it.ecu }
    }

    /** J1850 / ISO9141 / KWP: header is 3 bytes (prio, target, source), trailing checksum. */
    private fun parseLegacy(lines: List<String>, cmd: String): List<EcuResponse> {
        val per = linkedMapOf<String, MutableList<IntArray>>()
        for (l in lines) {
            val b = tokens(l).mapNotNull { it.toIntOrNull(16) }
            if (b.size < 5) continue
            val ecu = "%02X".format(b[2])
            per.getOrPut(ecu) { mutableListOf() } += b.subList(3, b.size - 1).toIntArray()
        }
        val mode = cmd.take(2).toIntOrNull(16) ?: 0
        return per.map { (ecu, frames) ->
            if (frames.size == 1) EcuResponse(ecu, frames[0]) else {
                val out = mutableListOf<Int>()
                frames.forEachIndexed { i, f ->
                    when (mode) {
                        0x03, 0x07, 0x0A -> { if (i == 0) out += f[0]; out += f.drop(1) }
                        0x09 -> { if (i == 0) out += f.take(2); out += f.drop(3) } // strip "49 PP nn"
                        else -> { if (i == 0) out += f.toList() else out += f.drop(2) }
                    }
                }
                EcuResponse(ecu, out.toIntArray())
            }
        }
    }

    /** Returns data bytes after "41 PP" for the first (lowest-address) ECU that answered. */
    suspend fun mode01(pid: Int): IntArray? {
        val r = request("01%02X".format(pid))
        return r.firstOrNull { it.data.size >= 2 && it.data[0] == 0x41 && it.data[1] == pid }?.data?.drop(2)?.toIntArray()
    }

    /**
     * Multi-PID request (CAN only, up to 6 PIDs). Returns pid -> data bytes.
     * Requires known byte lengths to split the combined payload.
     */
    suspend fun mode01Multi(pids: List<Int>): Map<Int, IntArray> {
        val cmd = "01" + pids.joinToString("") { "%02X".format(it) }
        val out = HashMap<Int, IntArray>()
        for (r in request(cmd)) {
            val d = r.data
            if (d.isEmpty() || d[0] != 0x41) continue
            var i = 1
            while (i < d.size) {
                val pid = d[i]
                val len = Pids.byPid[pid]?.bytes ?: -1
                if (len <= 0 || pid !in pids || i + 1 + len > d.size) break
                if (pid !in out) out[pid] = d.copyOfRange(i + 1, i + 1 + len)
                i += 1 + len
            }
        }
        return out
    }

    /** Supported PIDs for a "supported PIDs" style mode (01, 02 with frame, 06, 09). */
    suspend fun supported(mode: Int, suffix: String = ""): Set<Int> {
        val out = sortedSetOf<Int>()
        var base = 0
        while (base <= 0xE0) {
            val r = request("%02X%02X%s".format(mode, base, suffix))
            var any = false
            for (e in r) {
                val d = e.data
                val off = 2 + suffix.length / 2
                if (d.size >= off + 4 && d[0] == mode + 0x40 && d[1] == base) {
                    out += Pids.decodeSupport(base, d.copyOfRange(off, off + 4)); any = true
                }
            }
            if (!any || (base + 0x20) !in out) break
            base += 0x20
        }
        return out
    }
}
