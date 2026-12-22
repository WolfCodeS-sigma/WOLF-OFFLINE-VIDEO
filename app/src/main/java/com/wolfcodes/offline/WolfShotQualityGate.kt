package com.wolfcodes.offline

import org.json.JSONObject

/**
 * The automated half of the quality gate (item 9.11), run on the shot's own manifest.
 *
 * The inspector reads the MP4 and answers the container questions: is there a video track, is it
 * 1920×1080, is it 24 fps, how many frames, is there audio. What it cannot answer from the
 * container is whether the picture is a shot of anything: a film can be a perfectly valid MP4 of a
 * black rectangle. This reads the manifest the renderer writes and checks the things the renderer
 * itself measured - where the figure was on every frame, whether it moved, whether it stayed
 * inside the frame, and whether the frame it produced is the frame the shot asked for.
 *
 * It is pure: the manifest goes in as a string and a list of faults comes out, so the checks are
 * tested on the JVM instead of being trusted by eye.
 */
internal object WolfShotQualityGate {

    data class Verdict(val passed: Boolean, val issues: List<String>)

    /** A figure that never moves for a whole shot is a still, not a shot of someone walking. */
    private const val MIN_TRAVEL_FRACTION = 0.01

    /** How far inside the frame the figure's own bounds must stay. */
    private const val FRAME_MARGIN = 0.02

    fun evaluate(manifestJson: String, expectedFrames: Int? = null): Verdict {
        val issues = mutableListOf<String>()
        val root = runCatching { JSONObject(manifestJson) }.getOrElse {
            return Verdict(false, listOf("المانيفست مش JSON صالح"))
        }

        // 1. The shot rendered the frames it promised.
        val frameCount = root.optInt("frame_count", -1)
        val rendered = root.optInt("rendered_frames", -1)
        if (frameCount <= 0) issues += "عدد الإطارات في المانيفست غير صالح ($frameCount)"
        if (rendered != frameCount) issues += "الإطارات المرندرة ($rendered) لا تساوي المطلوبة ($frameCount)"
        if (expectedFrames != null && frameCount != expectedFrames) {
            issues += "عدد الإطارات $frameCount لا يساوي المطلوب $expectedFrames"
        }

        // 2. The picture is the locked format.
        val width = root.optInt("width", 0)
        val height = root.optInt("height", 0)
        if (width != 1920 || height != 1080) issues += "الدقة ${width}x$height ليست 1920x1080"
        val fps = root.optInt("fps", 0)
        if (fps != 24) issues += "معدل الإطارات $fps ليس 24"

        // 3. The figure was in the frame, and stayed inside it.
        val boxes = root.optJSONArray("character_boxes")
        if (boxes == null || boxes.length() == 0) {
            issues += "المانيفست مفيهوش character_boxes"
        } else {
            var outside = 0
            // Travel is measured from the figure's own centre per frame: the width of the union
            // of its boxes would count a figure standing still as movement.
            var lowestCentre = 1.0
            var highestCentre = 0.0
            for (index in 0 until boxes.length()) {
                val box = boxes.getJSONArray(index)
                if (box.length() < 4) {
                    issues += "إطار $index: bounds ناقصة"
                    continue
                }
                val top = box.getDouble(0)
                val bottom = box.getDouble(1)
                val left = box.getDouble(2)
                val right = box.getDouble(3)
                if (left < FRAME_MARGIN || right > 1.0 - FRAME_MARGIN || top < 0.0 || bottom > 1.0 + FRAME_MARGIN) {
                    outside += 1
                }
                val centre = (left + right) * 0.5
                lowestCentre = minOf(lowestCentre, centre)
                highestCentre = maxOf(highestCentre, centre)
            }
            if (outside > 0) {
                issues += "الشخصية خرجت من الكادر في $outside إطار"
            }
            // 4. The shot moves: either the figure travels or the camera does.
            val travel = highestCentre - lowestCentre
            val camera = root.optString("applied_camera_movement", "")
            if (travel < MIN_TRAVEL_FRACTION && camera.isBlank()) {
                issues += "مفيش حركة: الشخصية ما اتحركتش والكاميرا مش محددة"
            }
        }

        // 5. The film carries no music, whatever it carries.
        val audio = root.optString("audio_channel", "")
        if (audio.isNotBlank() && audio !in WolfAudioContract.ALLOWED_CHANNELS) {
            issues += "قناة صوت غير مسموحة: $audio"
        }

        return Verdict(issues.isEmpty(), issues)
    }
}
