package io.binnacle.obd

import io.binnacle.obd.ui.DoorCombo
import io.binnacle.obd.ui.JeepSpriteEngine
import io.binnacle.obd.ui.JeepSpriteManifest
import io.binnacle.obd.ui.MotionMode
import io.binnacle.obd.ui.OverlayKind
import io.binnacle.obd.ui.SteerState
import io.binnacle.obd.ui.VehicleVisualState
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class JeepSpriteEngineTest {
    private fun findAssetsDir(): File {
        val candidates = listOf(
            File("app/src/main/assets/jeep_sprites"),
            File("src/main/assets/jeep_sprites"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("jeep_sprites asset directory not found from ${File(".").absolutePath}")
    }

    private fun loadBundledManifest(): Pair<File, JeepSpriteManifest> {
        val dir = findAssetsDir()
        val mfFile = File(dir, "manifest.json")
        assertTrue("Missing manifest.json", mfFile.exists())
        return dir to JeepSpriteManifest.parse(mfFile.readText())
    }

    @Test fun bundledManifestAndAll27BaseAtlasesValid() {
        val (dir, manifest) = loadBundledManifest()
        assertEquals(256, manifest.tileWidth)
        assertEquals(192, manifest.tileHeight)
        assertEquals(64, manifest.angles)
        assertEquals(27, manifest.base.size)

        val assetsRoot = dir.parentFile
        for ((key, relPath) in manifest.base) {
            val pngFile = File(assetsRoot, relPath)
            assertTrue("Missing bundled atlas for $key at $relPath", pngFile.exists())
            val hdr = pngFile.inputStream().use { s -> ByteArray(8).also { s.read(it) } }
            assertEquals("Invalid PNG signature for $key", 0x89, hdr[0].toInt() and 0xFF)
            assertEquals(0x50, hdr[1].toInt() and 0xFF)
            assertEquals(0x4E, hdr[2].toInt() and 0xFF)
            assertEquals(0x47, hdr[3].toInt() and 0xFF)
        }
    }

    @Test fun motionModesAndTelemetrySyncedClocks() {
        val (_, manifest) = loadBundledManifest()
        val engine = JeepSpriteEngine(manifest)

        // 1. Engine Off -> off_center_f01
        val off = engine.step(0.05, VehicleVisualState(rpm = 0.0, speedKph = 0.0))
        assertEquals(MotionMode.OFF, off.motionMode)
        assertEquals("jeep_sprites/base/off_center_f01.png", off.baseAssetPath)

        // 2. Idle + Steering Left -> exhaust animation cycles across f01..f04
        val phasesSeen = HashSet<Int>()
        for (i in 0 until 20) {
            val f = engine.step(
                0.08,
                VehicleVisualState(rpm = 1400.0, speedKph = 0.0, steerTarget = -0.6f),
            )
            assertEquals(MotionMode.IDLE, f.motionMode)
            assertEquals(SteerState.LEFT, f.steerState)
            assertTrue(f.baseAssetPath.startsWith("jeep_sprites/base/idle_left_f0"))
            phasesSeen += f.animPhase
        }
        assertEquals(setOf(0, 1, 2, 3), phasesSeen)

        // 3. Driving + Right steer + Auto-braking via negative accelG
        val brk = engine.step(
            0.05,
            VehicleVisualState(speedKph = 55.0, rpm = 2200.0, accelG = -0.25, steerTarget = +0.75f),
        )
        assertEquals(MotionMode.BRAKING, brk.motionMode)
        assertEquals(SteerState.RIGHT, brk.steerState)
        assertTrue(brk.autoBrakeActive)
        assertTrue(brk.overlays.any { it.kind == OverlayKind.BRAKE_LIGHTS })
        assertTrue(brk.baseAssetPath.startsWith("jeep_sprites/base/drive_right_f0"))

        // 4. Reverse gear reverses wheel-spin phase sequence (3 -> 2 -> 1 -> 0) and activates reverse lights
        engine.resetClocks()
        val revOrder = mutableListOf<Int>()
        for (i in 0 until 16) {
            val r = engine.step(
                0.03,
                VehicleVisualState(speedKph = 12.0, rpm = 1400.0, reverseOn = true, gearText = "R"),
            )
            assertEquals(MotionMode.REVERSE, r.motionMode)
            assertTrue(r.overlays.any { it.kind == OverlayKind.REVERSE_LIGHTS })
            if (revOrder.isEmpty() || revOrder.last() != r.animPhase) revOrder += r.animPhase
        }
        assertTrue("Expected reverse sequence containing 3,2,1,0, got $revOrder", revOrder.containsAll(listOf(3, 2, 1, 0)))
    }

    @Test fun steeringHysteresisAndSignConvention() {
        val engine = JeepSpriteEngine(loadBundledManifest().second)
        // Left turn requires <= -0.22 to engage, holds down to -0.14
        assertEquals(SteerState.CENTER, engine.step(0.02, VehicleVisualState(steerTarget = -0.18f)).steerState)
        assertEquals(SteerState.LEFT, engine.step(0.02, VehicleVisualState(steerTarget = -0.45f)).steerState)
        assertEquals(SteerState.LEFT, engine.step(0.02, VehicleVisualState(steerTarget = -0.18f)).steerState)
        assertEquals(SteerState.CENTER, engine.step(0.02, VehicleVisualState(steerTarget = -0.10f)).steerState)

        // Right turn requires >= +0.22 to engage, holds down to +0.14
        assertEquals(SteerState.RIGHT, engine.step(0.02, VehicleVisualState(steerTarget = +0.45f)).steerState)
        assertEquals(SteerState.RIGHT, engine.step(0.02, VehicleVisualState(steerTarget = +0.18f)).steerState)
        assertEquals(SteerState.CENTER, engine.step(0.02, VehicleVisualState(steerTarget = +0.10f)).steerState)
    }

    @Test fun all8DoorCombosAndDropInManifestResolution() {
        // Test all 8 door bitmask combos against both current fallback and future full manifest
        assertEquals(8, DoorCombo.entries.size)
        val closed = DoorCombo.fromFlags(false, false, false)
        val drv = DoorCombo.fromFlags(true, false, false)
        val pas = DoorCombo.fromFlags(false, true, false)
        val both = DoorCombo.fromFlags(true, true, false)
        val gate = DoorCombo.fromFlags(false, false, true)
        val drvGate = DoorCombo.fromFlags(true, false, true)
        val pasGate = DoorCombo.fromFlags(false, true, true)
        val all = DoorCombo.fromFlags(true, true, true)
        assertEquals(
            setOf(0, 1, 2, 3, 4, 5, 6, 7),
            setOf(closed, drv, pas, both, gate, drvGate, pasGate, all).map { it.bitmask }.toSet(),
        )

        // Future manifest with rendered door combo, braking pose, lights, wipers, and door overlay
        val syntheticManifest = loadBundledManifest().second.let { m ->
            JeepSpriteManifest(
                base = m.base,
                doors = mapOf(
                    "doors_driver_tailgate/idle_left_f01" to "jeep_sprites/doors/doors_driver_tailgate/idle_left_f01.png",
                ),
                braking = mapOf(
                    "braking_right_f01" to "jeep_sprites/braking/braking_right_f01.png",
                ),
                lightOverlays = mapOf(
                    "headlights_high" to "jeep_sprites/overlays/lights/headlights_high.png",
                    "brake_lights" to "jeep_sprites/overlays/lights/brake_lights.png",
                    "blink_left" to "jeep_sprites/overlays/lights/blink_left.png",
                ),
                wiperOverlays = mapOf(
                    "wiper_f01" to "jeep_sprites/overlays/wipers/wiper_f01.png",
                    "wiper_f02" to "jeep_sprites/overlays/wipers/wiper_f02.png",
                    "wiper_f03" to "jeep_sprites/overlays/wipers/wiper_f03.png",
                    "wiper_f04" to "jeep_sprites/overlays/wipers/wiper_f04.png",
                ),
                doorOverlays = mapOf(
                    "hood_open" to "jeep_sprites/overlays/doors/hood_open.png",
                ),
            )
        }
        val engine = JeepSpriteEngine(syntheticManifest)

        // Exact matched door_combo suppresses redundant FL/tailgate fallback badge, keeps unmatched hood overlay
        val fDoor = engine.step(
            0.01,
            VehicleVisualState(
                rpm = 800.0,
                steerTarget = -0.8f,
                doorFLOpen = true,
                tailgateOpen = true,
                hoodOpen = true,
                highBeamsOn = true,
                blinkLeftOn = true,
                wiperMode = 1,
            ),
        )
        assertEquals("jeep_sprites/doors/doors_driver_tailgate/idle_left_f01.png", fDoor.baseAssetPath)
        assertTrue(fDoor.doorComboMatchedBase)
        assertFalse(fDoor.overlays.any { it.kind == OverlayKind.DOOR_DRIVER_OPEN })
        assertEquals("jeep_sprites/overlays/doors/hood_open.png", fDoor.overlays.first { it.kind == OverlayKind.HOOD_OPEN }.assetPath)
        assertEquals("jeep_sprites/overlays/lights/headlights_high.png", fDoor.overlays.first { it.kind == OverlayKind.HEADLIGHTS_HIGH }.assetPath)
        assertEquals("jeep_sprites/overlays/lights/blink_left.png", fDoor.overlays.first { it.kind == OverlayKind.BLINK_LEFT }.assetPath)
        assertNotNull(fDoor.overlays.first { it.kind == OverlayKind.WIPERS }.assetPath)

        // Dedicated braking base pose takes priority when moving & braking
        val fBrake = engine.step(
            0.01,
            VehicleVisualState(speedKph = 45.0, brakeOn = true, steerTarget = +0.8f),
        )
        assertEquals("jeep_sprites/braking/braking_right_f01.png", fBrake.baseAssetPath)
        assertEquals("jeep_sprites/overlays/lights/brake_lights.png", fBrake.overlays.first { it.kind == OverlayKind.BRAKE_LIGHTS }.assetPath)
    }

    @Test fun angleMappingProjectionAndBodyRecolorPreserveNonBodyPixels() {
        assertEquals(0, JeepSpriteEngine.angleIndexFromCamYaw(0.0f))
        assertEquals(8, JeepSpriteEngine.angleIndexFromCamYaw(1.0f))
        assertEquals(16, JeepSpriteEngine.angleIndexFromCamYaw(2.0f))
        assertEquals(32, JeepSpriteEngine.angleIndexFromCamYaw(4.0f))
        assertEquals(48, JeepSpriteEngine.angleIndexFromCamYaw(6.0f))
        assertEquals(56, JeepSpriteEngine.angleIndexFromCamYaw(-1.0f))

        // Front headlights face camera at 0 deg, hidden at 180 deg; opposite for rear brake lights
        assertTrue(JeepSpriteEngine.isFacingCamera(0f, 0f, 1f, 0))
        assertFalse(JeepSpriteEngine.isFacingCamera(0f, 0f, 1f, 32))
        assertTrue(JeepSpriteEngine.isFacingCamera(0f, 0f, -1f, 32))
        assertFalse(JeepSpriteEngine.isFacingCamera(0f, 0f, -1f, 0))

        val hl = JeepSpriteEngine.projectPoint(0.405f, 0.770f, 1.548f, 0)
        assertTrue("Front headlight X should be centered-right (${hl.sx})", hl.sx in 128f..170f)
        assertTrue("Front headlight Y should sit mid-vehicle (${hl.sy})", hl.sy in 80f..145f)

        // Palette-exact body tint leaves dust, smoke, black outline, glass, and alpha untouched
        val dustTan = 0xFFC7A466.toInt()
        val smoke = 0xFFDCE1E8.toInt()
        val outline = 0xFF0A101C.toInt()
        val pixels = intArrayOf(
            0x00000000,
            JeepSpriteEngine.SAHARA_BLUE_COLORS[3],
            JeepSpriteEngine.SAHARA_BLUE_COLORS[5],
            dustTan,
            smoke,
            outline,
        )
        JeepSpriteEngine.recolorPixels(pixels, 0xFFC62828.toInt())
        assertEquals(0x00000000, pixels[0])
        assertNotEquals(JeepSpriteEngine.SAHARA_BLUE_COLORS[3], pixels[1])
        assertNotEquals(JeepSpriteEngine.SAHARA_BLUE_COLORS[5], pixels[2])
        assertEquals(dustTan, pixels[3])
        assertEquals(smoke, pixels[4])
        assertEquals(outline, pixels[5])
    }
}
