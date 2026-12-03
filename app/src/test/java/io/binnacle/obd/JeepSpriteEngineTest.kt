package io.binnacle.obd

import io.binnacle.obd.ui.DoorCombo
import io.binnacle.obd.ui.JeepSpriteEngine
import io.binnacle.obd.ui.JeepSpriteManifest
import io.binnacle.obd.ui.MotionMode
import io.binnacle.obd.ui.OverlayKind
import io.binnacle.obd.ui.OverlayLayer
import io.binnacle.obd.ui.SteerState
import io.binnacle.obd.ui.VehicleVisualState
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class JeepSpriteEngineTest {
    private val assetsRoot: File = listOf(File("app/src/main/assets"), File("src/main/assets"))
        .firstOrNull { File(it, JeepSpriteManifest.ASSET_PATH).exists() }
        ?: error("jeep_sprites_iso/manifest.json not found from ${File(".").absolutePath}")

    private val manifest = JeepSpriteManifest.parse(File(assetsRoot, JeepSpriteManifest.ASSET_PATH).readText())

    /** Returns (width, height) after checking the PNG signature. */
    private fun pngSize(path: String): Pair<Int, Int> {
        val f = File(assetsRoot, path)
        assertTrue("Missing sprite $path", f.exists())
        val h = f.inputStream().use { s -> ByteArray(24).also { s.read(it) } }
        assertEquals("Bad PNG signature: $path", 0x89, h[0].toInt() and 0xFF)
        fun be(o: Int) = (0 until 4).fold(0) { acc, i -> (acc shl 8) or (h[o + i].toInt() and 0xFF) }
        return be(16) to be(20)
    }

    private fun step(engine: JeepSpriteEngine, s: VehicleVisualState, times: Int = 1) =
        (1..times).map { engine.step(1.0 / 30, s) }.last()

    @Test fun bundledApprovedPackIsCompleteAndSized() {
        assertEquals(144, manifest.tileWidth)
        assertEquals(128, manifest.tileHeight)
        val motions = listOf("idle", "drive")
        for (steer in listOf("left", "center", "right")) {
            assertNotNull(manifest.base["off_${steer}_f01"])
            for (m in motions) for (f in 1..4) assertNotNull("$m/$steer/$f", manifest.base["${m}_${steer}_f0$f"])
        }
        assertEquals(7, manifest.lightOverlays.size)
        assertEquals(4, manifest.wiperOverlays.size)
        assertEquals(8, manifest.doorOverlays.size)
        val all = manifest.base.values + manifest.lightOverlays.values + manifest.wiperOverlays.values +
            manifest.doorOverlays.values + manifest.obdOverlays.values
        for (p in all) assertEquals(p, 144 to 128, pngSize(p))
    }

    @Test fun bobTableMatchesBakedBounce() {
        assertArrayEquals(intArrayOf(0, -1, 0, 0), manifest.bobPx["idle"])
        assertArrayEquals(intArrayOf(0, -1, 0, 0), manifest.bobPx["drive"])
        assertEquals(0, manifest.bobFor(MotionMode.OFF, 1))
        assertEquals(-1, manifest.bobFor(MotionMode.IDLE, 1))
        assertEquals(-1, manifest.bobFor(MotionMode.BRAKING, 1)) // no brake frames yet: uses drive
    }

    @Test fun motionModesFromTelemetry() {
        val e = JeepSpriteEngine(manifest)
        assertEquals(MotionMode.OFF, step(e, VehicleVisualState()).motionMode)
        val idle = step(e, VehicleVisualState(rpm = 750.0))
        assertEquals(MotionMode.IDLE, idle.motionMode)
        assertTrue(idle.baseAssetPath.contains("/idle_center_"))
        assertEquals(MotionMode.DRIVE, step(e, VehicleVisualState(speedKph = 40.0, rpm = 1800.0)).motionMode)
        assertEquals(MotionMode.REVERSE, step(e, VehicleVisualState(speedKph = 5.0, rpm = 900.0, gearText = "R")).motionMode)
        val brake = step(e, VehicleVisualState(speedKph = 40.0, rpm = 1500.0, accelG = -0.3))
        assertEquals(MotionMode.BRAKING, brake.motionMode)
        assertTrue(brake.autoBrakeActive)
        assertTrue("braking falls back to drive frames", brake.baseAssetPath.contains("/drive_"))
        assertTrue(brake.overlays.any { it.kind == OverlayKind.BRAKE_LIGHTS && it.assetPath != null })
    }

    @Test fun driveAnimationCyclesAllFourFrames() {
        val e = JeepSpriteEngine(manifest)
        val seen = (1..60).map { e.step(1.0 / 30, VehicleVisualState(speedKph = 60.0, rpm = 2000.0)).animPhase }.toSet()
        assertEquals(setOf(0, 1, 2, 3), seen)
    }

    @Test fun steeringHysteresisAndSignConvention() {
        val e = JeepSpriteEngine(manifest)
        assertEquals(SteerState.LEFT, step(e, VehicleVisualState(steerTarget = -0.5f)).steerState)
        assertEquals(SteerState.LEFT, step(e, VehicleVisualState(steerTarget = -0.18f)).steerState)
        assertEquals(SteerState.CENTER, step(e, VehicleVisualState(steerTarget = -0.05f)).steerState)
        val right = step(e, VehicleVisualState(steerTarget = 0.6f))
        assertEquals(SteerState.RIGHT, right.steerState)
        assertTrue(right.baseAssetPath.endsWith("off_right_f01.png"))
    }

    @Test fun doorLayersUseBehindEraseOverOrder() {
        val e = JeepSpriteEngine(manifest)
        val f = step(e, VehicleVisualState(doorFLOpen = true, doorFROpen = true, tailgateOpen = true, hoodOpen = true))
        assertEquals(DoorCombo.ALL, f.doorCombo)
        val byKey = f.overlays.associateBy { it.key }
        assertEquals(OverlayLayer.BEHIND, byKey.getValue("door_passenger_behind").layer)
        assertEquals(OverlayLayer.ERASE, byKey.getValue("door_passenger_erase_mask").layer)
        assertEquals(OverlayLayer.BEHIND, byKey.getValue("door_tailgate_behind").layer)
        assertEquals(OverlayLayer.ERASE, byKey.getValue("door_tailgate_erase_mask").layer)
        assertEquals(OverlayLayer.OVER, byKey.getValue("door_tailgate_seam").layer)
        assertEquals(OverlayLayer.OVER, byKey.getValue("door_driver_open").layer)
        assertEquals(OverlayLayer.OVER, byKey.getValue("hood_open").layer)
        for (ov in f.overlays) assertNotNull("asset for ${ov.key}", ov.assetPath)

        val closed = step(e, VehicleVisualState())
        assertEquals(DoorCombo.CLOSED, closed.doorCombo)
        assertTrue(closed.overlays.isEmpty())
    }

    @Test fun lightsBlinkersAndWipers() {
        val e = JeepSpriteEngine(manifest)
        val f = step(e, VehicleVisualState(rpm = 800.0, headlightsOn = true, highBeamsOn = true, fogLightsOn = true, hazardsOn = true, wiperMode = 2))
        val kinds = f.overlays.map { it.kind }.toSet()
        assertTrue(OverlayKind.HEADLIGHTS_HIGH in kinds)
        assertFalse("high beams replace low beams", OverlayKind.HEADLIGHTS_LOW in kinds)
        assertTrue(OverlayKind.FOG_LIGHTS in kinds)
        assertTrue(OverlayKind.BLINK_LEFT in kinds && OverlayKind.BLINK_RIGHT in kinds)
        assertTrue(OverlayKind.WIPERS in kinds)
        // Blinkers turn off during the second half of the flash period
        val dark = (1..12).map { e.step(1.0 / 30, VehicleVisualState(hazardsOn = true)) }.last()
        assertFalse(dark.blinkPulseOn)
        assertTrue(dark.overlays.none { it.kind == OverlayKind.BLINK_LEFT })
    }

    @Test fun obdAlertsResolveWithoutArtwork() {
        val e = JeepSpriteEngine(manifest)
        val f = step(e, VehicleVisualState(rpm = 800.0, coolantC = 110.0, milActive = true, fuelPct = 8.0, batteryV = 11.0))
        val kinds = f.overlays.map { it.kind }.toSet()
        assertTrue(OverlayKind.OVERHEAT_STEAM in kinds && OverlayKind.BADGE_MIL in kinds)
        assertTrue(OverlayKind.BADGE_LOW_FUEL in kinds && OverlayKind.BADGE_LOW_BATT in kinds)
        // No approved OBD effect art yet: specs carry no asset, so the renderer draws nothing for them
        assertTrue(f.overlays.filter { it.kind == OverlayKind.BADGE_MIL }.all { it.assetPath == null })
    }

    @Test fun recolorTintsBodyPaintOnly() {
        val red = 0xFFC62828.toInt()
        val body = listOf(0xFF365A7E, 0xFF385C7E, 0xFF243C57, 0xFF1E334F, 0xFF5880A6, 0xFF406483).map { it.toInt() }
        val keep = listOf(
            0xFF2A3247, 0xFF2A344A, 0xFF7D92A3, 0xFF425262, // glass & trim
            0xFF151B26, 0xFF080A0E, 0xFFFF2A30, 0xFFFFDC79, 0xFFE8F4FF, // tire, outline, tail, amber, chrome
        ).map { it.toInt() }
        val px = (body + keep + 0x00365A7E).toIntArray()
        JeepSpriteEngine.recolorPixels(px, red)
        for (i in body.indices) {
            assertNotEquals("body ${Integer.toHexString(body[i])}", body[i], px[i])
            val r = (px[i] ushr 16) and 0xFF; val b = px[i] and 0xFF
            assertTrue("tinted toward red", r > b)
        }
        for (i in keep.indices) assertEquals("kept ${Integer.toHexString(keep[i])}", keep[i], px[body.size + i])
        assertEquals("transparent untouched", 0x00365A7E, px.last())
        // Midtone maps exactly onto the chosen paint
        assertEquals(red, JeepSpriteEngine.tintPixel(0xFF365A7E.toInt(), red))
        // Paint 0 keeps the original artwork
        val orig = body.toIntArray(); JeepSpriteEngine.recolorPixels(orig, 0); assertArrayEquals(body.toIntArray(), orig)
    }
}
