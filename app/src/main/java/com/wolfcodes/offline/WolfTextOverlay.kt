package com.wolfcodes.offline

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Shader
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
class WolfTextOverlay(
    private val width: Int,
    private val height: Int,
    /**
     * The film's own typeface - Aref Ruqaa Ink, the font the roadmap decides (section 13) and
     * the one the app already budgets for. It is passed in rather than looked up here so the
     * overlay stays a rasteriser: the caller owns the asset and its licence.
     */
    filmTypeface: Typeface? = null
) {

    private companion object {
        /** The surveillance frame's own opacity: readable, never brighter than the subject. */
        const val SURVEILLANCE_ALPHA = 170

        /** The page's own words. It is the rules the story breaks (item 22's pattern). */
        const val DOCUMENT_HEADING = "قواعد البيت"
        const val DOCUMENT_NOTE = "لا تفتح الباب بعد منتصف الليل" 
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        // `this.` on the left: inside apply the name `typeface` is the Paint's own property,
        // and the constructor's parameter is the one that carries the film's font.
        this.typeface = filmTypeface ?: Typeface.create(Typeface.SERIF, Typeface.NORMAL)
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
    fun stamp(
        rgba: ByteBuffer,
        cue: WolfHorrorTypographyEngine.Cue,
        alpha: Float,
        visibleText: String = cue.text
    ) {
        if (alpha <= 0.01f) return
        // R-10.8: the line is revealed a share of a word per frame, so what is drawn is the
        // prefix the engine has uncovered, not the whole cue. A line that has not started
        // yet draws nothing at all.
        if (visibleText.isEmpty()) return
        val bitmap = rasterise(cue, visibleText)
        val originX = marginX(cue.placement)
        val originY = marginY(cue.placement, bitmap.height)
        blend(rgba, bitmap, originX, originY, alpha)
    }

    /** Draws a line into a transparent bitmap at the frame's width. */
    private fun rasterise(cue: WolfHorrorTypographyEngine.Cue, visibleText: String): Bitmap {
        val key = "${cue.placement}|$visibleText"
        cache[key]?.let { return it }
        val textSize = height * WolfHorrorTypographyEngine.SUBTITLE_TEXT_SIZE_FRACTION
        paint.textSize = textSize
        val available = width - 2 * marginX(cue.placement)
        // A line that still does not fit is shrunk rather than clipped: the text is the
        // approved line, so it is never trimmed.
        val measured = paint.measureText(visibleText)
        if (measured > available && measured > 0f) {
            paint.textSize = textSize * (available / measured)
        }
        val bitmapWidth = width
        val bitmapHeight = (paint.textSize * 2.2f).toInt().coerceAtLeast(8)
        val baseline = paint.textSize * 1.4f
        // R-10.21: the ink runs from fresh blood at the start of the line to dried dark red at
        // its end. One shader on one draw call, because Arabic is shaped as a whole line -
        // drawing glyph by glyph would break the joins.
        //
        // The ramp spans the LINE, not the frame. It used to run from the frame's left edge to
        // its right edge, so a centred line sat in the middle of the ramp where the ink is
        // already dark, and the bright end of the ramp was drawn over empty frame. That is why
        // the frames of run 52485842874 showed a line barely brighter than the wall.
        val centre = bitmapWidth / 2f
        val drawnWidth = paint.measureText(visibleText).coerceAtMost(available.toFloat())
        val textLeft = if (isSubtitle(cue.placement)) centre - drawnWidth / 2f else marginX(cue.placement).toFloat()
        val textRight = textLeft + drawnWidth
        val ink = LinearGradient(
            textLeft, 0f, textRight.coerceAtLeast(textLeft + 1f), 0f,
            intArrayOf(
                WolfTensionTextStyle.inkColour(0f),
                WolfTensionTextStyle.inkColour(0.55f),
                WolfTensionTextStyle.inkColour(1f)
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        paint.shader = ink
        // The glyphs are drawn first, into their own bitmap, because the drips need to know
        // where the ink actually is. The first delivery put a drip at every ninth column of the
        // whole frame and drew a dashed red band under the empty space either side of the line.
        val glyphs = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
        val glyphCanvas = Canvas(glyphs)
        if (isSubtitle(cue.placement)) {
            paint.textAlign = Paint.Align.CENTER
            glyphCanvas.drawText(visibleText, centre, baseline, paint)
            paint.textAlign = Paint.Align.LEFT
        } else {
            glyphCanvas.drawText(visibleText, marginX(cue.placement).toFloat(), baseline, paint)
        }
        val covered = coveredColumns(glyphs, baseline)
        val bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // The drips are drawn UNDER the glyphs, not over them: the first delivery's review frames
        // showed the line as a red smear because a drip every three pixels ran through the words.
        // Fewer of them, thinner, shorter, behind the text, and only where a glyph ends.
        val dripPaint = Paint(paint).apply {
            strokeWidth = 1.2f
            alpha = 200
        }
        for (column in WolfTensionTextStyle.dripColumns(visibleText, bitmapWidth) { covered[it] }) {
            val length = WolfTensionTextStyle.dripLength(visibleText, column)
            canvas.drawLine(
                column.toFloat(), baseline,
                column.toFloat(), baseline + length, dripPaint
            )
        }
        // Mostafa (30/12): the last letters of a line vanished where the ink ramps to its dark
        // end over a dark wall. A soft near-black copy of the same glyphs sits behind them,
        // offset by a pixel and a half, so every letter keeps a floor to sit on. It is a copy of
        // the rasterised line, not an outline: Arabic joins are already shaped by the time the
        // glyphs exist, and stroking them would thicken the joins as well as the edges.
        val shadow = Paint().apply {
            colorFilter = PorterDuffColorFilter(0xFF060404.toInt(), PorterDuff.Mode.SRC_IN)
            alpha = 150
        }
        canvas.drawBitmap(glyphs, 1.5f, 1.5f, shadow)
        canvas.drawBitmap(glyphs, 0f, 0f, null)
        glyphs.recycle()
        paint.shader = null
        erode(bitmap, visibleText)
        cache[key] = bitmap
        return bitmap
    }

    /**
     * Which columns of [glyphs] hold a letter body, read back from the rasteriser itself.
     *
     * Only the band between the top of the x-height and the baseline is sampled: that is where a
     * letter's body sits, and it is the band a drip runs off. Reading the pixels is the only
     * honest answer for Arabic, whose shaped glyphs cannot be mapped back to characters.
     */
    private fun coveredColumns(glyphs: Bitmap, baseline: Float): BooleanArray {
        val covered = BooleanArray(glyphs.width)
        val top = (baseline - glyphs.height * 0.62f).toInt().coerceAtLeast(0)
        val bottom = baseline.toInt().coerceAtMost(glyphs.height - 1)
        if (bottom < top) return covered
        val row = IntArray(glyphs.width)
        for (y in top..bottom) {
            glyphs.getPixels(row, 0, glyphs.width, 0, y, glyphs.width, 1)
            for (x in 0 until glyphs.width) {
                if ((row[x] ushr 24) > 0x40) covered[x] = true
            }
        }
        return covered
    }

    /**
     * The surveillance frame (item 19): four corner brackets and a running timecode.
     *
     * The owner asked for a surveillance / found-footage frame with a counter on the shots
     * that suit it. It is drawn into the same read-back frame as the lines, so it costs one
     * small bitmap per frame - the timecode changes every frame, so it cannot be cached the
     * way a line is - and nothing in the render path changes.
     */
    fun stampSurveillance(rgba: ByteBuffer, frameIndex: Int, fps: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bracket = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(SURVEILLANCE_ALPHA, 235, 240, 235)
            style = Paint.Style.STROKE
            strokeWidth = (height * 0.0035f).coerceAtLeast(2f)
        }
        val arm = height * 0.06f
        val inset = height * 0.045f
        // Four corners, each two strokes.
        canvas.drawLine(inset, inset, inset + arm, inset, bracket)
        canvas.drawLine(inset, inset, inset, inset + arm, bracket)
        canvas.drawLine(width - inset, inset, width - inset - arm, inset, bracket)
        canvas.drawLine(width - inset, inset, width - inset, inset + arm, bracket)
        canvas.drawLine(inset, height - inset, inset + arm, height - inset, bracket)
        canvas.drawLine(inset, height - inset, inset, height - inset - arm, bracket)
        canvas.drawLine(width - inset, height - inset, width - inset - arm, height - inset, bracket)
        canvas.drawLine(width - inset, height - inset, width - inset, height - inset - arm, bracket)
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(SURVEILLANCE_ALPHA, 240, 245, 240)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            textSize = height * 0.028f
            textAlign = Paint.Align.LEFT
        }
        val totalSeconds = frameIndex / fps
        val timecode = "CAM 02   " + "%02d:%02d:%02d:%02d".format(
            totalSeconds / 3600,
            (totalSeconds / 60) % 60,
            totalSeconds % 60,
            frameIndex % fps
        )
        canvas.drawText(timecode, inset + arm * 0.35f, inset + label.textSize * 1.6f, label)
        blend(rgba, bitmap, 0, 0, 1f)
        bitmap.recycle()
    }

    /**
     * The diegetic document (item 8): a page the story itself is holding, for 48 frames.
     *
     * It is drawn as a page and not as a subtitle - cream paper, dark ruled lines, a torn edge
     * on the right - because the point of the item is that the document belongs to the world
     * and the camera has found it, not that the film is talking to the viewer.
     */
    fun stampDocument(rgba: ByteBuffer, alpha: Float) {
        if (alpha <= 0.01f) return
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val pageLeft = width * 0.18f
        val pageTop = height * 0.14f
        val pageRight = width * 0.82f
        val pageBottom = height * 0.86f
        val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(238, 226, 216, 196)
            style = Paint.Style.FILL
        }
        canvas.drawRect(pageLeft, pageTop, pageRight, pageBottom, paper)
        val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 58, 50, 40)
            strokeWidth = (height * 0.0028f).coerceAtLeast(1.5f)
        }
        // Ruled lines: the page reads as a document even before the type is legible.
        val lines = 11
        val firstY = pageTop + height * 0.09f
        val step = (pageBottom - firstY - height * 0.06f) / (lines - 1)
        for (index in 0 until lines) {
            val y = firstY + step * index
            val inset = width * 0.03f
            canvas.drawLine(pageLeft + inset, y, pageRight - inset, y, rule)
        }
        // The heading, and the rule that matters: a document with a hand-written note on it.
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 40, 32, 24)
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            textSize = height * 0.042f
            textAlign = Paint.Align.LEFT
        }
        canvas.drawText(DOCUMENT_HEADING, pageLeft + width * 0.03f, pageTop + height * 0.07f, ink)
        val note = Paint(ink).apply {
            typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
            textSize = height * 0.030f
        }
        canvas.drawText(DOCUMENT_NOTE, pageLeft + width * 0.03f, pageBottom - height * 0.025f, note)
        blend(rgba, bitmap, 0, 0, alpha)
        bitmap.recycle()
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
     * Eats holes in the ink (R-10.21): the line reads as carved and drying, not printed.
     *
     * Deterministic per text and pixel, so the same frame re-renders identically.
     */
    private fun erode(bitmap: Bitmap, text: String) {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var changed = false
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                val index = y * bitmap.width + x
                val pixel = pixels[index]
                if ((pixel ushr 24) == 0) continue
                if (!WolfTensionTextStyle.isEroded(text, x, y, bitmap.height)) continue
                pixels[index] = pixel and 0x00FFFFFF
                changed = true
            }
        }
        if (changed) bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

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
