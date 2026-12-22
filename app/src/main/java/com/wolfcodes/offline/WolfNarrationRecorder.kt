package com.wolfcodes.offline

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import java.io.File

/**
 * The owner's own voice, recorded on the device (item 9.10, second route).
 *
 * The film's narration can be the phone's text-to-speech or the owner reading his own script. Both
 * end up as one file next to the film, so the mixer does not care which route made it. The
 * recording is mono 48 kHz AAC in an M4A container, which is the same rate the effects run at.
 *
 * The microphone permission is the app's only permission and it is already declared; a recording
 * that the app cannot start reports why instead of producing an empty file.
 */
internal object WolfNarrationRecorder {

    private const val TAG = "WolfNarrationRecorder"
    const val SAMPLE_RATE = 48_000
    const val BIT_RATE = 128_000

    private var recorder: MediaRecorder? = null
    private var target: File? = null

    /** True while a recording is running. */
    val isRecording: Boolean get() = recorder != null

    /** Starts recording into [output]. Returns null on success, or the reason it failed. */
    fun start(context: Context, output: File): String? {
        if (recorder != null) return "فيه تسجيل شغال بالفعل"
        output.parentFile?.mkdirs()
        if (output.exists()) output.delete()
        val media = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        return try {
            media.setAudioSource(MediaRecorder.AudioSource.MIC)
            media.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            media.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            media.setAudioChannels(1)
            media.setAudioSamplingRate(SAMPLE_RATE)
            media.setAudioEncodingBitRate(BIT_RATE)
            media.setOutputFile(output.absolutePath)
            media.prepare()
            media.start()
            recorder = media
            target = output
            Log.i(TAG, "stage: recording to ${output.name}")
            null
        } catch (error: Throwable) {
            runCatching { media.release() }
            Log.w(TAG, "stage: recording could not start: ${error.message}")
            error.message ?: error.javaClass.simpleName
        }
    }

    /**
     * Stops the recording and returns the file it wrote.
     *
     * A recording that produced no bytes is reported as a failure rather than handed on as
     * silence: a silent narration in a film looks like a broken film.
     */
    fun stop(): Result<File> {
        val media = recorder ?: return Result.failure(IllegalStateException("مفيش تسجيل شغال"))
        val file = target
        recorder = null
        target = null
        return try {
            media.stop()
            media.release()
            if (file == null || !file.exists() || file.length() <= 0L) {
                Result.failure(IllegalStateException("التسجيل طلع فاضي"))
            } else {
                Log.i(TAG, "stage: recorded ${file.name} ${file.length()} bytes")
                Result.success(file)
            }
        } catch (error: Throwable) {
            runCatching { media.release() }
            Log.w(TAG, "stage: recording could not stop: ${error.message}")
            Result.failure(error)
        }
    }
}
