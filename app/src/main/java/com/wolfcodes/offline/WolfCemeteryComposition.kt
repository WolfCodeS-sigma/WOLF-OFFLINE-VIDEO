package com.wolfcodes.offline

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.abs

/**
 * The graves the cemetery plate does not have (Mostafa, 30/12, item 2).
 *
 * `story/backgrounds/cemetery.jpg` is a CC0 night photograph of a dirt road with one tree and a
 * single stone in the middle distance. The owner's review of the ninety-second film: "اللقطة
 * الحالية تبدو كطريق ترابي خالٍ" - the shot reads as an empty dirt road, not a graveyard. He asked
 * for a clear row of graves and headstones in the foreground and the middle of the frame under
 * the moonlight, and for an open grave - a pit with raised dirt edges - in the camera's focus on
 * the line «لقيت قبر مفتوح».
 *
 * The row is drawn over the plate rather than searched for in another photograph: the plate is
 * the place the plan chose, and a second image would be a different graveyard. Every stone is a
 * dark silhouette with a moonlit edge, because the film's key light is the moon and a stone that
 * is brighter than the ground would read as a lit object, not as a stone at night.
 *
 * Everything is a function of the shot's own progress, so the same frame renders the same
 * picture (R-2.6), and nothing here allocates a bitmap.
 */
internal object WolfCemeteryComposition {

    /** Where the ground meets the row of stones, as a fraction of the frame's height. */
    private const val HORIZON = 0.62f

    /** Stones across the frame, front row first. */
    private val ROW = floatArrayOf(
        // x (fraction of width), width, height, lean
        0.07f, 0.085f, 0.150f, -3f,
        0.22f, 0.070f, 0.120f, 2f,
        0.40f, 0.062f, 0.100f, -1f,
        0.58f, 0.075f, 0.130f, 1f,
        0.76f, 0.080f, 0.145f, -2f,
        0.92f, 0.070f, 0.115f, 2f
    )

    /** A second, smaller row further back, so the field reads as rows and not as a fence. */
    private val BACK_ROW = floatArrayOf(
        0.13f, 0.045f, 0.070f, 1f,
        0.33f, 0.040f, 0.062f, -1f,
        0.52f, 0.042f, 0.066f, 2f,
        0.70f, 0.038f, 0.058f, -2f,
        0.86f, 0.044f, 0.068f, 1f
    )

    private val stone = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val earth = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val rect = RectF()

    /**
     * Draws the row and, when [openGrave] is on, the pit.
     *
     * [progress] is the shot's own 0..1 clock: the row drifts a few pixels with it so the graves
     * belong to the camera move instead of sitting on a still.
     */
    fun draw(canvas: Canvas, width: Int, height: Int, progress: Float, openGrave: Boolean) {
        val t = progress.coerceIn(0f, 1f)
        val drift = (t - 0.5f) * width * 0.02f
        val saved = canvas.save()
        try {
            drawRow(canvas, width, height, drift, BACK_ROW, far = true)
            drawRow(canvas, width, height, drift * 1.6f, ROW, far = false)
            if (openGrave) drawOpenGrave(canvas, width, height, t, drift)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    private fun drawRow(
        canvas: Canvas,
        width: Int,
        height: Int,
        drift: Float,
        row: FloatArray,
        far: Boolean
    ) {
        val groundY = height * if (far) HORIZON - height * 0.055f else HORIZON
        var index = 0
        while (index + 3 < row.size) {
            val centreX = row[index] * width + drift * if (far) 0.5f else 1f
            val stoneWidth = row[index + 1] * width
            val stoneHeight = row[index + 2] * height
            val lean = row[index + 3]
            drawStone(canvas, centreX, groundY, stoneWidth, stoneHeight, lean, far)
            index += 4
        }
    }

    /**
     * One headstone: a slab with a rounded top, a moonlit edge on the side the moon is on, and a
     * contact shadow at its foot so it stands on the ground rather than floating over it.
     */
    private fun drawStone(
        canvas: Canvas,
        centreX: Float,
        groundY: Float,
        stoneWidth: Float,
        stoneHeight: Float,
        lean: Float,
        far: Boolean
    ) {
        val top = groundY - stoneHeight
        val left = centreX - stoneWidth / 2f
        val right = centreX + stoneWidth / 2f
        path.reset()
        path.moveTo(left, groundY)
        path.lineTo(left + lean * 0.3f, top + stoneHeight * 0.30f)
        path.quadTo(left + lean * 0.3f, top, centreX + lean * 0.3f, top)
        path.quadTo(right + lean * 0.3f, top, right + lean * 0.3f, top + stoneHeight * 0.30f)
        path.lineTo(right, groundY)
        path.close()

        stone.color = if (far) Color.rgb(26, 26, 30) else Color.rgb(17, 17, 20)
        canvas.drawPath(path, stone)

        // The moon sits high and to the right in this shot: the right edge and the crown take a
        // thin cold highlight, and nothing else on the stone is lit.
        rim.color = if (far) Color.argb(38, 150, 158, 172) else Color.argb(58, 176, 184, 198)
        rim.strokeWidth = (stoneWidth * 0.028f).coerceAtLeast(1f)
        path.reset()
        path.moveTo(right + lean * 0.3f, top + stoneHeight * 0.30f)
        path.quadTo(right + lean * 0.3f, top, centreX + lean * 0.3f, top)
        path.lineTo(centreX + lean * 0.3f - stoneWidth * 0.12f, top + stoneHeight * 0.03f)
        canvas.drawPath(path, rim)

        earth.color = Color.argb(if (far) 70 else 110, 8, 7, 6)
        rect.set(left - stoneWidth * 0.12f, groundY - stoneHeight * 0.02f, right + stoneWidth * 0.12f, groundY + stoneHeight * 0.06f)
        canvas.drawOval(rect, earth)
    }

    /**
     * The open grave: a rectangular pit in the near ground with the spoil heaped around its rim.
     *
     * It fades in over the first fifth of the shot and is only drawn while the line says it is
     * there, so the frame and the narration agree.
     */
    private fun drawOpenGrave(canvas: Canvas, width: Int, height: Int, progress: Float, drift: Float) {
        val fade = (progress / 0.2f).coerceIn(0f, 1f)
        if (fade <= 0.01f) return
        val centreX = width * 0.46f + drift * 0.8f
        val centreY = height * 0.845f
        val halfHeight = height * 0.075f
        val farHalf = width * 0.105f
        val nearHalf = width * 0.150f
        val farY = centreY - halfHeight
        val nearY = centreY + halfHeight

        // The test frame that went to the owner had the pit built out of scattered translucent
        // ovals and it read as flat plastic discs lying on the road. What makes a hole read as a
        // hole is the order of four simple bands, not texture: a contact shadow on the ground
        // around the cut, a ring of thrown-out earth on top of that shadow, the pit itself in
        // near-black, and one thin line of moonlight on the far lip.
        drawPit(canvas, centreX, farY, nearY, farHalf, nearHalf, 1.16f, Color.argb((120 * fade).toInt(), 0, 0, 0))
        drawPit(canvas, centreX, farY, nearY, farHalf, nearHalf, 1.09f, Color.argb((125 * fade).toInt(), 50, 42, 32))

        // The pit: the near wall is in shadow, the far wall catches a little moonlight.
        hole.shader = LinearGradient(
            centreX, nearY, centreX, farY,
            Color.argb((250 * fade).toInt(), 2, 2, 3),
            Color.argb((225 * fade).toInt(), 40, 36, 30),
            Shader.TileMode.CLAMP
        )
        drawPit(canvas, centreX, farY, nearY, farHalf, nearHalf, 1f, null)
        hole.shader = null

        // The far lip: the one line the moon finds on the edge of the cut.
        rim.color = Color.argb((92 * fade).toInt(), 154, 162, 176)
        rim.strokeWidth = (height * 0.0028f).coerceAtLeast(1f)
        canvas.drawLine(centreX - farHalf * 0.94f, farY, centreX + farHalf * 0.94f, farY, rim)

        // The near lip stays dark, so the hole keeps its depth against the ground in front of it.
        rim.color = Color.argb((110 * fade).toInt(), 78, 66, 50)
        rim.strokeWidth = (height * 0.0030f).coerceAtLeast(1f)
        canvas.drawLine(centreX - nearHalf * 0.96f, nearY, centreX + nearHalf * 0.96f, nearY, rim)

        // Two small clods thrown clear of the rim, so the edge is broken and not ruled.
        earth.color = Color.argb((110 * fade).toInt(), 58, 48, 37)
        rect.set(centreX - farHalf * 1.55f, farY - height * 0.012f, centreX - farHalf * 1.10f, farY + height * 0.014f)
        canvas.drawOval(rect, earth)
        rect.set(centreX + nearHalf * 1.18f, nearY - height * 0.016f, centreX + nearHalf * 1.62f, nearY + height * 0.012f)
        canvas.drawOval(rect, earth)
    }

    /** One trapezoid of the pit, grown by [grow] around the same centre, filled with [colour]. */
    private fun drawPit(
        canvas: Canvas,
        centreX: Float,
        farY: Float,
        nearY: Float,
        farHalf: Float,
        nearHalf: Float,
        grow: Float,
        colour: Int?
    ) {
        path.reset()
        path.moveTo(centreX - farHalf * grow, farY - (nearY - farY) * (grow - 1f) * 0.5f)
        path.lineTo(centreX + farHalf * grow, farY - (nearY - farY) * (grow - 1f) * 0.5f)
        path.lineTo(centreX + nearHalf * grow, nearY + (nearY - farY) * (grow - 1f) * 0.5f)
        path.lineTo(centreX - nearHalf * grow, nearY + (nearY - farY) * (grow - 1f) * 0.5f)
        path.close()
        if (colour != null) {
            earth.color = colour
            canvas.drawPath(path, earth)
        } else {
            canvas.drawPath(path, hole)
        }
    }

    /** True when this line is the one the owner asked the open grave to appear under. */
    fun speaksOfTheOpenGrave(caption: String): Boolean {
        val text = caption.replace('ـ', ' ')
        return text.contains("قبر مفتوح") ||
            (text.contains("قبر") && text.contains("مفتوح")) ||
            (abs(text.length) > 0 && text.contains("حفرة") && text.contains("قبر"))
    }
}
