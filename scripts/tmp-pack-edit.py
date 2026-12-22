import io

a = 'app/src/main/java/com/wolfcodes/offline/WolfStoryFilmAssembler.kt'
t = io.open(a, encoding='utf-8').read()

old3 = """        File(dir, "publish_pack.txt").writeText(
            WolfPublishPack.packText(
                title = "اللي واقف في آخر الطريق",
                durationSeconds = (durationMs / 1000L).toInt(),
                placeName = "شارع ٧ م",
                horrorType = "رعب الكيان"
            ) + "\\nsubject centre X: %.3f\\nteaser: %d ms from %d ms\\n%s\\n".format(
                subject, teaserMillis, peakMillis, verticalNote
            ),
            Charsets.UTF_8
        )"""

new3 = """        val coverFrameIndex = (coverMillis * fps / 1000L).toInt()
        var coverSegment: WolfStoryFilmPlan.Segment? = null
        var framesBefore = 0
        for (segment in plan.segments) {
            if (coverFrameIndex < framesBefore + segment.frames) {
                coverSegment = segment
                break
            }
            framesBefore += segment.frames
        }
        val coverPlace = coverSegment?.spec?.locationId.orEmpty()
        val coverPlaceName = runCatching {
            val json = context.assets.open("story/places.json").use { it.readBytes().toString(Charsets.UTF_8) }
            WolfPlaceCatalogReader.parse(json).byId(coverPlace)?.ar ?: ""
        }.getOrDefault("")
        val coverPlaceLine = if (coverPlaceName.isBlank()) {
            "المقطع ${coverSegment?.index ?: -1} — $coverPlace"
        } else {
            "«$coverPlaceName» ($coverPlace، المقطع ${coverSegment?.index ?: -1})"
        }
        File(dir, "publish_pack.txt").writeText(
            WolfPublishPack.packText(
                title = "اللي واقف في آخر الطريق",
                durationSeconds = (durationMs / 1000L).toInt(),
                coverPlace = coverPlaceLine,
                horrorType = "رعب الكيان",
                verticalCover = verticalCoverDetail
            ) + "\\nsubject centre X: %.3f\\nteaser: %d ms from %d ms\\n%s\\n".format(
                subject, teaserMillis, peakMillis, verticalNote
            ),
            Charsets.UTF_8
        )"""

assert old3 in t, 'pack write not found'
t = t.replace(old3, new3, 1)

old4 = """        val verticalNote = if (verticalPick == null) {"""

new4 = """        val verticalScale = WolfPublishPack.VERTICAL_COVER_WIDTH.toDouble() / WolfPublishPack.VERTICAL_WINDOW_WIDTH
        val verticalCoverDetail = if (verticalPick == null) {
            "القصّ: نافذة %dx%d من x %d، مكبّرة x%.3f — مفيش سطر ترجمة داخل الكادر"
                .format(
                    WolfPublishPack.VERTICAL_WINDOW_WIDTH,
                    WolfPublishPack.VERTICAL_WINDOW_HEIGHT,
                    verticalLeft,
                    verticalScale
                )
        } else {
            val spanLeft = verticalPick.span?.left ?: -1
            val spanRight = verticalPick.span?.right ?: -1
            val windowRight = verticalPick.windowLeft + WolfPublishPack.VERTICAL_WINDOW_WIDTH - 1
            val leftMargin = ((spanLeft - verticalPick.windowLeft) * verticalScale).toInt()
            val rightMargin = ((windowRight - spanRight) * verticalScale).toInt()
            val windowCentre = (verticalPick.windowLeft + windowRight) / 2.0
            val subjectX = (subject * frameWidth).toInt()
            "القصّ: نافذة %dx%d من x %d إلى x %d، مكبّرة x%.3f\\n".format(
                WolfPublishPack.VERTICAL_WINDOW_WIDTH,
                WolfPublishPack.VERTICAL_WINDOW_HEIGHT,
                verticalPick.windowLeft,
                windowRight,
                verticalScale
            ) +
                "سطر الترجمة: x %d..%d (%d بكسل)، كامل جوّه الكادر بهامش %d بكسل شمال و%d بكسل يمين\\n"
                    .format(spanLeft, spanRight, verticalPick.span?.width ?: 0, leftMargin, rightMargin) +
                "مركز الكيان: x %d — النافذة متزحزحة %d بكسل يمينه عشان السطر يدخل كامل"
                    .format(subjectX, (windowCentre - subjectX).toInt())
        }
        val verticalNote = if (verticalPick == null) {"""

assert old4 in t, 'verticalNote not found'
t = t.replace(old4, new4, 1)
io.open(a, 'w', encoding='utf-8').write(t)
print('assembler updated')
