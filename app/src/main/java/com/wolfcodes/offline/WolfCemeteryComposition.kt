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

    /**
     * Where the thrown-out earth sits around the pit: side (-1 left, 1 right), how far along the
     * pit from the far edge to the near one (0..1), how far out from the rim, and the clod's
     * own radii as fractions of the frame's width and height.
     */
    private val SPOIL = floatArrayOf(
        -1f, 0.05f, 1.10f, 0.070f, 0.020f,
        1f, 0.02f, 1.08f, 0.060f, 0.018f,
        -1f, 0.35f, 1.12f, 0.062f, 0.019f,
        1f, 0.32f, 1.10f, 0.068f, 0.021f,
        -1f, 0.68f, 1.16f, 0.074f, 0.023f,
        1f, 0.66f, 1.14f, 0.078f, 0.024f,
        -1f, 0.95f, 1.22f, 0.086f, 0.026f,
        1f, 0.92f, 1.20f, 0.090f, 0.027f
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
        val centreY = height * 0.855f
        val halfHeight = height * 0.085f
        val farHalf = width * 0.115f
        val nearHalf = width * 0.165f
        val farY = centreY - halfHeight
        val nearY = centreY + halfHeight

        // A grave is dug as a rectangle, and seen from standing height its near edge is wider
        // than its far edge. The first cut of this was an ellipse and it read as a pool.
        //
        // The spoil is heaped, not poured: it is built out of overlapping clods of turned earth
        // around the rim. A single band around the hole looked like a wooden frame in the test
        // frame, which is exactly the kind of flat shape that reads as a graphic and not as a
        // place.
        val clods = SPOIL
        var clodIndex = 0
        while (clodIndex + 4 < clods.size) {
            val side = if (clods[clodIndex] < 0.5f) -1f else 1f
            val along = clods[clodIndex + 1]
            val half = farHalf + (nearHalf - farHalf) * along
            val y = farY + (nearY - farY) * along
            val cx = centreX + side * half * clods[clodIndex + 2]
            val rx = width * clods[clodIndex + 3]
            val ry = height * clods[clodIndex + 4]
            earth.color = Color.argb((86 * fade).toInt(), 48, 40, 30)
            rect.set(cx - rx, y - ry, cx + rx, y + ry)
            canvas.drawOval(rect, earth)
            clodIndex += 5
        }

        // The hole: the near wall is in shadow and the far wall catches a little moonlight, so
        // the pit has a direction instead of being a flat black shape.
        hole.shader = LinearGradient(
            centreX, nearY, centreX, farY,
            Color.argb((245 * fade).toInt(), 3, 3, 4),
            Color.argb((220 * fade).toInt(), 54, 49, 41),
            Shader.TileMode.CLAMP
        )
        path.reset()
        path.moveTo(centreX - farHalf, farY)
        path.lineTo(centreX + farHalf, farY)
        path.lineTo(centreX + nearHalf, nearY)
        path.lineTo(centreX - nearHalf, nearY)
        path.close()
        canvas.drawPath(path, hole)
        hole.shader = null

        // The far lip, where the moon finds the edge of the cut.
        rim.color = Color.argb((78 * fade).toInt(), 152, 160, 174)
        rim.strokeWidth = (height * 0.0026f).coerceAtLeast(1f)
        canvas.drawLine(centreX - farHalf * 0.90f, farY, centreX + farHalf * 0.90f, farY, rim)

        // The raised edge in front of the camera: the earth that came out, heaped along the
        // near side, with a lit crest line so it reads as a heap and not as a painted band.
        val crest = height * 0.026f
        earth.color = Color.argb((120 * fade).toInt(), 44, 36, 27)
        path.reset()
        path.moveTo(centreX - nearHalf * 1.26f, nearY + crest * 0.35f)
        path.quadTo(centreX - nearHalf * 0.45f, nearY + crest * 1.10f, centreX + nearHalf * 0.20f, nearY + crest * 0.85f)
        path.quadTo(centreX + nearHalf * 0.80f, nearY + crest * 0.65f, centreX + nearHalf * 1.26f, nearY + crest * 0.30f)
        path.lineTo(centreX + nearHalf * 1.26f, nearY + crest * 1.75f)
        path.lineTo(centreX - nearHalf * 1.26f, nearY + crest * 1.75f)
        path.close()
        canvas.drawPath(path, earth)

        hole.color = Color.argb((170 * fade).toInt(), 6, 6, 7)
        canvas.drawLine(centreX - nearHalf, nearY, centreX + nearHalf, nearY, hole)
        rim.color = Color.argb((46 * fade).toInt(), 126, 109, 88)
        path.reset()
        path.moveTo(centreX - nearHalf * 1.22f, nearY + crest * 0.42f)
        path.quadTo(centreX - nearHalf * 0.45f, nearY + crest * 1.12f, centreX + nearHalf * 0.20f, nearY + crest * 0.88f)
        path.quadTo(centreX + nearHalf * 0.80f, nearY + crest * 0.68f, centreX + nearHalf * 1.22f, nearY + crest * 0.38f)
        canvas.drawPath(path, rim)
    }

    /** True when this line is the one the owner asked the open grave to appear under. */
    fun speaksOfTheOpenGrave(caption: String): Boolean {
        val text = caption.replace('ـ', ' ')
        return text.contains("قبر مفتوح") ||
            (text.contains("قبر") && text.contains("مفتوح")) ||
            (abs(text.length) > 0 && text.contains("حفرة") && text.contains("قبر"))
    }
}
