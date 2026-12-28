package com.wolfcodes.offline

import android.content.Context
import android.media.MediaMetadataRetriever
import java.io.File

/**
 * The app's one run path for the film.
 *
 * Everything the film needs runs through here: the plan is read from the app's assets, every
 * segment is rendered by [WolfFilamentShotExporter] at 1920x1080 and 24 frames per second on the
 * Filament branch, and the segments are joined, scored and packed by [WolfStoryFilmAssembler].
 *
 * The app's main entry point ([MainActivity]'s produce) calls this, and the CI calls the same
 * exporter and the same assembler per segment and for the assembly. The old 12 fps engine
 * ([OfflineProductionEngine]) is no longer on any run path: it is kept in the source tree only
 * as the previous generation's code, and nothing in the app reaches it.
 */
internal object WolfStoryFilmEngine {

    data class Result(
        val film: File,
        val frames: Long,
        val durationMs: Long,
        val segments: List<File>,
        val assembly: WolfStoryFilmAssembler.Result,
        /**
         * Which voice the film was assembled with: a recording the owner made, the device's own
         * text-to-speech, or none. The two versions the owner compares are told apart by this.
         */
        val narrationSource: String = NARRATION_NONE,
        val narrationFile: File? = null,
        /**
         * Why the film has no spoken narration, when it has none. The owner is told what the
         * device is missing instead of being left with a silent film and no reason.
         */
        val narrationNote: String? = null
    )

    /** The film was assembled with a voice file the owner recorded. */
    const val NARRATION_RECORDING = "recording"

    /** The film was assembled with the device's own text-to-speech. */
    const val NARRATION_TTS = "tts"

    /** The film was assembled with no voice at all. */
    const val NARRATION_NONE = "none"

    /**
     * Renders every segment of the plan and assembles the film.
     *
     * A segment already on disk with the right number of frames is not rendered again, so a run
     * that died half way carries on from where it stopped instead of starting the film over.
     */
    fun produce(
        context: Context,
        dir: File,
        planAsset: String = WolfStoryFilmPlan.DEFAULT_PLAN_ASSET,
        narration: File? = null,
        /**
         * When no recording is given, speak the film's own script with the device's text-to-speech
         * (R-10.10). The owner's two versions - TTS and the recorded MP3 - come from the same text
         * and the same dictionary, so the comparison is the voice and nothing else.
         */
        speakWhenUnrecorded: Boolean = true,
        publishToDownloads: Boolean = false,
        onProgress: ((Int, String) -> Unit)? = null
    ): Result {
        val declared = WolfStoryFilmPlan.read(context, planAsset)
        dir.mkdirs()
        // R-1.3: the voice is spoken before anything is rendered, because its measured length is
        // what the scenes and the text cues are timed to. The first delivery timed the film from
        // the plan and left twenty silent seconds after the TTS voice stopped (owner's review).
        val recording = narration?.takeIf { it.isFile && it.length() > 0L }
        val speech = if (recording != null || !speakWhenUnrecorded) {
            null
        } else {
            speakScript(context, dir, declared, onProgress)
        }
        val spoken = speech?.takeIf { it.ok }?.file
        val voice = recording ?: spoken
        val narrationMs = voice?.let { readDurationMs(it) } ?: 0L
        val plan = if (narrationMs > 0L) declared.timedTo(narrationMs) else declared
        if (narrationMs > 0L) {
            android.util.Log.i(
                "WolfStoryFilmEngine",
                "R-1.3: narration ${narrationMs} ms, film re-timed from " +
                    "${declared.totalFrames} to ${plan.totalFrames} frames, scenes " +
                    plan.segments.joinToString(",") { it.frames.toString() }
            )
        }
        val total = plan.segments.size
        val segmentFiles = mutableListOf<File>()
        plan.segments.forEachIndexed { position, segment ->
            val target = File(dir, "segment-%02d.mp4".format(segment.index))
            if (segmentIsComplete(target, segment.frames)) {
                onProgress?.invoke(
                    ((position + 1) * 90 / total).coerceIn(0, 90),
                    "المقطع ${segment.index} من $total موجود — جارٍ المتابعة"
                )
                segmentFiles += target
                return@forEachIndexed
            }
            onProgress?.invoke(
                (position * 90 / total).coerceIn(0, 90),
                "رسم المقطع ${segment.index} من $total"
            )
            val exported = WolfFilamentShotExporter.export(
                context = context,
                outputDir = dir,
                spec = segment.spec,
                fps = plan.fps
            ) { done, frames ->
                val base = position * 90 / total
                val span = 90 / total
                val percent = (base + if (frames > 0) span * done / frames else 0).coerceIn(0, 90)
                onProgress?.invoke(percent, "رسم المقطع ${segment.index} من $total — $done/$frames")
            }
            val produced = exported.file
            if (produced.canonicalFile != target.canonicalFile) {
                if (target.exists()) target.delete()
                produced.copyTo(target, overwrite = true)
                produced.delete()
            }
            segmentFiles += target
        }
        val narrationSource = when {
            recording != null -> NARRATION_RECORDING
            spoken != null -> NARRATION_TTS
            else -> NARRATION_NONE
        }
        onProgress?.invoke(92, "تجميع الفيلم")
        val output = File(dir, plan.outputName)
        val assembly = WolfStoryFilmAssembler.assemble(
            context = context,
            dir = dir,
            plan = plan,
            segmentFiles = segmentFiles,
            output = output,
            narration = voice,
            publishToDownloads = publishToDownloads,
            onProgress = { message -> onProgress?.invoke(96, message) }
        )
        onProgress?.invoke(100, "تم")
        return Result(
            film = assembly.film,
            narrationSource = narrationSource,
            narrationFile = voice,
            narrationNote = if (voice == null) speech?.failure else null,
            frames = assembly.frames,
            durationMs = assembly.durationMs,
            segments = segmentFiles,
            assembly = assembly
        )
    }

    /**
     * Speaks the film's script into a file with the device's own text-to-speech.
     *
     * The text is the plan's own story paragraphs in order, run through the dictionary and the
     * normaliser by [WolfNarrator]; a device with no Arabic voice returns null and the film is
     * assembled without a voice rather than with the wrong one.
     */
    private fun speakScript(
        context: Context,
        dir: File,
        plan: WolfStoryFilmPlan.Plan,
        onProgress: ((Int, String) -> Unit)?
    ): WolfNarrator.Result? {
        val script = plan.storyParagraphs.joinToString("\n").trim()
        if (script.isBlank()) return null
        onProgress?.invoke(91, "نطق النص بصوت الجهاز")
        val target = File(dir, "narration-tts.wav")
        val result = runCatching {
            WolfNarrator.synthesize(
                context = context,
                text = script,
                output = target,
                lexicon = WolfNarrationLexicon.load(context)
            )
        }.getOrNull()
        if (result == null || !result.ok) {
            android.util.Log.w(
                "WolfStoryFilmEngine",
                "stage: narration not spoken: ${result?.failure ?: "المحرك رمى استثناء"} — الفيلم هيتجمّع من غير تعليق"
            )
        }
        return result
    }

    /** The narration's own length, in milliseconds, as the device measures the file it will mux. */
    private fun readDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** A segment counts as done when the file opens and reports the plan's frame count. */
    private fun segmentIsComplete(file: File, frames: Int): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val counted = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                ?.toIntOrNull()
            counted == frames
        } catch (_: Exception) {
            false
        } finally {
            runCatching { retriever.release() }
        }
    }
}
