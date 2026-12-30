package com.wolfcodes.offline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import java.nio.ByteBuffer

/**
 * The 2.5D path for the environment families no place in the catalog serves (item 9.5).
 *
 * Seven families - forest, ruins, cave, cemetery, prison, hotel, store - have no 3D room to
 * build: `WolfEnvironmentCoverage` reports them empty, and building them out of procedural
 * boxes is what the owner ruled out. What they do have is a licensed CC0 still, so this draws
 * the family from that still with the app's own 2.5D engine: the depth-layered camera move
 * (`Wolf25DCinematicImageEngine`), the family's light and fog, and nothing modelled by hand.
 *
 * The renderer writes finished 1920x1080 RGBA frames into the same direct buffer the Filament
 * path writes into, so the encoder, the timestamp pass and the audio plan downstream do not
 * care which engine drew the frame.
 */
internal object Wolf25DFamilyRenderer {

    const val WIDTH = 1920
    const val HEIGHT = 1080

    /** The plate's breathing: a push-in from 1.06 to 1.09, and a sway well inside that margin. */
    internal const val BREATH_SCALE_START = 1.06f
    internal const val BREATH_SCALE_TRAVEL = 0.03f
    internal const val BREATH_SWAY_X = 0.012f
    internal const val BREATH_SWAY_Y = 0.008f

    /**
     * The plate's own breathing for a shot [progress] of 0..1: scale, then x and y offset.
     *
     * Kept as a pure function so the movement can be checked without a device: the scale only
     * ever grows, so the last frame is never the first one, and the offsets stay inside the
     * margin that scale creates. A plate that stops moving reads as a frozen frame even when
     * its neighbours differ.
     */
    internal fun breath(progress: Float): FloatArray {
        val t = progress.coerceIn(0f, 1f)
        val scale = BREATH_SCALE_START + BREATH_SCALE_TRAVEL * t
        val dx = WIDTH * BREATH_SWAY_X * kotlin.math.sin((t * 2.0 * Math.PI).toFloat())
        val dy = HEIGHT * BREATH_SWAY_Y * kotlin.math.sin((t * 4.0 * Math.PI).toFloat())
        return floatArrayOf(scale, dx, dy)
    }

    /**
     * The field of view the still is projected at. 80 degrees horizontal is a wide lens that
     * keeps a room readable without the panorama's edge curvature.
     */
    private const val RECTILINEAR_HORIZONTAL_FOV_DEGREES = 105.0



    /**
     * One empty family and the still that draws it.
     *
     * `atmosphere` is the 2.5D engine's own light rig for the family (a cold wash and a
     * heartbeat for the ghost-adjacent rooms, rain for the open ones), and `fog` is the haze
     * strength this renderer lays over the plate: a lit room reads as depth, a flat plate reads
     * as a photograph.
     */
    data class Family(
        val id: String,
        val arabic: String,
        val background: String,
        val atmosphere: WolfUploadedImageEngine.Atmosphere,
        val fog: Float,
        val cameraMove: WolfUploadedImageEngine.CameraMove,
        /** How warm the night grade is: 0 is blue moonlight, 1 is a lit room. */
        val gradeWarmth: Double = 0.3,
        /** Saturation left after the grade; a daylight still carries too much of it. */
        val gradeSaturation: Double = 0.5,
        /** Contrast around the grade's pivot. */
        val gradeContrast: Double = 1.18,
        /** Overall light left in the plate: the single biggest lever on the mood. */
        val gradeLift: Double = 0.52,
        /**
         * Where the lens looks inside the panorama. A panorama's middle is not always the
         * interesting part - the cemetery's is empty sky with the graves at the edge - so each
         * family names its own yaw and pitch instead of every plate being centred on nothing.
         */
        val yawDegrees: Double = 0.0,
        val pitchDegrees: Double = 6.0
    )

    val FAMILIES: List<Family> = listOf(
        Family("forest", "غابة", "story/backgrounds/forest.jpg", WolfUploadedImageEngine.Atmosphere.FOREST, 0.55f, WolfUploadedImageEngine.CameraMove.SLOW_PUSH, 0.35, 0.55, 1.15, 0.66, 0.0, 6.0),
        Family("ruins", "أطلال", "story/backgrounds/ruins.jpg", WolfUploadedImageEngine.Atmosphere.GHOST, 0.62f, WolfUploadedImageEngine.CameraMove.REVEAL, 0.28, 0.48, 1.22, 0.58, 0.0, 4.0),
        // R-21.7: the cave carried the heaviest veil of the eight families (fog 0.70, alpha 105 of
        // 138/152/176 over the lower 58% of the frame) over a plate that is a bright daytime
        // panorama of a grey rock face. Run 52528188368's segment 3 came back as grey noise -
        // mean 43.85, spread 84.2, the flattest of the four segments. The veil is cut to 0.34,
        // the plate is left a little more light and contrast, and the lens looks 24 degrees off
        // the rock at the middle of the panorama, where the cave mouth and its foliage are.
        Family("cave", "كهف", "story/backgrounds/cave.jpg", WolfUploadedImageEngine.Atmosphere.CORRIDOR, 0.34f, WolfUploadedImageEngine.CameraMove.SLOW_PUSH, 0.24, 0.58, 1.24, 0.66, 24.0, 2.0),
        Family("cemetery", "مقبرة", "story/backgrounds/cemetery.jpg", WolfUploadedImageEngine.Atmosphere.CEMETERY, 0.60f, WolfUploadedImageEngine.CameraMove.LEFT_TRACK, 0.18, 0.42, 1.22, 0.54, 18.0, -6.0),
        Family("prison", "سجن", "story/backgrounds/prison.jpg", WolfUploadedImageEngine.Atmosphere.CORRIDOR, 0.52f, WolfUploadedImageEngine.CameraMove.SLOW_PULL, 0.30, 0.48, 1.20, 0.56, 0.0, 2.0),
        Family("hotel", "فندق", "story/backgrounds/hotel.jpg", WolfUploadedImageEngine.Atmosphere.DOOR, 0.45f, WolfUploadedImageEngine.CameraMove.SLOW_PUSH, 0.62, 0.62, 1.10, 0.70, 0.0, 0.0),
        Family("store", "مخزن", "story/backgrounds/store.jpg", WolfUploadedImageEngine.Atmosphere.QUIET, 0.58f, WolfUploadedImageEngine.CameraMove.RIGHT_TRACK, 0.30, 0.50, 1.20, 0.58, 0.0, 2.0),
        // The catalog's tomb family has no place either, and its still arrived last: an
        // archaeological burial site at night, which is the family's own description.
        Family("tomb", "مدفن أثري", "story/backgrounds/tomb.jpg", WolfUploadedImageEngine.Atmosphere.CORRIDOR, 0.62f, WolfUploadedImageEngine.CameraMove.LEFT_TRACK, 0.24, 0.46, 1.24, 0.54, 0.0, 0.0)
    )

    fun family(id: String): Family? = FAMILIES.firstOrNull { it.id == id }

    fun backgroundPath(id: String): String? = family(id)?.background

    /** True when this family is drawn by the 2.5D path rather than by Filament. */
    fun handles(id: String): Boolean = family(id) != null

    /**
     * One family, drawn frame by frame.
     *
     * The still is decoded once, cut into the engine's depth layers once, and then every frame
     * is one canvas pass over the layers plus the family's fog. Nothing is rebuilt per frame,
     * because a 540-frame segment would otherwise re-segment the plate 540 times.
     */
    class Frame(context: Context, private val family: Family) {

        private val plate: Bitmap = load(context, family)
        private val layers: WolfImageDepthSegmenter.Layers = WolfImageDepthSegmenter.segment(plate)
        /**
         * The source rect is in the layer bitmaps' own pixels, not the plate's: the segmenter
         * analyses at a reduced size (768 px / 262k pixels), and passing the plate's size here
         * drew the whole still into a third of the frame with black beside it - the frame
         * 092513 proved it before this line existed.
         */
        private val source = Rect(0, 0, layers.background.width, layers.background.height)
        private val plan = WolfUploadedImageEngine.MotionPlan(
            cameraMove = family.cameraMove,
            atmosphere = family.atmosphere,
            intensity = 0.85f,
            focusX = 0.5f,
            focusY = 0.55f
        )
        private val frameBitmap: Bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(frameBitmap)
        private val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fogPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, HEIGHT * 0.42f, 0f, HEIGHT.toFloat(),
                intArrayOf(Color.TRANSPARENT, Color.argb((family.fog * 150f).toInt().coerceIn(0, 150), 138, 152, 176)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        /** True while the line on screen is the one that says the grave is open. */
        private var openGrave: Boolean = false

        /** Called per frame by the exporter, so the pit is on screen with its own sentence. */
        fun setOpenGrave(on: Boolean) {
            openGrave = on
        }

        /** The last frame's subject box, when the plate has one: the 2.5D path has no figure. */
        fun lastSubjectBox(): FloatArray? = null

        /** Stand weight for the contact shadow: the 2.5D path draws no figure to stand. */
        fun lastStandWeight(): Float = 0f

        /**
         * Draws frame [frameIndex] of [frameCount] into [rgba] as RGBA8888, the layout the
         * encoder's read-back expects. The buffer is filled from the first byte, so the caller
         * does not have to clear it first.
         */
        fun renderFrame(frameIndex: Int, frameCount: Int, fps: Int, rgba: ByteBuffer) {
            val progress = if (frameCount <= 1) 1f else frameIndex.toFloat() / (frameCount - 1).toFloat()
            // The plate keeps breathing to its last frame (Mostafa, 25/12): the engine's own
            // camera pose is subtle enough that a still family reads as a frozen frame, so the
            // plate gets a slow push-in that never stops and a lateral sway on top of it. Both
            // are a function of progress, so the movement is there on the last frame too.
            val platePose = breath(progress)
            canvas.save()
            canvas.translate(WIDTH * 0.5f + platePose[1], HEIGHT * 0.5f + platePose[2])
            canvas.scale(platePose[0], platePose[0])
            canvas.translate(-WIDTH * 0.5f, -HEIGHT * 0.5f)
            Wolf25DCinematicImageEngine.render(
                canvas, WIDTH, HEIGHT, 0, 0, progress, plan, layers, source
            )
            // Mostafa (30/12, item 2): the cemetery plate is a dirt road with a single stone in
            // it, so the row of graves and the open pit are drawn here - inside the plate's own
            // camera transform, so they drift with the shot, and before the haze and the
            // vignette, so the night falls on them like it falls on the photograph.
            if (family.id == "cemetery") {
                WolfCemeteryComposition.draw(canvas, WIDTH, HEIGHT, progress, openGrave)
            }
            canvas.restore()
            // The haze goes on after the camera pass: it is the room's air, not part of the
            // plate, and it drifts with the shot instead of sitting still on the still.
            val drift = (progress - 0.5f) * 0.10f
            canvas.save()
            canvas.translate(0f, HEIGHT * drift)
            canvas.drawRect(0f, -HEIGHT.toFloat(), WIDTH.toFloat(), HEIGHT * 1.6f, fogPaint)
            canvas.restore()
            // The night closes in at the edges: a deeper vignette than the engine's own, so the
            // eye stays in the middle of the frame the way it does on the 3D shots.
            vignettePaint.shader = RadialGradient(
                WIDTH * 0.5f, HEIGHT * 0.46f, kotlin.math.max(WIDTH, HEIGHT) * 0.62f,
                intArrayOf(Color.TRANSPARENT, Color.argb(96, 2, 3, 6)),
                floatArrayOf(0.30f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), vignettePaint)
            vignettePaint.shader = null
            frameBitmap.copyPixelsToBuffer(rgba)
        }

        fun release() {
            runCatching { layers.recycle() }
            runCatching { if (!frameBitmap.isRecycled) frameBitmap.recycle() }
            runCatching { if (!plate.isRecycled) plate.recycle() }
        }

        private fun load(context: Context, family: Family): Bitmap {
            val decoded = context.assets.open(family.background).use { stream ->
                BitmapFactory.decodeStream(stream)
            } ?: error("خلفية العائلة ${family.id} مش مقروءة: ${family.background}")
            // The Poly Haven previews are 2:1 equirectangular panoramas. Cropping or stretching
            // one into 16:9 keeps the panorama's curvature at the edges - trees bend and the
            // horizon wraps (frames 095424 and 100850). What a lens sees is a rectilinear view,
            // so the plate is projected to one, then graded to the film's night look: the
            // plate on its own is a daylight stock photograph, which is not the film.
            val projected = rectilinear(decoded, RECTILINEAR_HORIZONTAL_FOV_DEGREES)
            decoded.recycle()
            val graded = grade(projected, family)
            if (graded !== projected) projected.recycle()
            return Bitmap.createScaledBitmap(graded, WIDTH, HEIGHT, true).also {
                if (it !== graded) graded.recycle()
            }
        }

        /**
         * Projects an equirectangular panorama into a rectilinear (pinhole) view of
         * [horizontalFovDegrees], centred on the panorama's middle.
         *
         * Every output pixel is a ray: the pixel gives a direction in camera space, the direction
         * gives a longitude and a latitude, and that reads the panorama with bilinear sampling.
         * No library and no shader - the same arithmetic a lens does.
         */
        private fun rectilinear(source: Bitmap, horizontalFovDegrees: Double): Bitmap {
            val yawOffset = Math.toRadians(family.yawDegrees)
            val pitchOffset = Math.toRadians(family.pitchDegrees)
            // Projected straight at the frame's own size: projecting at twice the source width
            // and then scaling down cost 23 MB of ints per family on top of the grade's own
            // array, which is what pushed the eight-family test past its slot in Phase 17.
            val width = WIDTH
            val height = HEIGHT
            val srcWidth = source.width
            val srcHeight = source.height
            val src = IntArray(srcWidth * srcHeight)
            source.getPixels(src, 0, srcWidth, 0, 0, srcWidth, srcHeight)
            val out = IntArray(width * height)
            val tanHalfH = kotlin.math.tan(Math.toRadians(horizontalFovDegrees) / 2.0)
            val tanHalfV = tanHalfH * height.toDouble() / width.toDouble()
            for (y in 0 until height) {
                val ny = (1.0 - 2.0 * (y + 0.5) / height) * tanHalfV
                for (x in 0 until width) {
                    val nx = (2.0 * (x + 0.5) / width - 1.0) * tanHalfH
                    val length = kotlin.math.sqrt(nx * nx + ny * ny + 1.0)
                    // The lens looks a little above the horizon: centred on it, a wide lens
                    // spends half the frame on the ground, which is what frame 161xxx showed.
                    val pitch = kotlin.math.asin((ny / length).coerceIn(-1.0, 1.0)) + pitchOffset
                    val yaw = kotlin.math.atan2(nx, 1.0) + yawOffset
                    val u = (yaw / (2.0 * Math.PI) + 0.5) * (srcWidth - 1)
                    val v = (0.5 - pitch / Math.PI) * (srcHeight - 1)
                    out[y * width + x] = sampleBilinear(src, srcWidth, srcHeight, u, v)
                }
            }
            return Bitmap.createBitmap(out, width, height, Bitmap.Config.ARGB_8888)
        }

        private fun sampleBilinear(
            pixels: IntArray,
            width: Int,
            height: Int,
            u: Double,
            v: Double
        ): Int {
            val x0 = u.toInt().coerceIn(0, width - 1)
            val y0 = v.toInt().coerceIn(0, height - 1)
            val x1 = (x0 + 1).coerceAtMost(width - 1)
            val y1 = (y0 + 1).coerceAtMost(height - 1)
            val fx = (u - x0).coerceIn(0.0, 1.0)
            val fy = (v - y0).coerceIn(0.0, 1.0)
            var result = 0xFF shl 24
            for (shift in intArrayOf(16, 8, 0)) {
                val p00 = ((pixels[y0 * width + x0] shr shift) and 0xFF).toDouble()
                val p10 = ((pixels[y0 * width + x1] shr shift) and 0xFF).toDouble()
                val p01 = ((pixels[y1 * width + x0] shr shift) and 0xFF).toDouble()
                val p11 = ((pixels[y1 * width + x1] shr shift) and 0xFF).toDouble()
                val top = p00 + (p10 - p00) * fx
                val bottom = p01 + (p11 - p01) * fx
                val value = (top + (bottom - top) * fy).toInt().coerceIn(0, 255)
                result = result or (value shl shift)
            }
            return result
        }

        /**
         * The film's night grade on a daylight plate.
         *
         * A licensed still of a forest at noon is not a horror scene. This takes the light out
         * of it (a cool, dark multiply), pulls the saturation down, lifts the contrast so the
         * shadows still read, and adds a vertical haze that thickens towards the floor - the
         * same mood the 3D room gets from its own lighting, so a 2.5D scene and a 3D scene can
         * sit next to each other in one film.
         */
        private fun grade(source: Bitmap, family: Family): Bitmap {
            val width = source.width
            val height = source.height
            val pixels = IntArray(width * height)
            source.getPixels(pixels, 0, width, 0, 0, width, height)
            val warmth = family.gradeWarmth
            val saturation = family.gradeSaturation
            val contrast = family.gradeContrast
            val lift = family.gradeLift
            for (index in pixels.indices) {
                val pixel = pixels[index]
                var r = ((pixel shr 16) and 0xFF) / 255.0
                var g = ((pixel shr 8) and 0xFF) / 255.0
                var b = (pixel and 0xFF) / 255.0
                // Night light: blue is kept, red is pulled, green sits between.
                val tintR = 0.55 + 0.25 * warmth
                val tintG = 0.62 + 0.15 * warmth
                val tintB = 0.86 - 0.20 * warmth
                r = r * tintR * lift
                g = g * tintG * lift
                b = b * tintB * lift
                // Desaturate towards the pixel's own luma.
                val luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
                r = luma + (r - luma) * saturation
                g = luma + (g - luma) * saturation
                b = luma + (b - luma) * saturation
                // Contrast around a low pivot, so the deep shadows stay deep.
                r = ((r - 0.42) * contrast + 0.42).coerceIn(0.0, 1.0)
                g = ((g - 0.42) * contrast + 0.42).coerceIn(0.0, 1.0)
                b = ((b - 0.42) * contrast + 0.42).coerceIn(0.0, 1.0)
                // Haze: more of it lower in the frame, where the ground and the air meet.
                val haze = family.fog * 0.22 * ((index / width).toDouble() / height)
                r = r * (1.0 - haze) + 0.10 * haze
                g = g * (1.0 - haze) + 0.12 * haze
                b = b * (1.0 - haze) + 0.16 * haze
                pixels[index] = (0xFF shl 24) or
                    ((r * 255).toInt().coerceIn(0, 255) shl 16) or
                    ((g * 255).toInt().coerceIn(0, 255) shl 8) or
                    (b * 255).toInt().coerceIn(0, 255)
            }
            return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        }
    }
}
