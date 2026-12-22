package com.wolfcodes.offline

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Puts an AAC-LC 44.1 kHz audio track into a shot's MP4, silent for now.
 *
 * R-11.1 is a property of the delivered file: MP4 with H.264 video **and AAC-LC audio at
 * 44.1 kHz**. A video-only file is a partial export, not a final one, so the track exists
 * from phase 1 (Mostafa, 17/12) and phase 3 replaces its content with the real narration,
 * effects and typing layer. Until then the samples are silence, and nothing else about the
 * file changes.
 *
 * Both tracks are written by the platform muxer from the platform's own encoders and
 * extractors: no FFmpeg, no external tool (R-11.8).
 */
internal object WolfSilentAudioTrack {

    private const val TAG = "WolfSilentAudio"
    private const val SAMPLE_RATE = 44_100
    private const val CHANNEL_COUNT = 2
    private const val BIT_RATE = 64_000
    private const val TIMEOUT_US = 10_000L

    /**
     * Copies [videoFile] into [outputFile] with a silent AAC track of the same length.
     *
     * Returns [outputFile]. A file that already carries an audio track is left alone, so the
     * pass is safe to run twice.
     */
    fun addSilence(videoFile: File, outputFile: File, durationMs: Int): File {
        val probe = MediaExtractor()
        try {
            probe.setDataSource(videoFile.absolutePath)
            val hasAudio = (0 until probe.trackCount).any { index ->
                probe.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            }
            if (hasAudio) {
                Log.i(TAG, "the file already carries an audio track; left as it is")
                return videoFile
            }
        } finally {
            probe.release()
        }
        // The muxer truncates the file it opens, so it can never write over the file the
        // extractor is still reading. Everything goes through temp files and the last step
        // is a rename onto [outputFile], which is safe whether or not it is the input.
        val silenceFile = File(outputFile.parentFile, outputFile.nameWithoutExtension + "-silence.m4a")
        val mergedFile = File(outputFile.parentFile, outputFile.nameWithoutExtension + "-with-audio.mp4")
        try {
            encodeSilence(silenceFile, durationMs)
            muxTogether(videoFile, silenceFile, mergedFile)
            if (outputFile.exists() && !outputFile.delete()) {
                throw IllegalStateException("تعذر استبدال ملف اللقطة")
            }
            check(mergedFile.renameTo(outputFile)) { "تعذر إغلاق ملف اللقطة" }
        } finally {
            silenceFile.delete()
            mergedFile.delete()
        }
        return outputFile
    }

    /**
     * The extractor's sample flags as muxer buffer flags.
     *
     * `MediaExtractor.sampleFlags` is not the `MediaCodec.BUFFER_FLAG_*` set, even though
     * `SAMPLE_FLAG_SYNC` and `BUFFER_FLAG_KEY_FRAME` happen to share the value 1: passing the
     * extractor's flags straight to `BufferInfo.set` is what lint refused (WrongConstant) and
     * it would have mislabelled any other extractor flag. The exporter already converts this
     * way; the silent-track muxer now does the same, and for our own files the value is
     * unchanged.
     */
    private fun bufferFlags(extractor: MediaExtractor): Int =
        if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
            MediaCodec.BUFFER_FLAG_KEY_FRAME
        } else {
            0
        }

    /** Encodes [durationMs] of digital silence to an AAC-LC file at 44.1 kHz. */
    private fun encodeSilence(file: File, durationMs: Int) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNEL_COUNT).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val info = MediaCodec.BufferInfo()
        val bytesPerFrame = 1024 * CHANNEL_COUNT * 2
        val totalFrames = (durationMs.toLong() * SAMPLE_RATE / 1000L / 1024L).toInt().coerceAtLeast(1)
        var trackIndex = -1
        var muxerStarted = false
        var framesQueued = 0
        var framesWritten = 0
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            var inputDone = false
            while (framesWritten < totalFrames) {
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val buffer = codec.getInputBuffer(inputIndex) ?: ByteBuffer.allocate(0)
                        buffer.clear()
                        if (framesQueued < totalFrames) {
                            buffer.put(ByteArray(bytesPerFrame.coerceAtMost(buffer.capacity())))
                            codec.queueInputBuffer(
                                inputIndex,
                                0,
                                bytesPerFrame,
                                framesQueued.toLong() * 1_000_000L * 1024L / SAMPLE_RATE,
                                0
                            )
                            framesQueued++
                        } else {
                            codec.queueInputBuffer(
                                inputIndex,
                                0,
                                0,
                                framesQueued.toLong() * 1_000_000L * 1024L / SAMPLE_RATE,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outputIndex >= 0 -> {
                        val encoded = codec.getOutputBuffer(outputIndex)
                        if (encoded != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            encoded.position(info.offset)
                            encoded.limit(info.offset + info.size)
                            if (muxerStarted) muxer.writeSampleData(trackIndex, encoded, info)
                            framesWritten++
                        }
                        codec.releaseOutputBuffer(outputIndex, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    /** Copies the video track of [videoFile] and the audio track of [audioFile] into [outputFile]. */
    /**
     * Puts [audioFile]'s track into [videoFile] (item 9.10): the same muxer path the silent
     * track uses, so a shot with sound and a shot without are the same file shape.
     */
    fun attachAudio(videoFile: File, audioFile: File, outputFile: File): File {
        muxTogether(videoFile, audioFile, outputFile)
        return outputFile
    }

    private fun muxTogether(videoFile: File, audioFile: File, outputFile: File) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        val info = MediaCodec.BufferInfo()
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)
            val videoTrack = (0 until videoExtractor.trackCount).firstOrNull {
                videoExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true
            } ?: throw IllegalStateException("the rendered file has no video track")
            val audioTrack = (0 until audioExtractor.trackCount).firstOrNull {
                audioExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: throw IllegalStateException("the silent file has no audio track")
            val videoFormat = videoExtractor.getTrackFormat(videoTrack)
            val audioFormat = audioExtractor.getTrackFormat(audioTrack)
            val outVideo = muxer.addTrack(videoFormat)
            val outAudio = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true
            videoExtractor.selectTrack(videoTrack)
            val videoBuffer = ByteBuffer.allocateDirect(1 shl 20)
            while (true) {
                videoBuffer.clear()
                val size = videoExtractor.readSampleData(videoBuffer, 0)
                if (size < 0) break
                info.set(0, size, videoExtractor.sampleTime, bufferFlags(videoExtractor))
                muxer.writeSampleData(outVideo, videoBuffer, info)
                videoExtractor.advance()
            }
            audioExtractor.selectTrack(audioTrack)
            val audioBuffer = ByteBuffer.allocateDirect(1 shl 16)
            while (true) {
                audioBuffer.clear()
                val size = audioExtractor.readSampleData(audioBuffer, 0)
                if (size < 0) break
                info.set(0, size, audioExtractor.sampleTime, bufferFlags(audioExtractor))
                muxer.writeSampleData(outAudio, audioBuffer, info)
                audioExtractor.advance()
            }
        } finally {
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
            videoExtractor.release()
            audioExtractor.release()
        }
        Log.i(TAG, "wrote ${outputFile.name} with a silent AAC-LC ${SAMPLE_RATE} Hz track")
    }
}
