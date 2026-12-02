package io.binnacle.obd

import io.binnacle.obd.core.Derived
import io.binnacle.obd.core.TripTracker
import io.binnacle.obd.data.Profile
import io.binnacle.obd.obd.*
import io.binnacle.obd.ui.JeepMesh
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ObdTest {
    private val jk = Profile.wranglerJk2015Sahara().copy(id = 1)

    @Test fun pidDecoding() {
        assertEquals(1726.0, Pids.byPid[0x0C]!!.decode!!(intArrayOf(0x1A, 0xF8))!![0], 0.01)
        assertEquals(50.0, Pids.byPid[0x05]!!.decode!!(intArrayOf(90))!![0], 0.01)
        assertEquals(14.1, Pids.byPid[0x42]!!.decode!!(intArrayOf(0x37, 0x14))!![0], 0.01)
        assertEquals(listOf(1, 3, 4, 5, 6), Pids.decodeSupport(0, intArrayOf(0xBC, 0, 0, 0)))
    }

    @Test fun dtcDecoding() {
        assertEquals("P0456", Dtc.decode(0x04, 0x56))
        assertEquals("U0100", Dtc.decode(0xC1, 0x00))
        assertEquals(listOf("P0456", "P0128"), Dtc.parseList(intArrayOf(0x43, 0x02, 0x04, 0x56, 0x01, 0x28), true))
        assertTrue(Dtc.describe("P0304").contains("Cylinder 4"))
        assertTrue(Dtc.describe("P0456").contains("leak"))
    }

    @Test fun expressions() {
        assertEquals(82.0, Expr("A-40").eval(intArrayOf(122)), 0.0)
        assertEquals(1726.0, Expr("(A*256+B)/4").eval(intArrayOf(0x1A, 0xF8)), 0.0)
        assertEquals(-2.0, Expr("signed(A)").eval(intArrayOf(254)), 0.0)
        assertEquals(1.0, Expr("bit(A,3)").eval(intArrayOf(8)), 0.0)
    }

    @Test fun canParsingMultiFrameAndMultiEcu() {
        val elm = Elm327(SimTransport())
        runBlocking { elm.init("6") }
        val text = "7E8 10 14 49 02 01 31 43 34\n7E8 21 41 4A 57 42 47 35 46\n7E8 22 4C 30 30 30 30 30 30\n7E9 06 41 00 98 18 00 01 00"
        val r = elm.parse(text)
        assertEquals(2, r.size)
        assertEquals(20, r[0].data.size)
        assertEquals("1C4AJWBG5FL000000", r[0].data.drop(3).map { it.toChar() }.joinToString(""))
        assertEquals("7E9", r[1].ecu)
    }

    @Test fun simulatorEndToEnd() = runBlocking {
        val elm = Elm327(SimTransport())
        elm.init("0")
        assertTrue(elm.isCan)
        val sup = elm.supported(1)
        assertTrue(0x0C in sup && 0x0D in sup && 0x42 in sup && 0x2F in sup)
        val multi = elm.mode01Multi(listOf(0x0C, 0x0D, 0x05, 0x04, 0x11, 0x0B))
        assertEquals(6, multi.size)
        assertTrue(Pids.byPid[0x0C]!!.decode!!(multi[0x0C]!!)!![0] > 600)
        assertNotNull(elm.voltage())
        val codes = elm.request("03").flatMap { Dtc.parseList(it.data, true) }
        assertEquals(listOf("P0456", "P0128"), codes)
        val ready = Readiness.decode(elm.mode01(0x01)!!)!!
        assertTrue(ready.mil); assertEquals(2, ready.dtcCount)
        val mids = elm.supported(6).filter { it % 0x20 != 0 }
        assertTrue(0xA5 in mids)
        val tests = Mode06.parse(elm.request("06A5").first().data)
        assertEquals(2, tests.size); assertEquals(7.0, tests[0].value, 0.0)
        val vin = elm.request("0902").first().data.drop(3).map { it.toChar() }.joinToString("")
        assertEquals("1C4AJWBG5FL000000", vin)
        assertEquals(0x44, elm.request("04").first().data[0])
        assertTrue(elm.request("03").flatMap { Dtc.parseList(it.data, true) }.isEmpty())
    }

    @Test fun derivedFuelAndGear() {
        // Speed-density at idle: MAP 30 kPa, IAT 25C, 700 rpm on a 3.6L
        val v = mutableMapOf("010C" to 700.0, "010B" to 30.0, "010F" to 25.0)
        val air = Derived.airFlow(v, jk)!!
        assertTrue("air $air", air in 3.0..8.0)
        val fuel = Derived.fuelRate(v, jk)!!
        assertTrue("fuel $fuel", fuel in 1.0..3.0)
        // 4th gear (1.00) at 65 mph with 3.21 axle, 32.1" tires ~ 2180 rpm
        assertEquals(4.0, Derived.gear(104.6, 2180.0, jk), 0.0)
        // 1st gear in 4-Lo: 3.59 * 2.72
        val wheelRpm = (10.0 * 1000 / 60) / (Math.PI * 32.1 * 0.0254)
        assertEquals(11.0, Derived.gear(10.0, wheelRpm * 3.21 * 3.59 * 2.72, jk), 0.0)
    }

    @Test fun behaviorDetection() {
        val t = TripTracker(jk, 1, 0)
        var ts = 0L
        val speeds = listOf(0.0, 10.0, 25.0, 40.0, 55.0, 70.0, 70.0, 40.0, 10.0, 0.0)
        val events = speeds.flatMap { s -> ts += 1000; t.onSample(ts, s, 2000.0, 90.0, 10.0, null) }
        assertTrue(events.any { it.type == TripTracker.HARD_ACCEL })
        assertTrue(events.any { it.type == TripTracker.HARD_BRAKE })
        val snap = t.snapshot()
        assertTrue(snap.score < 100)
        assertEquals(10.0 * 10 / 3600, snap.fuelL, 1e-6)
    }

    @Test fun profileRoundTrip() {
        val p = Profile.fromJson(5, jk.toJson())
        assertEquals(jk.copy(id = 5), p)
        assertEquals(6, p.cylinders); assertEquals(3.21, p.finalDrive, 0.0)
    }

    @Test fun jeep3dMeshAssetValid() {
        val candidates = listOf(
            File("app/src/main/assets/jeep3d/jeep_jk_sahara.j3d"),
            File("src/main/assets/jeep3d/jeep_jk_sahara.j3d"),
        )
        val asset = candidates.firstOrNull { it.exists() }
        assertNotNull("jeep_jk_sahara.j3d asset missing", asset)
        val mesh = JeepMesh.parse(asset!!.readBytes())
        val names = mesh.parts.map { it.name }.toSet()
        val expected = setOf(
            "body", "body_glass",
            "door_fl", "door_fl_glass", "door_fr", "door_fr_glass",
            "tailgate", "rear_glass", "rear_glass_pane",
            "wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr",
            "wiper_l", "wiper_r", "steering_wheel"
        )
        assertTrue("Missing parts: ${expected - names}", names.containsAll(expected))
        for (part in mesh.parts) {
            assertTrue("Empty part ${part.name}", part.vertexCount > 0)
            assertEquals("Non-triangle vertices in ${part.name}", 0, part.vertexCount % 3)
            assertEquals(part.vertexCount * JeepMesh.FLOATS_PER_VERTEX, part.vertices.size)
            assertTrue("Non-finite vertex in ${part.name}", part.vertices.all { it.isFinite() })
        }
    }
}

class NoSpacesTest {
    @Test fun parsesUnspacedCanLines() = runBlocking {
        val elm = Elm327(SimTransport()); elm.init("6")
        val r = elm.parse("7E804410C1AF8")
        assertEquals("7E8", r[0].ecu)
        assertArrayEquals(intArrayOf(0x41, 0x0C, 0x1A, 0xF8), r[0].data)
    }
}
