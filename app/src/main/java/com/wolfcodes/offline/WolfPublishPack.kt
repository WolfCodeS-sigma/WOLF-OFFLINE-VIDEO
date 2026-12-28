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

    /** The band the film burns its subtitle line into, as fractions of the frame height. */
    // The cover's subtitle band is the film's band, read from the typography engine so the two
    // cannot drift: a bigger line and a wider bottom margin (28/12 review) land in both.
    const val SUBTITLE_BAND_TOP_FRACTION =
        WolfHorrorTypographyEngine.SUBTITLE_BAND_TOP_FRACTION
    const val SUBTITLE_BAND_BOTTOM_FRACTION =
        WolfHorrorTypographyEngine.SUBTITLE_BAND_BOTTOM_FRACTION

    /** Luma a burned-in glyph reaches; the band's own floor is far below it. */
    private const val TEXT_LUMA = 170.0

    /** Glyphs leave holes; a bright surface that fills its box is not a line. */
    private const val MIN_GLYPH_DENSITY = 0.05

    /**
     * Breathing room between the line and the window's own edge.
     *
     * A line whose last glyph touches the crop's edge reads as cut even when every pixel of it
     * is inside: the cover is scaled 1.78x, so 24 frame pixels become 43 px of margin on the
     * story-size image.
     */
    const val LINE_MARGIN_PX = 24

    /** One line of text in the frame's own pixels. */
    data class Span(val left: Int, val right: Int) {
        val width: Int get() = right - left + 1
    }

    /**
     * The line the frame already carries in its subtitle band, or null when the band is empty.
     *
     * Measured off the frame rather than read from the cue plan, because the cover has to hold
     * the pixels the film actually burned in: the plan and the picture can drift apart and
     * nobody would see it until a cover came out with half a sentence on it.
     *
     * A lit wall is not a line. Bright pixels have to be no taller than one text line and no
     * denser than glyphs, or the band is reported as empty instead of as a line in the wrong
     * place - which is how a cover ends up cropped around a lamp.
     */
    fun subtitleSpan(frame: Bitmap): Span? {
        val top = (frame.height * SUBTITLE_BAND_TOP_FRACTION).toInt().coerceIn(0, frame.height)
        val bottom = (frame.height * SUBTITLE_BAND_BOTTOM_FRACTION).toInt().coerceIn(top, frame.height)
        val height = bottom - top
        if (height <= 0) return null
        val width = frame.width
        val pixels = IntArray(width * height)
        frame.getPixels(pixels, 0, width, 0, top, width, height)
        // A text row is one that runs across the frame: the narrator's legs in the band are a
        // few columns wide, so they never make a row look like a line of words.
        val minimumSpread = (width * 0.10f).toInt().coerceAtLeast(32)
        val rowBright = IntArray(height)
        val rowLeft = IntArray(height) { Int.MAX_VALUE }
        val rowRight = IntArray(height) { -1 }
        for (y in 0 until height) {
            val row = y * width
            var bright = 0
            var left = Int.MAX_VALUE
            var right = -1
            for (x in 0 until width) {
                val pixel = pixels[row + x]
                val luma = Color.red(pixel) * 0.299 + Color.green(pixel) * 0.587 + Color.blue(pixel) * 0.114
                if (luma <= TEXT_LUMA) continue
                bright++
                if (x < left) left = x
                if (x > right) right = x
            }
            rowBright[y] = bright
            rowLeft[y] = left
            rowRight[y] = right
        }
        fun isTextRow(y: Int): Boolean =
            rowBright[y] >= 8 && rowRight[y] - rowLeft[y] + 1 >= minimumSpread
        var bestStart = -1
        var bestLength = 0
        var start = -1
        for (y in 0..height) {
            val text = y < height && isTextRow(y)
            if (text && start < 0) start = y
            if (!text && start >= 0) {
                val length = y - start
                if (length > bestLength) {
                    bestLength = length
                    bestStart = start
                }
                start = -1
            }
        }
        if (bestStart < 0 || bestLength < 8) return null
        // One text line is 2.2 x 5.2% of the height; anything taller is a lit surface.
        if (bestLength > (frame.height * 0.11f).toInt().coerceAtLeast(1)) return null
        var left = Int.MAX_VALUE
        var right = -1
        var bright = 0
        for (y in bestStart until bestStart + bestLength) {
            if (rowLeft[y] < left) left = rowLeft[y]
            if (rowRight[y] > right) right = rowRight[y]
            bright += rowBright[y]
        }
        if (right < left) return null
        val area = (right - left + 1) * bestLength
        if (bright.toDouble() / area < MIN_GLYPH_DENSITY) return null
        return Span(left, right)
    }

    /**
     * Left edge of the vertical cover's crop window.
     *
     * The window is 608 px wide out of a 1920 px frame, so it can hold the subject or the line
     * but not always both: the film centres its line on x = 1094 (the overlay's own 134 px
     * margin plus half its 1920 px line bitmap), which is 239 px right of the frame's middle.
     * A line up to 608 px wide is therefore placed inside the window and the window is slid off
     * the subject's centre only as far as it must be to hold that line. A line wider than the
     * window returns null: no crop can hold it, so the caller has to find another frame instead
     * of shipping a cover with a cut sentence on it.
     *
     * [subjectCentreFraction] is the subject's centre as a fraction of the frame width.
     */
    fun verticalWindowLeft(
        subjectCentreFraction: Float,
        span: Span?,
        frameWidth: Int,
        windowWidth: Int = VERTICAL_WINDOW_WIDTH,
        margin: Int = LINE_MARGIN_PX
    ): Int? {
        val widest = (frameWidth - windowWidth).coerceAtLeast(0)
        val subjectX = (subjectCentreFraction * frameWidth).roundToInt()
        val subjectLeft = (subjectX - windowWidth / 2).coerceIn(0, widest)
        if (span == null) return subjectLeft
        if (span.width + 2 * margin > windowWidth) return null
        // The window has to start no later than the line's left edge (less its margin) and no
        // earlier than the offset that puts the line's right edge on the window's right edge.
        val lowest = (span.right + margin - windowWidth + 1).coerceIn(0, widest)
        val highest = (span.left - margin).coerceIn(0, widest)
        if (lowest > highest) return null
        // ... and it still has to hold the subject, or the cover trades its subject for a line.
        val lo = maxOf(lowest, (subjectX - windowWidth + 1).coerceAtLeast(0))
        val hi = minOf(highest, subjectX.coerceAtMost(widest))
        if (lo > hi) return null
        return subjectLeft.coerceIn(lo, hi)
    }

    /**
     * The vertical cover (item 12): the 608x1080 window at [windowLeft], scaled to 1080x1920.
     *
     * The window is placed by [verticalWindowLeft] and is never invented here: a crop that ran
     * off the frame would have to make pixels up.
     */
    fun verticalCover(frame: Bitmap, windowLeft: Int): Bitmap {
        val clampedLeft = windowLeft.coerceIn(0, (frame.width - VERTICAL_WINDOW_WIDTH).coerceAtLeast(0))
        val sourceTop = ((frame.height - VERTICAL_WINDOW_HEIGHT) / 2).coerceAtLeast(0)
        val source = Bitmap.createBitmap(
            frame,
            clampedLeft,
            sourceTop,
            minOf(VERTICAL_WINDOW_WIDTH, frame.width - clampedLeft),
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
     * One exact frame at [atMillis], not the keyframe before it.
     *
     * [frameAt] asks for the nearest sync sample, which is the right answer for a cover that
     * only has to be a strong frame. Choosing the frame *because of the line on it* needs the
     * frame that is really there, or the scan would keep re-reading the same keyframe and
     * report every line as steady.
     */
    private fun exactFrameAt(video: File, atMillis: Long): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(video.absolutePath)
            retriever.getFrameAtTime(atMillis * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** How far either side of the peak the vertical cover looks for a frame whose line fits. */
    const val VERTICAL_SCAN_STEP_MILLIS = 250L
    const val VERTICAL_SCAN_STEPS = 40

    /** The frame and window a vertical cover is cut from, and what put it there. */
    data class VerticalPick(
        val frame: Bitmap,
        val windowLeft: Int,
        val millis: Long,
        val span: Span?,
        val movedForLine: Boolean
    )

    /**
     * The frame and window the vertical cover is cut from.
     *
     * The peak frame is used whenever its own line fits the window. When it does not - the
     * film's lines run to about 990 px and the window is 608 - the nearest frame either side of
     * the peak whose line does fit is used instead. A line only counts when it is the same a
     * quarter of a second either side, because a line that is still typing is a shorter line and
     * a cover may not show half a sentence.
     *
     * Returns null when nothing within the scan distance qualifies, so the caller falls back to
     * the subject's own window and the pack text says so rather than pretending.
     */
    fun verticalPick(
        film: File,
        peakFrame: Bitmap,
        peakMillis: Long,
        durationMillis: Long
    ): VerticalPick? {
        val peakSpan = subtitleSpan(peakFrame)
        val peakWindow = verticalWindowLeft(subjectCentreFraction(peakFrame), peakSpan, peakFrame.width)
        if (peakWindow != null) return VerticalPick(peakFrame, peakWindow, peakMillis, peakSpan, false)
        for (step in 1..VERTICAL_SCAN_STEPS) {
            for (sign in intArrayOf(-1, 1)) {
                val millis = peakMillis + sign * step * VERTICAL_SCAN_STEP_MILLIS
                if (millis < 0L || millis > durationMillis - 500L) continue
                val candidate = exactFrameAt(film, millis) ?: continue
                val span = subtitleSpan(candidate)
                if (span == null || span.width + 2 * LINE_MARGIN_PX > VERTICAL_WINDOW_WIDTH) {
                    candidate.recycle()
                    continue
                }
                if (!steadyLine(film, millis, span)) {
                    candidate.recycle()
                    continue
                }
                val window = verticalWindowLeft(subjectCentreFraction(candidate), span, candidate.width)
                if (window == null) {
                    candidate.recycle()
                    continue
                }
                return VerticalPick(candidate, window, millis, span, true)
            }
        }
        return null
    }

    /** True when the same line is on the frame a quarter of a second either side: it is typed. */
    private fun steadyLine(film: File, millis: Long, span: Span): Boolean {
        for (offset in longArrayOf(-VERTICAL_SCAN_STEP_MILLIS, VERTICAL_SCAN_STEP_MILLIS)) {
            val at = millis + offset
            if (at < 0L) continue
            val other = exactFrameAt(film, at) ?: return false
            val otherSpan = subtitleSpan(other)
            other.recycle()
            if (otherSpan == null) return false
            if (kotlin.math.abs(otherSpan.left - span.left) > 4) return false
            if (kotlin.math.abs(otherSpan.right - span.right) > 4) return false
        }
        return true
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
    fun packText(
        title: String,
        durationSeconds: Int,
        coverPlace: String,
        horrorType: String,
        verticalCover: String
    ): String = buildString {
        appendLine("شفرة الذئب S — حزمة نشر")
        appendLine("========================")
        appendLine()
        appendLine("العنوان: $title")
        appendLine("المدة: $durationSeconds ثانية")
        appendLine("المقاس: 1920x1080 — 24 إطار/ثانية")
        // The covers are cut from one frame of the film, so the place they show is the place of
        // that frame - not a summary of the twelve places the film walks through. The old line
        // named the street while both covers came from the 1.5 m passage, which is exactly the
        // contradiction a reviewer read in the pack.
        appendLine("مكان الغلافين: $coverPlace")
        appendLine("نمط الرعب: $horrorType")
        appendLine()
        appendLine("الوصف:")
        appendLine("فيلم رعب قصير، من غير موسيقى: الصوت كله مؤثرات ومحيط، والصورة كلها من مكان واحد")
        appendLine("بيتغيّر من دافي لبارد. اللي بيتفرّج بيمشي مع الراوي في نفس الطريق، واللي واقف في الآخر")
        appendLine("مش هو اللي بيتبع.")
        appendLine()
        appendLine("الملفات:")
        appendLine("- cover_landscape.png — 1920x1080")
        appendLine("- cover_vertical.png — 1080x1920")
        for (line in verticalCover.lines()) {
            appendLine("  $line")
        }
        appendLine("- teaser_15s.mp4 — 15 ثانية من الذروة، قصّ بلا إعادة رندر")
        appendLine("- publish_pack.txt — الملف ده")
        appendLine()
        appendLine("هاشتاجات: #رعب #فيلم_قصير #رعب_عربي #شفرة_الذئب")
    }
}
