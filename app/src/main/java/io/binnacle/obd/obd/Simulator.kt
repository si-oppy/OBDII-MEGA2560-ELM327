package io.binnacle.obd.obd

import kotlinx.coroutines.*
import kotlin.math.*

/**
 * Simulated ELM327 + 2015 Wrangler (3.6L Pentastar, CAN 11-bit 500k, ECM 7E8 / TCM 7E9).
 * Lets every panel be exercised without a vehicle.
 */
class SimTransport : Transport() {
    override val label = "Demo simulator"
    private val t0 = System.currentTimeMillis()
    private var headers = true
    private var spaces = true
    private var echo = true
    private var header = "7DF"
    private var dtcsCleared = false

    override suspend fun open() { delay(400) }
    override fun close() {}

    private val supported = setOf(
        0x01, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x11, 0x13, 0x15, 0x19, 0x1C, 0x1F,
        0x20, 0x21, 0x2E, 0x2F, 0x30, 0x31, 0x32, 0x33, 0x3C, 0x3D, 0x40, 0x41, 0x42, 0x43, 0x44, 0x45, 0x46, 0x47, 0x49, 0x4A, 0x4C, 0x51,
    )

    private fun t() = (System.currentTimeMillis() - t0) / 1000.0

    /** Speed profile: repeating 6-minute drive cycle with stops, hard brakes and highway. */
    private fun speedKph(): Double {
        val c = t() % 360
        return when {
            c < 10 -> 0.0
            c < 40 -> (c - 10) * 2.2
            c < 90 -> 66 + 6 * sin(c / 7)
            c < 94 -> 66 - (c - 90) * 15.0     // hard brake
            c < 120 -> max(0.0, 6 - (c - 94))
            c < 135 -> 0.0
            c < 150 -> (c - 135) * 7.0          // hard accel
            c < 260 -> 105 + 8 * sin(c / 11)
            c < 300 -> max(0.0, 105 - (c - 260) * 2.6)
            else -> 0.0
        }
    }

    private fun rpm(): Double {
        val v = speedKph()
        if (v < 1) return 690 + 15 * sin(t() * 3)
        val ratios = doubleArrayOf(3.59, 2.19, 1.41, 1.0, 0.83)
        val gear = when { v < 20 -> 0; v < 38 -> 1; v < 58 -> 2; v < 80 -> 3; else -> 4 }
        val wheelRpm = v / 3.6 * 60 / (PI * 0.8143)
        return max(700.0, wheelRpm * ratios[gear] * 3.21)
    }

    private fun data(pid: Int): IntArray? {
        val v = speedKph(); val r = rpm(); val tt = t()
        val coolant = min(98.0, 20 + tt * 0.8)
        val throttle = if (v < 1) 0.0 else min(80.0, 12 + (r - 700) / 60)
        val load = min(95.0, 18 + throttle * 0.8)
        fun u8(x: Double) = x.roundToInt().coerceIn(0, 255)
        fun u16(x: Double) = x.roundToInt().coerceIn(0, 65535).let { intArrayOf(it shr 8, it and 0xFF) }
        return when (pid) {
            0x00, 0x20, 0x40, 0x60 -> {
                val bits = IntArray(4)
                for (i in 1..32) if (pid + i in supported) bits[(i - 1) / 8] = bits[(i - 1) / 8] or (0x80 shr ((i - 1) % 8))
                bits
            }
            0x01 -> if (dtcsCleared) intArrayOf(0x00, 0x07, 0x65, 0x00) else intArrayOf(0x82, 0x07, 0x65, 0x04)
            0x03 -> intArrayOf(if (coolant < 50) 1 else 2, 0)
            0x04 -> intArrayOf(u8(load * 2.55))
            0x05 -> intArrayOf(u8(coolant + 40))
            0x06, 0x08 -> intArrayOf(u8(128 + 4 * sin(tt)))
            0x07, 0x09 -> intArrayOf(u8(128 + 3.2))
            0x0B -> intArrayOf(u8(28 + load * 0.7))
            0x0C -> u16(r * 4)
            0x0D -> intArrayOf(u8(v))
            0x0E -> intArrayOf(u8((12 + 6 * sin(tt / 3) + 64) * 2))
            0x0F -> intArrayOf(u8(72.0))
            0x11 -> intArrayOf(u8(throttle * 2.55))
            0x13 -> intArrayOf(0x33)
            0x15, 0x19 -> intArrayOf(u8((0.45 + 0.35 * sin(tt * 4)) * 200), 0xFF)
            0x1C -> intArrayOf(1)
            0x1F -> u16(tt)
            0x21 -> u16(if (dtcsCleared) 0.0 else 42.0)
            0x2E -> intArrayOf(u8(30.0))
            0x2F -> intArrayOf(u8((62 - tt / 120).coerceAtLeast(5.0) * 2.55))
            0x30 -> intArrayOf(if (dtcsCleared) 0 else 23)
            0x31 -> u16(if (dtcsCleared) 0.0 else 812.0)
            0x32 -> u16(-120.0 * 4 + 65536)
            0x33 -> intArrayOf(98)
            0x3C, 0x3D -> u16((450 + v * 2 + 40) * 10)
            0x41 -> intArrayOf(0x00, 0x07, 0x65, 0x20)
            0x42 -> u16(14.1 * 1000 + 100 * sin(tt))
            0x43 -> u16(load * 0.9 * 2.55)
            0x44 -> u16(1.0 * 32768)
            0x45 -> intArrayOf(u8(throttle * 0.9 * 2.55))
            0x46 -> intArrayOf(u8(64.0))
            0x47 -> intArrayOf(u8((throttle + 15) * 2.55))
            0x49, 0x4A, 0x4C -> intArrayOf(u8(throttle * 2.55))
            0x51 -> intArrayOf(1)
            else -> null
        }
    }

    private fun frame(ecu: String, payload: IntArray): String {
        val sep = if (spaces) " " else ""
        val sb = StringBuilder()
        fun line(bytes: List<Int>) {
            if (headers) sb.append(ecu).append(sep)
            sb.append(bytes.joinToString(sep) { "%02X".format(it) }).append("\r")
        }
        if (payload.size <= 7) line(listOf(payload.size) + payload.toList() + List(7 - payload.size) { 0 }.let { if (headers) it else emptyList() })
        else {
            line(listOf(0x10 or (payload.size shr 8), payload.size and 0xFF) + payload.take(6))
            var seq = 1; var i = 6
            while (i < payload.size) {
                val chunk = payload.drop(i).take(7)
                line(listOf(0x20 or (seq and 0xF)) + chunk + List(7 - chunk.size) { 0 })
                seq++; i += 7
            }
        }
        return sb.toString()
    }

    private fun respond(cmd: String): String {
        val c = cmd.uppercase().replace(" ", "")
        if (c.startsWith("AT")) {
            val a = c.substring(2)
            return when {
                a == "Z" -> "\r\rELM327 v1.5\r"
                a == "I" -> "ELM327 v1.5\r"
                a == "E0" -> { echo = false; "OK\r" }
                a == "E1" -> { echo = true; "OK\r" }
                a == "H0" -> { headers = false; "OK\r" }
                a == "H1" -> { headers = true; "OK\r" }
                a == "S0" -> { spaces = false; "OK\r" }
                a == "S1" -> { spaces = true; "OK\r" }
                a == "RV" -> "%.1fV\r".format(13.9 + 0.3 * sin(t()))
                a == "DPN" -> "A6\r"
                a == "DP" -> "AUTO, ISO 15765-4 (CAN 11/500)\r"
                a.startsWith("SH") -> { header = a.substring(2); "OK\r" }
                else -> "OK\r"
            }
        }
        val mode = c.take(2).toIntOrNull(16) ?: return "?\r"
        val ecm = if (header == "7DF" || header == "7E0") "7E8" else if (header == "7E1") "7E9" else return "NO DATA\r"
        when (mode) {
            0x01 -> {
                val pids = c.drop(2).chunked(2).mapNotNull { it.toIntOrNull(16) }
                if (pids.isEmpty()) return "?\r"
                val payload = mutableListOf(0x41)
                for (p in pids) data(p)?.let { payload += p; payload += it.toList() }
                if (payload.size == 1) return "NO DATA\r"
                var out = frame(ecm, payload.toIntArray())
                // TCM also answers a few PIDs (support bitmasks), like a real JK.
                if (pids.size == 1 && pids[0] == 0x00 && header == "7DF") out += frame("7E9", intArrayOf(0x41, 0x00, 0x98, 0x18, 0x00, 0x01))
                return out
            }
            0x02 -> {
                val pid = c.substring(2, 4).toInt(16)
                val payload = when (pid) {
                    0x00 -> intArrayOf(0x42, 0x00, 0x00, 0x7F, 0xF8, 0x00, 0x00)
                    0x02 -> if (dtcsCleared) intArrayOf(0x42, 0x02, 0x00, 0x00, 0x00) else intArrayOf(0x42, 0x02, 0x00, 0x04, 0x56)
                    else -> data(pid)?.let { intArrayOf(0x42, pid, 0x00) + it }
                } ?: return "NO DATA\r"
                return frame(ecm, payload)
            }
            0x03 -> return frame(ecm, if (dtcsCleared) intArrayOf(0x43, 0x00) else intArrayOf(0x43, 0x02, 0x04, 0x56, 0x01, 0x28))
            0x07 -> return frame(ecm, if (dtcsCleared) intArrayOf(0x47, 0x00) else intArrayOf(0x47, 0x01, 0x03, 0x04))
            0x0A -> return frame(ecm, intArrayOf(0x4A, 0x00))
            0x04 -> { dtcsCleared = true; return frame(ecm, intArrayOf(0x44)) }
            0x06 -> {
                val mid = c.substring(2, 4).toInt(16)
                return when (mid) {
                    0x00 -> frame(ecm, intArrayOf(0x46, 0x00, 0xC0, 0x00, 0x00, 0x01))
                    0x20 -> frame(ecm, intArrayOf(0x46, 0x20, 0x80, 0x00, 0x00, 0x01))
                    0x40 -> frame(ecm, intArrayOf(0x46, 0x40, 0x00, 0x00, 0x00, 0x01))
                    0x60 -> frame(ecm, intArrayOf(0x46, 0x60, 0x00, 0x00, 0x00, 0x01))
                    0x80 -> frame(ecm, intArrayOf(0x46, 0x80, 0x00, 0x00, 0x00, 0x01))
                    0xA0 -> frame(ecm, intArrayOf(0x46, 0xA0, 0xFE, 0x00, 0x00, 0x00))
                    0x01 -> frame(ecm, intArrayOf(0x46, 0x01, 0x01, 0x0A, 0x0E, 0x66, 0x0C, 0xCD, 0x13, 0x33))
                    0x02 -> frame(ecm, intArrayOf(0x46, 0x02, 0x05, 0x10, 0x00, 0x48, 0x00, 0x00, 0x00, 0x96))
                    0x21 -> frame(ecm, intArrayOf(0x46, 0x21, 0x80, 0x01, 0x00, 0x2A, 0x00, 0x00, 0x00, 0x64))
                    in 0xA1..0xA7 -> frame(ecm, intArrayOf(0x46, mid, 0x0B, 0x24, 0x00, if (mid == 0xA5) 7 else 0, 0x00, 0x00, 0xFF, 0xFF, mid, 0x0C, 0x24, 0x00, if (mid == 0xA5) 3 else 0, 0x00, 0x00, 0xFF, 0xFF))
                    else -> "NO DATA\r"
                }
            }
            0x09 -> {
                val pid = c.substring(2, 4).toInt(16)
                val vin = "1C4AJWBG5FL000000"
                val payload = when (pid) {
                    0x00 -> intArrayOf(0x49, 0x00, 0x55, 0x40, 0x00, 0x00)
                    0x02 -> intArrayOf(0x49, 0x02, 0x01) + vin.map { it.code }.toIntArray()
                    0x04 -> intArrayOf(0x49, 0x04, 0x01) + "68239515AE      ".map { it.code }.toIntArray()
                    0x06 -> intArrayOf(0x49, 0x06, 0x01, 0x6B, 0x3D, 0x12, 0x9F)
                    0x08 -> intArrayOf(0x49, 0x08, 0x10) + IntArray(32) { if (it % 4 == 1) 40 + it else 0 }
                    0x0A -> intArrayOf(0x49, 0x0A, 0x01) + "ECM-EngineControl\u0000\u0000\u0000".map { it.code }.toIntArray()
                    else -> null
                } ?: return "NO DATA\r"
                return frame(ecm, payload)
            }
            0x22 -> {
                // Pretend the TCM answers one enhanced PID so the scanner has something to find.
                if (ecm == "7E9" && c.substring(2) == "2001") return frame(ecm, intArrayOf(0x62, 0x20, 0x01, 0x7A))
                return frame(ecm, intArrayOf(0x7F, 0x22, 0x31))
            }
        }
        return "NO DATA\r"
    }

    override fun write(data: ByteArray) {
        val cmd = String(data).trim()
        val resp = respond(cmd)
        val delayMs = if (cmd.startsWith("AT", true)) 5L else 25L
        Thread {
            Thread.sleep(delayMs)
            val e = if (echo) "$cmd\r" else ""
            rx.put("$e$resp\r>".toByteArray())
        }.start()
    }
}
