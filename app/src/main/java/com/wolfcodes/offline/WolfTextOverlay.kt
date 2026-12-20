package com.wolfcodes.offline

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.nio.ByteBuffer

/**
 * Draws the story's on-screen lines into the rendered frame.
 *
 * The renderer reads each frame back as RGBA bytes before the encoder sees it, so the text is
 * composited into those bytes: no second render pass, no extra material, and the same code
 * works for the preview and the export (R-2.4).
 *
 * A line is rasterised once into a bitmap and then blended per frame with the cue's fade, so
 * a two-second line costs one rasterisation and a buffer copy per frame.
 */
class WolfTextOverlay(private val width: Int, private val height: Int) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
        // A soft shadow keeps the line readable where it crosses a lit wall or the figure.
        setShadowLayer(6f, 0f, 2f, Color.argb(220, 0, 0, 0))
    }

    /** Rasterised lines, keyed by text and placement, so a repeated line costs nothing. */
    private val cache = HashMap<String, Bitmap>()

    /**
     * Composites [cue] into [rgba] at [alpha].
     *
     * [rgba] is the frame the renderer read back: width * height * 4 bytes, RGBA order.
     */
    fun stamp(rgba: ByteBuffer, cue: WolfHorrorTypographyEngine.Cue, alpha: Float) {
        if (alpha <= 0.01f) return
        val bitmap = rasterise(cue)
        val originX = marginX(cue.placement)
        val originY = marginY(cue.placement, bitmap.height)
        blend(rgba, bitmap, originX, originY, alpha)
    }

    /** Draws a line into a transparent bitmap at the frame's width. */
    private fun rasterise(cue: WolfHorrorTypographyEngine.Cue): Bitmap {
        val key = "${cue.placement}|${cue.text}"
        cache[key]?.let { return it }
        val textSize = height * 0.052f
        paint.textSize = textSize
        val available = width - 2 * marginX(cue.placement)
        // A line that still does not fit is shrunk rather than clipped: the text is the
        // approved line, so it is never trimmed.
        val measured = paint.measureText(cue.text)
        if (measured > available && measured > 0f) {
            paint.textSize = textSize * (available / measured)
        }
        val bitmapWidth = width
        val bitmapHeight = (paint.textSize * 2.2f).toInt().coerceAtLeast(8)
        val bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (isSubtitle(cue.placement)) {
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(
                cue.text,
                bitmapWidth / 2f,
                paint.textSize * 1.4f,
                paint
            )
            paint.textAlign = Paint.Align.LEFT
        } else {
            canvas.drawText(cue.text, marginX(cue.placement).toFloat(), paint.textSize * 1.4f, paint)
        }
        cache[key] = bitmap
        return bitmap
    }

    /** Left edge of the line for a placement, in pixels. */
    private fun marginX(placement: WolfHorrorTypographyEngine.Placement): Int =
        when (placement) {
            WolfHorrorTypographyEngine.Placement.UPPER_LEFT,
            WolfHorrorTypographyEngine.Placement.MID_LEFT -> (width * 0.07f).toInt()
            WolfHorrorTypographyEngine.Placement.UPPER_RIGHT,
            WolfHorrorTypographyEngine.Placement.MID_RIGHT -> (width * 0.07f).toInt()
            // The subtitle band is a translation line: it runs the full width of the safe
            // area, centred, which is where a viewer expects a film's subtitles (RM-2).
            WolfHorrorTypographyEngine.Placement.SUBTITLE_BOTTOM,
            WolfHorrorTypographyEngine.Placement.SUBTITLE_LEFT ->
                (width * WolfHorrorTypographyEngine.SUBTITLE_SIDE_MARGIN_FRACTION).toInt()
            // The right half, when the subject stands on the left of the band.
            WolfHorrorTypographyEngine.Placement.SUBTITLE_RIGHT -> (width * 0.52f).toInt()
        }

    /** Top edge of the line for a placement, in pixels. */
    private fun marginY(placement: WolfHorrorTypographyEngine.Placement, lineHeight: Int): Int =
        when (placement) {
            WolfHorrorTypographyEngine.Placement.UPPER_LEFT,
            WolfHorrorTypographyEngine.Placement.UPPER_RIGHT -> (height * 0.10f).toInt()
            WolfHorrorTypographyEngine.Placement.MID_LEFT,
            WolfHorrorTypographyEngine.Placement.MID_RIGHT ->
                (height * 0.46f).toInt() - lineHeight / 2
            // The band's own top edge: the line sits inside the safe area and never reaches
            // the bottom margin (RM-2).
            WolfHorrorTypographyEngine.Placement.SUBTITLE_BOTTOM,
            WolfHorrorTypographyEngine.Placement.SUBTITLE_LEFT,
            WolfHorrorTypographyEngine.Placement.SUBTITLE_RIGHT ->
                (height * WolfHorrorTypographyEngine.SUBTITLE_BAND_TOP_FRACTION).toInt()
        }

    /** True when the placement is the film's subtitle band, which is drawn centred. */
    fun isSubtitle(placement: WolfHorrorTypographyEngine.Placement): Boolean =
        placement == WolfHorrorTypographyEngine.Placement.SUBTITLE_BOTTOM ||
            placement == WolfHorrorTypographyEngine.Placement.SUBTITLE_LEFT ||
            placement == WolfHorrorTypographyEngine.Placement.SUBTITLE_RIGHT

    /**
     * Alpha-blends [bitmap] into [rgba] at ([originX], [originY]).
     *
     * Kept as a plain function of bytes so the arithmetic can be checked without a device.
     */
    fun blend(
        rgba: ByteBuffer,
        bitmap: Bitmap,
        originX: Int,
        originY: Int,
        alpha: Float
    ) {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val clampedAlpha = alpha.coerceIn(0f, 1f)
        for (y in 0 until bitmap.height) {
            val frameY = originY + y
            if (frameY < 0 || frameY >= height) continue
            for (x in 0 until bitmap.width) {
                val frameX = originX + x
                if (frameX < 0 || frameX >= width) continue
                val pixel = pixels[y * bitmap.width + x]
                val sourceAlpha = ((pixel ushr 24) and 0xFF) / 255f * clampedAlpha
                if (sourceAlpha <= 0.004f) continue
                val index = (frameY * width + frameX) * 4
                val srcR = (pixel shr 16) and 0xFF
                val srcG = (pixel shr 8) and 0xFF
                val srcB = pixel and 0xFF
                rgba.put(index, mix(rgba.get(index), srcR, sourceAlpha))
                rgba.put(index + 1, mix(rgba.get(index + 1), srcG, sourceAlpha))
                rgba.put(index + 2, mix(rgba.get(index + 2), srcB, sourceAlpha))
            }
        }
    }

    private fun mix(destination: Byte, source: Int, alpha: Float): Byte {
        val dst = destination.toInt() and 0xFF
        val value = (source * alpha + dst * (1f - alpha)).toInt().coerceIn(0, 255)
        return value.toByte()
    }

    fun release() {
        cache.values.forEach { it.recycle() }
        cache.clear()
    }
}
