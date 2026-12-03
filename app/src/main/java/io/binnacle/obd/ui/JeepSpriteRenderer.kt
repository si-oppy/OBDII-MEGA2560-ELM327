package io.binnacle.obd.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.LruCache
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Loads and caches 64-angle 8x8 pixel-art Jeep Wrangler sprite atlases from Android assets,
 * applies palette-exact body paint tinting, composites optional PNG overlays (doors, lights,
 * wipers, braking), and draws crisp 3D-projected pixel-art fallback indicators for any
 * lights/blinkers/wipers whose standalone overlay atlases have not yet been generated.
 */
class JeepSpriteRenderer(context: Context) {
    private val assets = context.assets
    val manifest: JeepSpriteManifest = loadManifest()

    private val tileW = manifest.tileWidth
    private val tileH = manifest.tileHeight
    private val tileRect = Rect()
    private val fullTileRect = Rect(0, 0, tileW, tileH)
    private val dstRect = RectF()

    // Reusable 256x192 scratch canvas & pixel buffers (zero per-frame allocations)
    private val compositeBitmap = Bitmap.createBitmap(tileW, tileH, Bitmap.Config.ARGB_8888)
    private val compositeCanvas = Canvas(compositeBitmap)
    private val tintBitmap = Bitmap.createBitmap(tileW, tileH, Bitmap.Config.ARGB_8888)
    private val tintPixels = IntArray(tileW * tileH)

    private val pixelPaint = Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
        isDither = false
    }
    private val overlayPaint = Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
        isDither = false
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
        isDither = false
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
    }
    private val badgeTextPaint = Paint().apply {
        isAntiAlias = true
        textSize = 9f
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
    }

    private val atlasOptions = BitmapFactory.Options().apply {
        inScaled = false
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }

    // Hold up to 6 decoded 2048x1536 atlases (~75 MB max): covers all 4 active phases + 2 neighbors
    private val atlasCache = object : LruCache<String, Bitmap>(6) {}
    private val inFlight = Collections.synchronizedSet(HashSet<String>())
    private val loaderPool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "JeepAtlasLoader").apply { isDaemon = true }
    }

    @Volatile private var onAtlasReady: (() -> Unit)? = null

    init {
        val initialPath = manifest.base["off_center_f01"] ?: "jeep_sprites/base/off_center_f01.png"
        loadAtlasSync(initialPath)
    }

    fun setOnAtlasLoadedListener(listener: () -> Unit) {
        onAtlasReady = listener
    }

    private fun loadManifest(): JeepSpriteManifest {
        return runCatching {
            assets.open("jeep_sprites/manifest.json").bufferedReader().use {
                JeepSpriteManifest.parse(it.readText())
            }
        }.getOrElse {
            JeepSpriteManifest()
        }
    }

    private fun loadAtlasSync(assetPath: String): Bitmap? {
        atlasCache.get(assetPath)?.let { return it }
        return runCatching {
            assets.open(assetPath).use { stream ->
                BitmapFactory.decodeStream(stream, null, atlasOptions)
            }
        }.getOrNull()?.also { bmp ->
            atlasCache.put(assetPath, bmp)
        }
    }

    private fun requestAtlasAsync(assetPath: String) {
        if (atlasCache.get(assetPath) != null || !inFlight.add(assetPath)) return
        loaderPool.execute {
            try {
                loadAtlasSync(assetPath)
                onAtlasReady?.invoke()
            } finally {
                inFlight.remove(assetPath)
            }
        }
    }

    /** Prewarm all 4 phases of the current motion+steer mode so loops never stall. */
    fun prewarmMode(frame: ResolvedSpriteFrame) {
        for (p in 0..3) {
            val m = manifest.resolveBaseAtlas(frame.doorCombo, frame.motionMode, frame.steerState, p)
            requestAtlasAsync(m.assetPath)
        }
        for (ov in frame.overlays) {
            ov.assetPath?.let { requestAtlasAsync(it) }
        }
    }

    fun draw(
        canvas: Canvas,
        viewWidth: Int,
        viewHeight: Int,
        angleIdx: Int,
        frame: ResolvedSpriteFrame,
        bodyColor: Int,
    ) {
        if (viewWidth <= 0 || viewHeight <= 0) return

        // Resolve requested atlas, or nearest already-cached fallback while async decode completes
        val baseAtlas = atlasCache.get(frame.baseAssetPath) ?: run {
            requestAtlasAsync(frame.baseAssetPath)
            findBestCachedFallback(frame) ?: loadAtlasSync(frame.baseAssetPath)
        } ?: return

        prewarmMode(frame)

        val row = angleIdx / manifest.cols
        val col = angleIdx % manifest.cols
        tileRect.set(col * tileW, row * tileH, (col + 1) * tileW, (row + 1) * tileH)

        // Draw crisp 256x192 tile + optional recolor + overlays into offscreen pixel buffer
        compositeBitmap.eraseColor(0)

        if (bodyColor != 0) {
            tintBitmap.eraseColor(0)
            Canvas(tintBitmap).drawBitmap(baseAtlas, tileRect, fullTileRect, pixelPaint)
            tintBitmap.getPixels(tintPixels, 0, tileW, 0, 0, tileW, tileH)
            JeepSpriteEngine.recolorPixels(tintPixels, bodyColor)
            compositeBitmap.setPixels(tintPixels, 0, tileW, 0, 0, tileW, tileH)
        } else {
            compositeCanvas.drawBitmap(baseAtlas, tileRect, fullTileRect, pixelPaint)
        }

        // Composite every active overlay: bundled PNG atlas when available, else crisp 3D pixel fallback
        for (ov in frame.overlays) {
            val ovBmp = ov.assetPath?.let { p ->
                atlasCache.get(p) ?: run { requestAtlasAsync(p); null }
            }
            if (ovBmp != null) {
                compositeCanvas.drawBitmap(ovBmp, tileRect, fullTileRect, pixelPaint)
            } else {
                drawFallbackOverlay(compositeCanvas, angleIdx, frame, ov)
            }
        }

        // Aspect-fit 256x192 sprite cleanly inside the panel viewport
        val padBottom = viewHeight * 0.04f
        val availH = max(1f, viewHeight - padBottom)
        val scale = min(viewWidth / tileW.toFloat(), availH / tileH.toFloat())
        val dw = tileW * scale
        val dh = tileH * scale
        val left = (viewWidth - dw) * 0.5f
        val top = (availH - dh) * 0.52f
        dstRect.set(left, top, left + dw, top + dh)

        canvas.drawBitmap(compositeBitmap, fullTileRect, dstRect, pixelPaint)
    }

    private fun findBestCachedFallback(frame: ResolvedSpriteFrame): Bitmap? {
        val m = frame.motionMode.baseSlug
        val s = frame.steerState.slug
        val candidates = listOf(
            manifest.base["${m}_center_f0${frame.animPhase + 1}"],
            manifest.base["${m}_${s}_f01"],
            manifest.base["${m}_center_f01"],
            manifest.base["off_${s}_f01"],
            manifest.base["off_center_f01"],
        )
        for (path in candidates) {
            if (path != null) atlasCache.get(path)?.let { return it }
        }
        return null
    }

    /**
     * Exact 3D-projected pixel-art fallback rendering inside the 256x192 sprite canvas for
     * lights, blinkers/hazards, reverse, wipers, and door-open badges before PNG atlases exist.
     */
    private fun drawFallbackOverlay(
        c: Canvas,
        angleIdx: Int,
        frame: ResolvedSpriteFrame,
        ov: OverlaySpec,
    ) {
        val bob = frame.bodyBobY
        when (ov.kind) {
            OverlayKind.HEADLIGHTS_LOW, OverlayKind.HEADLIGHTS_HIGH -> {
                if (!JeepSpriteEngine.isFacingCamera(0f, 0f, 1f, angleIdx, -0.02f)) return
                val isHigh = ov.kind == OverlayKind.HEADLIGHTS_HIGH
                val coreColor = if (isHigh) 0xFFFFFFFF.toInt() else 0xFFFFF7D8.toInt()
                val glowColor = if (isHigh) 0xAAE8F4FF.toInt() else 0x88FFEBA8.toInt()
                for (hx in floatArrayOf(-0.405f, +0.405f)) {
                    val p = JeepSpriteEngine.projectPoint(hx, 0.770f, 1.548f, angleIdx, bob, manifest)
                    val rx = max(1.8f, p.scale * (if (isHigh) 0.082f else 0.068f))
                    val ry = max(1.8f, p.scale * (if (isHigh) 0.082f else 0.068f))
                    overlayPaint.color = glowColor
                    c.drawRect(p.sx - rx * 1.45f, p.sy - ry * 1.45f, p.sx + rx * 1.45f, p.sy + ry * 1.45f, overlayPaint)
                    overlayPaint.color = coreColor
                    c.drawRect(p.sx - rx, p.sy - ry, p.sx + rx, p.sy + ry, overlayPaint)
                }
            }

            OverlayKind.FOG_LIGHTS -> {
                if (!JeepSpriteEngine.isFacingCamera(0f, 0f, 1f, angleIdx, -0.02f)) return
                for (fx in floatArrayOf(-0.47f, +0.47f)) {
                    val p = JeepSpriteEngine.projectPoint(fx, 0.435f, 1.780f, angleIdx, bob, manifest)
                    val r = max(1.4f, p.scale * 0.048f)
                    overlayPaint.color = 0x99FFF3C4.toInt()
                    c.drawRect(p.sx - r * 1.4f, p.sy - r * 1.4f, p.sx + r * 1.4f, p.sy + r * 1.4f, overlayPaint)
                    overlayPaint.color = 0xFFFFFBE6.toInt()
                    c.drawRect(p.sx - r, p.sy - r, p.sx + r, p.sy + r, overlayPaint)
                }
            }

            OverlayKind.BRAKE_LIGHTS -> {
                if (!JeepSpriteEngine.isFacingCamera(0f, 0f, -1f, angleIdx, -0.10f)) return
                for (bx in floatArrayOf(-0.605f, +0.605f)) {
                    val p = JeepSpriteEngine.projectPoint(bx, 0.945f, -1.505f, angleIdx, bob, manifest)
                    val rx = max(1.8f, p.scale * 0.056f)
                    val ry = max(2.0f, p.scale * 0.065f)
                    overlayPaint.color = 0xAAFF3B30.toInt()
                    c.drawRect(p.sx - rx * 1.5f, p.sy - ry * 1.4f, p.sx + rx * 1.5f, p.sy + ry * 1.4f, overlayPaint)
                    overlayPaint.color = 0xFFFF685C.toInt()
                    c.drawRect(p.sx - rx, p.sy - ry, p.sx + rx, p.sy + ry, overlayPaint)
                }
                // High center 3rd brake light above spare tire
                val high = JeepSpriteEngine.projectPoint(0f, 1.31f, -1.618f, angleIdx, bob, manifest)
                val hx = max(2.2f, high.scale * 0.075f)
                val hy = max(1.0f, high.scale * 0.022f)
                overlayPaint.color = 0xAAFF3B30.toInt()
                c.drawRect(high.sx - hx * 1.35f, high.sy - hy * 1.6f, high.sx + hx * 1.35f, high.sy + hy * 1.6f, overlayPaint)
                overlayPaint.color = 0xFFFF6E63.toInt()
                c.drawRect(high.sx - hx, high.sy - hy, high.sx + hx, high.sy + hy, overlayPaint)
            }

            OverlayKind.REVERSE_LIGHTS -> {
                if (!JeepSpriteEngine.isFacingCamera(0f, 0f, -1f, angleIdx, -0.05f)) return
                for (rx in floatArrayOf(-0.605f, +0.605f)) {
                    val p = JeepSpriteEngine.projectPoint(rx, 0.842f, -1.505f, angleIdx, bob, manifest)
                    val rw = max(1.4f, p.scale * 0.048f)
                    val rh = max(1.2f, p.scale * 0.028f)
                    overlayPaint.color = 0xAAFFFFFF.toInt()
                    c.drawRect(p.sx - rw * 1.4f, p.sy - rh * 1.4f, p.sx + rw * 1.4f, p.sy + rh * 1.4f, overlayPaint)
                    overlayPaint.color = 0xFFFFFFFF.toInt()
                    c.drawRect(p.sx - rw, p.sy - rh, p.sx + rw, p.sy + rh, overlayPaint)
                }
            }

            OverlayKind.BLINK_LEFT, OverlayKind.BLINK_RIGHT -> {
                val sign = if (ov.kind == OverlayKind.BLINK_LEFT) +1f else -1f
                if (JeepSpriteEngine.isFacingCamera(0f, 0f, 1f, angleIdx, -0.02f)) {
                    val pFront = JeepSpriteEngine.projectPoint(sign * 0.405f, 0.625f, 1.548f, angleIdx, bob, manifest)
                    drawAmberPulse(c, pFront.sx, pFront.sy, max(1.6f, pFront.scale * 0.042f))
                }
                if (JeepSpriteEngine.isFacingCamera(sign, 0f, 0.2f, angleIdx, -0.05f)) {
                    val pSide = JeepSpriteEngine.projectPoint(sign * 0.822f, 0.70f, 1.40f, angleIdx, bob, manifest)
                    drawAmberPulse(c, pSide.sx, pSide.sy, max(1.4f, pSide.scale * 0.032f))
                }
                if (JeepSpriteEngine.isFacingCamera(0f, 0f, -1f, angleIdx, -0.05f)) {
                    val pRear = JeepSpriteEngine.projectPoint(sign * 0.605f, 0.895f, -1.505f, angleIdx, bob, manifest)
                    drawAmberPulse(c, pRear.sx, pRear.sy, max(1.6f, pRear.scale * 0.044f))
                }
            }

            OverlayKind.WIPERS -> {
                if (!JeepSpriteEngine.isFacingCamera(0f, 0.482f, 0.876f, angleIdx, 0.02f)) return
                val angDeg = 12f + frame.wiperAngleNorm * 82f
                val rad = angDeg * PI / 180.0
                val len = 0.34f
                for (px in floatArrayOf(+0.09f, -0.29f)) {
                    val p0 = JeepSpriteEngine.projectPoint(px, 1.15f, 0.50f, angleIdx, bob, manifest)
                    val tipX = px + (cos(rad) * len).toFloat()
                    val upProj = (sin(rad) * len).toFloat()
                    val tipY = 1.15f + upProj * 0.8762f
                    val tipZ = 0.50f - upProj * 0.4820f
                    val p1 = JeepSpriteEngine.projectPoint(tipX, tipY, tipZ, angleIdx, bob, manifest)
                    strokePaint.color = 0xFF0A101C.toInt()
                    strokePaint.strokeWidth = 2.0f
                    c.drawLine(p0.sx, p0.sy, p1.sx, p1.sy, strokePaint)
                }
            }

            OverlayKind.DOOR_DRIVER_OPEN,
            OverlayKind.DOOR_PASSENGER_OPEN,
            OverlayKind.TAILGATE_OPEN,
            OverlayKind.REAR_GLASS_OPEN,
            OverlayKind.HOOD_OPEN -> {
                val (wx, wy, wz, tag) = when (ov.kind) {
                    OverlayKind.DOOR_DRIVER_OPEN -> QuadSpec(+0.72f, 0.92f, +0.10f, "DRV")
                    OverlayKind.DOOR_PASSENGER_OPEN -> QuadSpec(-0.72f, 0.92f, +0.10f, "PAS")
                    OverlayKind.TAILGATE_OPEN -> QuadSpec(0.0f, 0.88f, -1.68f, "GATE")
                    OverlayKind.REAR_GLASS_OPEN -> QuadSpec(0.0f, 1.48f, -1.46f, "GLS")
                    OverlayKind.HOOD_OPEN -> QuadSpec(0.0f, 1.08f, +1.05f, "HOOD")
                    else -> QuadSpec(0f, 0f, 0f, "")
                }
                val p = JeepSpriteEngine.projectPoint(wx, wy, wz, angleIdx, bob, manifest)
                val bw = 14f
                val bh = 7f
                overlayPaint.color = 0xD8E87C1E.toInt()
                c.drawRect(p.sx - bw, p.sy - bh, p.sx + bw, p.sy + bh, overlayPaint)
                strokePaint.color = 0xFF0A101C.toInt()
                strokePaint.strokeWidth = 1f
                c.drawRect(p.sx - bw, p.sy - bh, p.sx + bw, p.sy + bh, strokePaint)
                badgeTextPaint.textSize = 7f
                c.drawText(tag, p.sx, p.sy + 2.5f, badgeTextPaint)
            }
        }
    }

    private fun drawAmberPulse(c: Canvas, sx: Float, sy: Float, r: Float) {
        overlayPaint.color = 0xAAFFA353.toInt()
        c.drawRect(sx - r * 1.6f, sy - r * 1.6f, sx + r * 1.6f, sy + r * 1.6f, overlayPaint)
        overlayPaint.color = 0xFFFFB84D.toInt()
        c.drawRect(sx - r, sy - r, sx + r, sy + r, overlayPaint)
    }

    private data class QuadSpec(val wx: Float, val wy: Float, val wz: Float, val tag: String)

    fun release() {
        onAtlasReady = null
        loaderPool.shutdownNow()
        atlasCache.evictAll()
    }
}
