package com.wolfcodes.offline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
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
        val cameraMove: WolfUploadedImageEngine.CameraMove
    )

    val FAMILIES: List<Family> = listOf(
        Family("forest", "غابة", "story/backgrounds/forest.jpg", WolfUploadedImageEngine.Atmosphere.FOREST, 0.55f, WolfUploadedImageEngine.CameraMove.SLOW_PUSH),
        Family("ruins", "أطلال", "story/backgrounds/ruins.jpg", WolfUploadedImageEngine.Atmosphere.GHOST, 0.62f, WolfUploadedImageEngine.CameraMove.REVEAL),
        Family("cave", "كهف", "story/backgrounds/cave.jpg", WolfUploadedImageEngine.Atmosphere.CORRIDOR, 0.70f, WolfUploadedImageEngine.CameraMove.SLOW_PUSH),
        Family("cemetery", "مقبرة", "story/backgrounds/cemetery.jpg", WolfUploadedImageEngine.Atmosphere.CEMETERY, 0.60f, WolfUploadedImageEngine.CameraMove.LEFT_TRACK),
        Family("prison", "سجن", "story/backgrounds/prison.jpg", WolfUploadedImageEngine.Atmosphere.CORRIDOR, 0.52f, WolfUploadedImageEngine.CameraMove.SLOW_PULL),
        Family("hotel", "فندق", "story/backgrounds/hotel.jpg", WolfUploadedImageEngine.Atmosphere.DOOR, 0.45f, WolfUploadedImageEngine.CameraMove.SLOW_PUSH),
        Family("store", "مخزن", "story/backgrounds/store.jpg", WolfUploadedImageEngine.Atmosphere.QUIET, 0.58f, WolfUploadedImageEngine.CameraMove.RIGHT_TRACK)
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
        private val fogPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, HEIGHT * 0.42f, 0f, HEIGHT.toFloat(),
                intArrayOf(Color.TRANSPARENT, Color.argb((family.fog * 96f).toInt().coerceIn(0, 96), 150, 165, 190)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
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
            Wolf25DCinematicImageEngine.render(
                canvas, WIDTH, HEIGHT, 0, 0, progress, plan, layers, source
            )
            // The haze goes on after the camera pass: it is the room's air, not part of the
            // plate, and it drifts with the shot instead of sitting still on the still.
            val drift = (progress - 0.5f) * 0.10f
            canvas.save()
            canvas.translate(0f, HEIGHT * drift)
            canvas.drawRect(0f, -HEIGHT.toFloat(), WIDTH.toFloat(), HEIGHT * 1.6f, fogPaint)
            canvas.restore()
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
            // The Poly Haven previews are 2:1 panoramas. Stretching one into 16:9 squashed the
            // whole horizon into the frame and bent the trees at the edges (frame 095424); the
            // still is cropped to the frame's own aspect first, so what is drawn is a real
            // camera view of the plate rather than a squeezed panorama.
            val targetAspect = WIDTH.toFloat() / HEIGHT.toFloat()
            val sourceAspect = decoded.width.toFloat() / decoded.height.toFloat()
            val cropWidth: Int
            val cropHeight: Int
            if (sourceAspect > targetAspect) {
                cropHeight = decoded.height
                cropWidth = (decoded.height * targetAspect).toInt().coerceAtMost(decoded.width)
            } else {
                cropWidth = decoded.width
                cropHeight = (decoded.width / targetAspect).toInt().coerceAtMost(decoded.height)
            }
            val crop = Bitmap.createBitmap(
                decoded,
                (decoded.width - cropWidth) / 2,
                (decoded.height - cropHeight) / 2,
                cropWidth,
                cropHeight
            )
            val scaled = Bitmap.createScaledBitmap(crop, WIDTH, HEIGHT, true).also {
                if (it !== crop) crop.recycle()
                if (decoded !== crop) decoded.recycle()
            }
            return scaled
        }
    }
}
