package com.wolfcodes.offline

import android.content.Context
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The film's narration as more than one voice (R-10.19).
 *
 * The script is cut into boxes by [WolfStoryDialogue]; each box is spoken on its own with the
 * voice its role asks for - the narrator, a man, a woman, the entity - and the boxes are then
 * joined in order into one narration file. The join is a plain WAV splice: the boxes come out of
 * the device's text-to-speech as WAV, so the samples are copied and one header is written over
 * them. No encoder and no outside tool is involved, and the film's own mixer still receives a
 * single narration file exactly as before.
 *
 * The splice is a pure function over bytes, so it is checked in a JVM test; the synthesis is the
 * Android-facing part and is kept to one loop.
 */
internal object WolfNarrationTrack {

    private const val TAG = "WolfNarrationTrack"

    /** One spoken box: the voice it is spoken in, and the file it was written to. */
    data class Spoken(val role: WolfStoryDialogue.Role, val file: File, val ok: Boolean)

    /**
     * Speaks every box and joins them into [output].
     *
     * A box that fails to speak is reported in the returned list and skipped, so one bad box does
     * not lose the rest of the narration; the caller can see which ones are missing. Returns null
     * when no box could be spoken at all.
     */
    fun synthesize(
        context: Context,
        boxes: List<WolfStoryDialogue.Box>,
        output: File,
        lexicon: WolfNarrationLexicon = WolfNarrationLexicon.EMPTY,
        characterSpeaker: WolfNarrationVoice.Speaker = WolfNarrationVoice.Speaker.MAN
    ): File? {
        if (boxes.isEmpty()) return null
        val dir = output.parentFile ?: context.cacheDir
        dir.mkdirs()
        val spoken = boxes.mapIndexed { index, box ->
            val target = File(dir, "narration-box-%02d.wav".format(index))
            val speaker = when (box.role) {
                WolfStoryDialogue.Role.NARRATOR -> WolfNarrationVoice.Speaker.NARRATOR
                WolfStoryDialogue.Role.CHARACTER -> characterSpeaker
            }
            val result = runCatching {
                WolfNarrator.synthesize(
                    context = context,
                    text = box.text,
                    output = target,
                    lexicon = lexicon,
                    speaker = speaker
                )
            }.getOrNull()
            val ok = result?.ok == true && target.isFile && target.length() > 0L
            if (!ok) Log.w(TAG, "stage: box $index ($speaker) did not speak: ${result?.failure}")
            Spoken(box.role, target, ok)
        }
        val usable = spoken.filter { it.ok }
        if (usable.isEmpty()) return null
        val joined = concatWavs(usable.map { it.file.readBytes() })
        output.writeBytes(joined)
        Log.i(
            TAG,
            "stage: narration ${boxes.size} boxes, ${usable.size} spoken, ${output.length()} bytes"
        )
        return output.takeIf { it.isFile && it.length() > 0L }
    }

    /**
     * Joins WAV files' bytes into one WAV.
     *
     * The files must share a format - same sample rate, channels and bit depth - which they do
     * when they come from the same engine. A mismatch is an error rather than a silent resample:
     * guessing at a rate would change the voice's pitch and the film's timing with it.
     */
    fun concatWavs(files: List<ByteArray>): ByteArray {
        require(files.isNotEmpty()) { "لا يوجد صوت لضمّه" }
        val parsed = files.map { parse(it) }
        val first = parsed.first()
        parsed.forEachIndexed { index, wav ->
            require(wav.formatChunk.contentEquals(first.formatChunk)) {
                "معدل/قنوات/عمق الصوت مختلف في الملف ${index + 1}: مش هيتم ضمّه بتخمين"
            }
        }
        val data = ByteArrayOutputStream(parsed.sumOf { it.data.size })
        parsed.forEach { data.write(it.data) }
        return wrap(first.formatChunk, data.toByteArray())
    }

    /** The parts of a WAV the splice needs. */
    private data class Wav(val formatChunk: ByteArray, val data: ByteArray)

    /**
     * Reads a RIFF/WAVE file's `fmt ` chunk and its samples.
     *
     * The chunks are walked rather than assumed to sit at a fixed offset: an engine may write a
     * `LIST` chunk before `data`, and a fixed offset would then splice the wrong bytes.
     */
    private fun parse(bytes: ByteArray): Wav {
        require(bytes.size >= 12) { "ملف صوتي أصغر من رأس WAV" }
        require(bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte()) { "مش ملف RIFF" }
        require(bytes[8] == 'W'.code.toByte() && bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() && bytes[11] == 'E'.code.toByte()) { "مش ملف WAVE" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var format: ByteArray? = null
        var data: ByteArray? = null
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = buffer.getInt(offset + 4)
            val body = offset + 8
            if (size < 0 || body + size > bytes.size) break
            when (id) {
                "fmt " -> format = bytes.copyOfRange(body, body + size)
                "data" -> data = bytes.copyOfRange(body, body + size)
            }
            // Chunks are word aligned: an odd size is followed by a pad byte.
            offset = body + size + (size and 1)
        }
        require(format != null) { "مفيش fmt في الـWAV" }
        require(data != null) { "مفيش data في الـWAV" }
        return Wav(format!!, data!!)
    }

    /** Writes a RIFF/WAVE file around [data] with the given `fmt ` chunk. */
    private fun wrap(formatChunk: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(44 + formatChunk.size + data.size)
        fun ascii(value: String) = out.write(value.toByteArray(Charsets.US_ASCII))
        fun int(value: Int) = out.write(
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
        )
        fun short(value: Int) = out.write(
            ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort()).array()
        )
        ascii("RIFF")
        int(4 + 8 + formatChunk.size + 8 + data.size)
        ascii("WAVE")
        ascii("fmt ")
        int(formatChunk.size)
        out.write(formatChunk)
        ascii("data")
        int(data.size)
        out.write(data)
        if (data.size and 1 == 1) out.write(0)
        return out.toByteArray()
    }
}
