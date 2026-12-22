package com.wolfcodes.offline

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The film's sound, assembled from the narrator and the procedural effects (item 9.10).
 *
 * The pieces already exist: [WolfNarrator] speaks the script to a file, [WolfNarrationRecorder]
 * records the owner's own voice, [WolfSfxLibrary] renders the effects, and [WolfAudioMixer] mixes
 * narration against effects with a ducking envelope. This is the part that puts them on a timeline:
 * a cue says which effect starts at which millisecond of the shot, and the effects track is laid
 * out at the shot's own length so the mix and the picture end together.
 *
 * The mix goes in through the same muxer path the silent track used, so a shot with sound and a
 * shot without are the same file shape.
 */
internal object WolfFilmAudioPlan {

    private const val TAG = "WolfFilmAudioPlan"

    /** One effect, starting at [startMs] into the shot. */
    data class Cue(val effect: String, val startMs: Int, val gain: Double = 1.0)

    /**
     * Lays [samples] into [into] at [startFrame], clipping at the end of the shot.
     *
     * Pure and offset-based so the placement is testable without an encoder: a cue that starts
     * near the end of the shot must not run past it, and a cue that starts past it must not write
     * anything at all.
     */
    fun place(into: FloatArray, samples: FloatArray, startFrame: Int, gain: Double = 1.0) {
        if (startFrame >= into.size / 2) return
        val frames = samples.size / 2
        var frame = 0
        while (frame < frames) {
            val target = startFrame + frame
            if (target >= into.size / 2) break
            into[target * 2] += (samples[frame * 2] * gain).toFloat()
            into[target * 2 + 1] += (samples[frame * 2 + 1] * gain).toFloat()
            frame += 1
        }
    }

    /** Renders every cue into one effects track of exactly the shot's length. */
    fun renderEffectsTrack(cues: List<Cue>, durationMs: Int, output: File): File? {
        if (cues.isEmpty()) return null
        val frames = (durationMs.toLong() * WolfSfxSynth.SAMPLE_RATE / 1000L).toInt().coerceAtLeast(1)
        val track = FloatArray(frames * 2)
        cues.forEach { cue ->
            val recipe = WolfSfxLibrary.byName(cue.effect)
            if (recipe == null) {
                Log.w(TAG, "stage: unknown effect ${cue.effect}; skipped")
                return@forEach
            }
            val samples = WolfSfxSynth.render(recipe)
            val startFrame = (cue.startMs.toLong() * WolfSfxSynth.SAMPLE_RATE / 1000L).toInt()
            place(track, samples, startFrame, cue.gain)
        }
        // The cues sum, so the track is limited once at the end rather than per cue: a rain bed
        // under a heartbeat must not clip the pair of them.
        var peak = 0.0
        for (value in track) peak = maxOf(peak, kotlin.math.abs(value.toDouble()))
        if (peak > 0.9) {
            val scale = 0.9 / peak
            for (index in track.indices) track[index] = (track[index] * scale).toFloat()
        }
        WolfSfxLibrary.writeWav(output, track)
        Log.i(TAG, "stage: effects track ${output.name} ${output.length()} bytes, ${cues.size} cues")
        return output
    }

    /**
     * Attaches the shot's sound to [videoFile] and returns the finished file.
     *
     * With no narration and no cues the shot keeps the silent track it always had, so this is safe
     * to call on every shot: a silent shot is a decision, not a failure.
     */
    fun attach(
        context: Context,
        videoFile: File,
        durationMs: Int,
        narrationUri: Uri?,
        cues: List<Cue>
    ): File {
        val effects = runCatching {
            renderEffectsTrack(cues, durationMs, File(videoFile.parentFile, videoFile.nameWithoutExtension + "_sfx.wav"))
        }.getOrNull()
        if (narrationUri == null && effects == null) {
            return WolfSilentAudioTrack.addSilence(videoFile, videoFile, durationMs)
        }
        val mixed = File(videoFile.parentFile, videoFile.nameWithoutExtension + "_audio.m4a")
        return try {
            WolfAudioMixer.mix(
                context = context,
                narrationUri = narrationUri,
                effectsFile = effects,
                outputFile = mixed,
                maxDurationUs = durationMs.toLong() * 1000L
            )
            WolfSilentAudioTrack.attachAudio(videoFile, mixed, videoFile)
        } catch (error: Throwable) {
            Log.w(TAG, "stage: sound could not be attached (${error.message}); the shot stays silent")
            WolfSilentAudioTrack.addSilence(videoFile, videoFile, durationMs)
        } finally {
            effects?.delete()
            mixed.delete()
        }
    }

    /** Reads a WAV written by [WolfSfxLibrary.writeWav] back into interleaved floats. */
    fun readWav(file: File): FloatArray {
        RandomAccessFile(file, "r").use { handle ->
            val header = ByteArray(44)
            handle.readFully(header)
            val dataBytes = (handle.length() - 44L).toInt()
            val data = ByteArray(dataBytes)
            handle.readFully(data)
            val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val out = FloatArray(dataBytes / 2)
            var index = 0
            while (buffer.remaining() >= 2) {
                out[index] = buffer.short.toFloat() / 32_767f
                index += 1
            }
            return out
        }
    }
}
