package com.wolfcodes.offline

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * The publish pack (items 10, 12 and 16, Mostafa 20/12): two covers, a 15-second teaser and the
 * text that goes with them, all produced from the film the app just rendered.
 *
 * Everything here works from the finished MP4 - one decoded frame for the covers, and a stream
 * copy of the encoded samples for the teaser - so the pack costs seconds and never re-renders a
 * frame of the film (item 16's own condition).
 */
object WolfPublishPack {

    const val COVER_LANDSCAPE_WIDTH = 1920
    const val COVER_LANDSCAPE_HEIGHT = 1080
    /** Item 12: the vertical cover's crop window, before the scale to the story size. */
    const val VERTICAL_WINDOW_WIDTH = 608
    const val VERTICAL_WINDOW_HEIGHT = 1080
    const val VERTICAL_COVER_WIDTH = 1080
    const val VERTICAL_COVER_HEIGHT = 1920
    /** Item 16: the teaser's length. */
    const val TEASER_MILLIS = 15_000L

    /**
     * The landscape cover: one frame of the film, at the film's own size.
     *
     * A frame that is already 1920x1080 is returned as it is; anything else is scaled to fit
     * and centred, because a cover that is not the platform's size is a cover that gets
     * letterboxed by the platform instead.
     */
    fun landscapeCover(frame: Bitmap): Bitmap {
        if (frame.width == COVER_LANDSCAPE_WIDTH && frame.height == COVER_LANDSCAPE_HEIGHT) return frame
        val out = Bitmap.createBitmap(COVER_LANDSCAPE_WIDTH, COVER_LANDSCAPE_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        val scale = maxOf(
            COVER_LANDSCAPE_WIDTH.toFloat() / frame.width,
            COVER_LANDSCAPE_HEIGHT.toFloat() / frame.height
        )
        val drawWidth = (frame.width * scale).roundToInt()
        val drawHeight = (frame.height * scale).roundToInt()
        val left = (COVER_LANDSCAPE_WIDTH - drawWidth) / 2
        val top = (COVER_LANDSCAPE_HEIGHT - drawHeight) / 2
        canvas.drawBitmap(frame, Rect(0, 0, frame.width, frame.height),
            Rect(left, top, left + drawWidth, top + drawHeight), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /**
     * The vertical cover (item 12): a 608x1080 window slid horizontally onto the subject's own
     * X, then scaled to 1080x1920.
     *
     * [subjectCentreFraction] is the subject's bounding-box centre as a fraction of the frame
     * width. The window is placed so that centre lands on its middle, then clamped so it never
     * leaves the frame: a crop that runs off the edge would have to invent pixels.
     */
    fun verticalCover(frame: Bitmap, subjectCentreFraction: Float): Bitmap {
        val windowLeft = (subjectCentreFraction * frame.width - VERTICAL_WINDOW_WIDTH / 2f)
            .roundToInt()
            .coerceIn(0, (frame.width - VERTICAL_WINDOW_WIDTH).coerceAtLeast(0))
        val sourceTop = ((frame.height - VERTICAL_WINDOW_HEIGHT) / 2).coerceAtLeast(0)
        val source = Bitmap.createBitmap(
            frame,
            windowLeft,
            sourceTop,
            minOf(VERTICAL_WINDOW_WIDTH, frame.width - windowLeft),
            minOf(VERTICAL_WINDOW_HEIGHT, frame.height - sourceTop)
        )
        val out = Bitmap.createBitmap(VERTICAL_COVER_WIDTH, VERTICAL_COVER_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(
            source,
            Rect(0, 0, source.width, source.height),
            Rect(0, 0, VERTICAL_COVER_WIDTH, VERTICAL_COVER_HEIGHT),
            Paint(Paint.FILTER_BITMAP_FLAG)
        )
        if (source !== frame) source.recycle()
        return out
    }

    /**
     * Where the subject is, as a fraction of the frame width, measured off the frame itself.
     *
     * The subject is the brightest large body in the frame, which is what both the figure's
     * skin and the animal's coat are against these floors. Columns whose bright pixels are
     * fewer than a twentieth of the frame height are ignored, so a lit wall or a lamp does not
     * drag the centre off the subject.
     */
    fun subjectCentreFraction(frame: Bitmap): Float {
        val width = frame.width
        val height = frame.height
        val pixels = IntArray(width * height)
        frame.getPixels(pixels, 0, width, 0, 0, width, height)
        var lumaTotal = 0.0
        for (pixel in pixels) {
            lumaTotal += (Color.red(pixel) * 0.299 + Color.green(pixel) * 0.587 + Color.blue(pixel) * 0.114)
        }
        val mean = lumaTotal / pixels.size
        val threshold = (mean * 1.35).coerceAtLeast(40.0)
        val perColumn = IntArray(width)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val pixel = pixels[row + x]
                val luma = Color.red(pixel) * 0.299 + Color.green(pixel) * 0.587 + Color.blue(pixel) * 0.114
                if (luma > threshold) perColumn[x]++
            }
        }
        val minimum = height / 20
        var weighted = 0.0
        var count = 0.0
        for (x in 0 until width) {
            if (perColumn[x] < minimum) continue
            weighted += x.toDouble() * perColumn[x]
            count += perColumn[x]
        }
        if (count <= 0.0) return 0.5f
        return (weighted / count / width).toFloat().coerceIn(0f, 1f)
    }

    /** One frame of the film at [atMillis], decoded from the finished file. */
    fun frameAt(video: File, atMillis: Long): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(video.absolutePath)
            retriever.getFrameAtTime(atMillis * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * The 15-second teaser (item 16): a stream copy of the film's peak, not a re-render.
     *
     * The samples are copied as they are, so the teaser's picture is bit-for-bit the film's,
     * and the only work is finding the keyframe at or before [startMillis] and stopping when
     * the duration is up. Both tracks are copied: the teaser used to carry the picture alone,
     * which threw away the narrator and the effects bed on the one clip that is meant to sell
     * the film, and a social upload with no audio reads as a broken file.
     */
    fun teaser(video: File, output: File, startMillis: Long, durationMillis: Long = TEASER_MILLIS): Long {
        val extractor = MediaExtractor()
        extractor.setDataSource(video.absolutePath)
        var videoIndex = -1
        var videoFormat: MediaFormat? = null
        var audioIndex = -1
        var audioFormat: MediaFormat? = null
        for (index in 0 until extractor.trackCount) {
            val candidate = extractor.getTrackFormat(index)
            val mime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
            if (videoIndex < 0 && mime.startsWith("video/")) {
                videoIndex = index
                videoFormat = candidate
            } else if (audioIndex < 0 && mime.startsWith("audio/")) {
                audioIndex = index
                audioFormat = candidate
            }
        }
        require(videoIndex >= 0 && videoFormat != null) { "لا يوجد مسار فيديو في الملف" }
        if (output.exists()) output.delete()
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val outVideo = muxer.addTrack(videoFormat!!)
        val outAudio = if (audioFormat != null) muxer.addTrack(audioFormat) else -1
        muxer.start()
        val bufferSize = maxOf(
            videoFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE),
            audioFormat?.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) ?: 0
        ).coerceAtLeast(1 shl 20)
        val buffer = ByteBuffer.allocateDirect(bufferSize)
        val info = android.media.MediaCodec.BufferInfo()
        var lastPresentation = 0L
        try {
            extractor.selectTrack(videoIndex)
            extractor.seekTo(startMillis * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val startedAt = extractor.sampleTime
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val presentation = extractor.sampleTime
                if (presentation - startedAt > durationMillis * 1000L) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = (presentation - startedAt).coerceAtLeast(0L)
                info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                    android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                muxer.writeSampleData(outVideo, buffer, info)
                lastPresentation = info.presentationTimeUs
                extractor.advance()
            }
            if (outAudio >= 0) {
                extractor.unselectTrack(videoIndex)
                extractor.selectTrack(audioIndex)
                extractor.seekTo(startedAt, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                while (true) {
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val presentation = extractor.sampleTime - startedAt
                    if (presentation > durationMillis * 1000L) break
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = presentation.coerceAtLeast(0L)
                    info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                        android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    muxer.writeSampleData(outAudio, buffer, info)
                    extractor.advance()
                }
            }
        } finally {
            runCatching { muxer.stop() }
            runCatching { muxer.release() }
            extractor.release()
        }
        return lastPresentation / 1000L
    }

    /** The text that goes with the pack: what the film is, and what to say about it. */
    fun packText(title: String, durationSeconds: Int, placeName: String, horrorType: String): String = buildString {
        appendLine("WOLF CODE S — حزمة نشر")
        appendLine("========================")
        appendLine()
        appendLine("العنوان: $title")
        appendLine("المدة: $durationSeconds ثانية")
        appendLine("المقاس: 1920x1080 — 24 إطار/ثانية")
        appendLine("المكان: $placeName")
        appendLine("نمط الرعب: $horrorType")
        appendLine()
        appendLine("الوصف:")
        appendLine("فيلم رعب قصير، من غير موسيقى: الصوت كله مؤثرات ومحيط، والصورة كلها من مكان واحد")
        appendLine("بيتغيّر من دافي لبارد. اللي بيتفرّج بيمشي مع الراوي في نفس الطريق، واللي واقف في الآخر")
        appendLine("مش هو اللي بيتبع.")
        appendLine()
        appendLine("الملفات:")
        appendLine("- cover_landscape.png — 1920x1080")
        appendLine("- cover_vertical.png — 1080x1920 (نافذة 608x1080 على مركز الكيان)")
        appendLine("- teaser_15s.mp4 — 15 ثانية من الذروة، قصّ بلا إعادة رندر")
        appendLine("- publish_pack.txt — الملف ده")
        appendLine()
        appendLine("هاشتاجات: #رعب #فيلم_قصير #رعب_عربي #WOLFCODES")
    }
}
