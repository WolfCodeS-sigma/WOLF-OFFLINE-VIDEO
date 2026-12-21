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
        val assembly: WolfStoryFilmAssembler.Result
    )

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
        publishToDownloads: Boolean = false,
        onProgress: ((Int, String) -> Unit)? = null
    ): Result {
        val plan = WolfStoryFilmPlan.read(context, planAsset)
        dir.mkdirs()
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
        onProgress?.invoke(92, "تجميع الفيلم")
        val output = File(dir, plan.outputName)
        val assembly = WolfStoryFilmAssembler.assemble(
            context = context,
            dir = dir,
            plan = plan,
            segmentFiles = segmentFiles,
            output = output,
            narration = narration?.takeIf { it.isFile && it.length() > 0L },
            publishToDownloads = publishToDownloads,
            onProgress = { message -> onProgress?.invoke(96, message) }
        )
        onProgress?.invoke(100, "تم")
        return Result(
            film = assembly.film,
            frames = assembly.frames,
            durationMs = assembly.durationMs,
            segments = segmentFiles,
            assembly = assembly
        )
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
