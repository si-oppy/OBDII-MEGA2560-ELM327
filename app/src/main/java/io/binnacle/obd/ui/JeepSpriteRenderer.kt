package io.binnacle.obd.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the approved chibi isometric Jeep sprites: base frame plus layered overlays, with body
 * paint tinting and nearest-neighbor scaling. Layers composite as
 * BEHIND (far-side doors) -> base minus ERASE masks -> OVER (near doors, lights, wipers).
 */
class JeepSpriteRenderer(context: Context) {
    private val assets = context.assets
    val manifest: JeepSpriteManifest = runCatching {
        assets.open(JeepSpriteManifest.ASSET_PATH).bufferedReader().use { JeepSpriteManifest.parse(it.readText()) }
    }.getOrElse { JeepSpriteManifest() }

    private val tileW = manifest.tileWidth
    private val tileH = manifest.tileHeight
    private val tileRect = Rect(0, 0, tileW, tileH)
    private val dstRect = RectF()

    // Reusable offscreen buffers (no per-frame allocations)
    private val compositeBitmap = Bitmap.createBitmap(tileW, tileH, Bitmap.Config.ARGB_8888)
    private val compositeCanvas = Canvas(compositeBitmap)
    private val bodyBitmap = Bitmap.createBitmap(tileW, tileH, Bitmap.Config.ARGB_8888)
    private val bodyCanvas = Canvas(bodyBitmap)
    private val tintPixels = IntArray(tileW * tileH)

    private val pixelPaint = Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
        isDither = false
    }
    private val erasePaint = Paint(pixelPaint).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }

    private val decodeOptions = BitmapFactory.Options().apply {
        inScaled = false
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }

    // The whole approved pack decodes to ~3.4 MB, so every sprite stays cached once used.
    private val sprites = HashMap<String, Bitmap?>()
    private val tinted = HashMap<String, Bitmap>()
    private var tintedColor = 0

    private fun sprite(path: String?): Bitmap? {
        if (path == null) return null
        return sprites.getOrPut(path) {
            runCatching { assets.open(path).use { BitmapFactory.decodeStream(it, null, decodeOptions) } }.getOrNull()
        }
    }

    /** Sprite with body paint recolored, cached per color. */
    private fun paintedSprite(path: String?, bodyColor: Int): Bitmap? {
        val src = sprite(path) ?: return null
        if (bodyColor == 0 || path == null) return src
        if (bodyColor != tintedColor) {
            tinted.values.forEach { it.recycle() }
            tinted.clear()
            tintedColor = bodyColor
        }
        return tinted.getOrPut(path) {
            val w = src.width
            val h = src.height
            val px = if (w * h == tintPixels.size) tintPixels else IntArray(w * h)
            src.getPixels(px, 0, w, 0, 0, w, h)
            JeepSpriteEngine.recolorPixels(px, bodyColor)
            Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        }
    }

    fun draw(canvas: Canvas, viewWidth: Int, viewHeight: Int, frame: ResolvedSpriteFrame, bodyColor: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        val base = paintedSprite(frame.baseAssetPath, bodyColor)
            ?: paintedSprite(manifest.resolveBase(MotionMode.OFF, SteerState.CENTER, 0), bodyColor)
            ?: return
        val dy = frame.bobPx.toFloat()

        compositeBitmap.eraseColor(0)
        for (ov in frame.overlays) {
            if (ov.layer == OverlayLayer.BEHIND) overlayBitmap(ov, bodyColor)?.let {
                compositeCanvas.drawBitmap(it, 0f, dy, pixelPaint)
            }
        }

        bodyBitmap.eraseColor(0)
        bodyCanvas.drawBitmap(base, 0f, 0f, pixelPaint)
        for (ov in frame.overlays) {
            if (ov.layer == OverlayLayer.ERASE) sprite(ov.assetPath)?.let {
                bodyCanvas.drawBitmap(it, 0f, dy, erasePaint)
            }
        }
        compositeCanvas.drawBitmap(bodyBitmap, 0f, 0f, pixelPaint)

        for (ov in frame.overlays) {
            if (ov.layer == OverlayLayer.OVER) overlayBitmap(ov, bodyColor)?.let {
                compositeCanvas.drawBitmap(it, 0f, dy, pixelPaint)
            }
        }

        // Aspect-fit the sprite inside the panel viewport
        val padBottom = viewHeight * 0.04f
        val availH = max(1f, viewHeight - padBottom)
        val scale = min(viewWidth / tileW.toFloat(), availH / tileH.toFloat())
        val dw = tileW * scale
        val dh = tileH * scale
        val left = (viewWidth - dw) * 0.5f
        val top = (availH - dh) * 0.52f
        dstRect.set(left, top, left + dw, top + dh)
        canvas.drawBitmap(compositeBitmap, tileRect, dstRect, pixelPaint)
    }

    private fun overlayBitmap(ov: OverlaySpec, bodyColor: Int): Bitmap? =
        if (ov.kind.isPainted) paintedSprite(ov.assetPath, bodyColor) else sprite(ov.assetPath)

    fun release() {
        tinted.values.forEach { it.recycle() }
        tinted.clear()
        sprites.clear()
    }
}
