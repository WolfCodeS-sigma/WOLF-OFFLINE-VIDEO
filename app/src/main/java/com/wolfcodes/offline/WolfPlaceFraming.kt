package com.wolfcodes.offline

import kotlin.math.atan
import kotlin.math.sin
import kotlin.math.tan

/**
 * Turns a place's parameters into the room the renderer builds and the camera that frames
 * the figure inside it.
 *
 * The geometry and the camera have to be solved together. A place's radius decides how far
 * the camera can stand from the figure, and that distance decides how much of the frame the
 * 1.666 m figure fills - so a narrow corridor gives a tight, cropped shot and an open field
 * gives a figure at two thirds height. Hard-coding one room (the old 10 x 20 m box with the
 * camera 3.75 m out) meant every place would have looked the same.
 *
 * Everything here is arithmetic with no Filament types, so the framing of every place can be
 * checked on the JVM instead of by rendering.
 */
object WolfPlaceFraming {

    /** The rendered figure's height in metres, measured from the exported GLB. */
    const val FIGURE_HEIGHT = 1.666

    /** 45 degrees vertical: the lens the reference shot was directed with. */
    /**
     * The default lens: 50 degrees vertical (R-7.3, "زاوية رؤية ٥٠°").
     *
     * It was 45 degrees, which was the lens the shot was graded on before the map's camera
     * table was applied. R-7.3 fixes the default camera at 50 degrees, so the shot renders on
     * the lens the map names; a place too small to stand back in still widens past it
     * (R-7.7), and nothing narrows below it.
     */
    const val VERTICAL_FOV_DEGREES = 50.0

    /**
     * The widest lens a place may use.
     *
     * A 1.5 m shaft cannot hold the camera far enough back to fit a 1.666 m figure at 45
     * degrees: the figure fills 1.26 of the frame and its head leaves the top edge. The
     * framing check caught exactly that on the first full story run (six corridor segments
     * measured 0.81-0.82 with top=0.000 - a headless narrator). Widening the lens keeps the
     * whole figure in frame and turns the tightness into the wide-angle look R-3.12's
     * hemmed-in places are for.
     */
    const val WIDEST_VERTICAL_FOV_DEGREES = 60.0

    /** The share of the frame height the figure is framed at when the room forces the lens. */
    const val FRAMED_FIGURE_FRACTION = 0.72

    /**
     * What the lens has to frame so the rendered figure clears R-7.6's 0.40 floor.
     *
     * R-7.6 is measured on the character's projected vertices, and the walk clip's silhouette
     * stands lower than the model's 1.666 m: on segment 1's own manifest a lens that framed
     * 0.447 of the frame height measured 0.382 of it, and that segment failed 278 of its 299
     * frames by a hair (frame 2 read 0.399). The ratio is 0.855.
     *
     * Mostafa, 22/12: the opening distance is 3.6 m and the deep rooms stay on the 50 degree
     * lens instead of being narrowed to 43.6. At 3.6 m that lens frames the model at 0.496 of
     * the frame height, which measures about 0.424 on the rendered silhouette - inside the
     * 0.40 floor. So this is the fraction the shot may never fall under: it is what 3.6 m at
     * 50 degrees gives, and a room shallower than that widens the lens rather than framing the
     * figure smaller. If the framing gate ever rejects a segment on this, the documented
     * exception is 43.6 degrees, not a smaller figure.
     */
    const val MIN_FRAMED_FIGURE_FRACTION = 0.496

    /** 16:9 for the film. */
    const val ASPECT = 16.0 / 9.0

    /**
     * R-3.10: the entity keeps 40-50 cm of air between its surface and the wall. The old
     * 0.9 m here was a leftover from the single reference room and cost the narrow places
     * 0.45 m of camera distance they cannot spare.
     */
    const val FIGURE_WALL_MARGIN = 0.45

    /** R-3.6: the camera never comes closer to a wall than this. */
    const val CAMERA_WALL_MARGIN = 0.5

    /** The fraction of frame height the figure should fill where there is room for it. */
    const val PREFERRED_FIGURE_FRACTION = 0.60

    /** Where the figure's feet sit in the frame, from the top edge. */
    const val FIGURE_FEET_FRACTION = 0.82

    /**
     * Where the walk ends, in the room's own coordinates.
     *
     * The figure stops short of the entity instead of walking through it (the staging note on
     * the first frames), and it is the mark the timeline brakes onto. It lives here as well as
     * in the renderer so the shot's travel can be computed - and reported - without a render.
     */
    const val FIGURE_STOP_METRES = -0.85

    /**
     * How far the look-at sits to the left of the figure, as a fraction of the frame's half
     * width. It is what puts the figure on the right third with its cast shadow running into
     * frame.
     */
    const val LOOK_AT_LEFT_FRACTION = 0.33

    /** The eye stays at standing height, a little above the figure's chest. */
    /** The default camera height (R-7.3: ١.٦ متر). */
    const val EYE_HEIGHT = 1.60

    /**
     * The PUSH_IN range from R-7.2, in metres.
     *
     * The start was 4.0 m. Mostafa, 22/12: the shot opens at 3.6 m with the 50 degree lens
     * kept, because 4.0 m at 50 degrees framed the rendered figure at 0.382 - under R-7.6's
     * floor - and the fix chosen is the shorter opening, not a narrower lens.
     */
    const val PUSH_IN_START_METRES = 3.6

    /** Item 2: how far into the shot the push and the shake begin. */
    const val PEAK_START_PROGRESS = 0.72
    /** The peak shake's amplitude in metres at the look-at plane. */
    const val PEAK_SHAKE_METRES = 0.012
    const val PUSH_IN_END_METRES = 3.0

    /**
     * How the camera is allowed to move (Mostafa, 20/12, items 2 and 17 of the research pack).
     *
     * LOCKED holds the camera still for the anticipation and the build-up: a slow push on every
     * shot is a camera that announces the scare, and the research's own reading is that the
     * held frame is what makes the cut land. PUSH_IN is kept for the peak and the reveal.
     * TRUCK_LATERAL slides the camera sideways with the look-at pinned to the same world point,
     * which shows the real depth between a foreground barrier and the figure - a pan would
     * rotate the whole frame and flatten it, which is exactly what the reference measures.
     */
    const val MOVEMENT_LOCKED = "LOCKED"
    const val MOVEMENT_PUSH_IN = "PUSH_IN"
    const val MOVEMENT_TRUCK_LATERAL = "TRUCK_LATERAL"

    /** How far the camera slides in a lateral truck, in metres, and how it is eased. */
    const val TRUCK_TRAVEL_METRES = 0.55

    /**
     * How fast the figure actually walks, in metres per second.
     *
     * Measured from the clip itself, not guessed: the exported GLB's left ankle travels
     * 0.758 m backwards over its 0.568 s stance, so a planted foot moves at 1.33 m/s. The
     * body has to travel at exactly that speed, or the foot skates along the floor - the
     * figure is animated in place (the hips translate 0.08 m sideways and 0.06 m forward
     * over a whole 1.067 s cycle, which is a bob, not a walk), so the travel is added by
     * the renderer and it has to match the stride.
     */
    const val WALK_SPEED = 1.32

    /**
     * How much of the figure's travel the camera follows.
     *
     * At 1.0 the figure is nailed to the same pixel and only the room moves; a little less
     * lets it drift slowly across the frame while the walls and the floor sweep past.
     */
    const val CAMERA_TRACK = 0.92

    /** The room a place builds: one floor, four walls, a ceiling. */
    data class Room(
        val halfWidth: Double,
        val halfDepth: Double,
        val ceilingMeters: Double,
        val figureZ: Double,
        val wallColor: Triple<Double, Double, Double>,
        val floorColor: Triple<Double, Double, Double>,
        val floorRoughness: Double,
        val furnitureCount: Int,
        val fogDensity: Double
    )

    /** The camera at one point of the push-in. */
    data class Camera(
        val eyeX: Double,
        val eyeY: Double,
        val eyeZ: Double,
        val lookAtX: Double,
        val lookAtY: Double,
        val lookAtZ: Double,
        val distanceToFigure: Double,
        /** The vertical field of view this place is shot with. */
        val verticalFovDegrees: Double,
        /** Where the figure stands along the room's width. */
        val figureX: Double,
        /** The figure's height as a fraction of the frame; above 1.0 means it is cropped. */
        val figureFraction: Double
    )

    /**
     * Maps the catalog's fog density onto the renderer's scale.
     *
     * The approved catalog carries densities from 0.15 to 0.70, while the shot was graded at
     * 0.085 and the plan's own ceiling is 0.12. The two numbers are on different scales, not
     * different opinions: passing the catalog's value straight through turned the room into a
     * milky veil - the wall read as a smooth bright gradient across half the frame and the
     * figure check measured the room as the subject.
     *
     * The catalog's range is mapped onto 0.02 to 0.12, which keeps every place's fog in the
     * order the catalog put it and keeps the renderer inside the plan's ceiling.
     */
    fun filamentFogDensity(catalogDensity: Double): Float {
        val lowest = 0.12
        val highest = 0.70
        val targetLowest = 0.02
        val targetHighest = 0.12
        val clamped = catalogDensity.coerceIn(lowest, highest)
        val fraction = (clamped - lowest) / (highest - lowest)
        return (targetLowest + fraction * (targetHighest - targetLowest)).toFloat()
    }

    /** Frame height in metres at a given distance, for a vertical field of view. */
    fun frameHeightAt(
        distanceMeters: Double,
        verticalFovDegrees: Double = VERTICAL_FOV_DEGREES
    ): Double = 2.0 * distanceMeters * tan(Math.toRadians(verticalFovDegrees) / 2.0)

    /** Frame width in metres at a given distance. */
    fun frameWidthAt(
        distanceMeters: Double,
        verticalFovDegrees: Double = VERTICAL_FOV_DEGREES
    ): Double = frameHeightAt(distanceMeters, verticalFovDegrees) * ASPECT

    /**
     * The lens that frames the whole figure at [distanceMeters], never narrower than the
     * reference 45 degrees and never wider than [WIDEST_VERTICAL_FOV_DEGREES].
     *
     * A room deep enough for the preferred distance keeps the reference lens: the arithmetic
     * asks for 34-42 degrees there, which is narrower than the shot has ever been, so the
     * floor of the range wins and the framing stays exactly as verified. Only a place too
     * small to stand back in asks for more.
     */
    fun verticalFovFor(distanceMeters: Double): Double {
        val needed = 2.0 * Math.toDegrees(
            atan(FIGURE_HEIGHT / (2.0 * distanceMeters * FRAMED_FIGURE_FRACTION))
        )
        val clamped = needed.coerceIn(VERTICAL_FOV_DEGREES, WIDEST_VERTICAL_FOV_DEGREES)
        // A room deep enough to hold the whole 3.6 m start is shot on the 50 degree floor, and
        // there the figure is framed at 0.496 - the fraction MIN_FRAMED_FIGURE_FRACTION now
        // holds, so the floor is what the shot uses. The guard still narrows a lens that would
        // frame the figure smaller than that, and it still widens one for a room too shallow to
        // stand back in.
        val framingFloor = 2.0 * Math.toDegrees(
            atan(FIGURE_HEIGHT / (2.0 * distanceMeters * MIN_FRAMED_FIGURE_FRACTION))
        )
        return minOf(clamped, framingFloor)
    }

    /** The distance the shot opens on: R-7.2's 4.0 m, or the room's own limit. */
    fun openingDistanceFor(place: PlaceParameters): Double =
        minOf(PUSH_IN_START_METRES, maxDistanceFor(place.radiusMeters))

    /**
     * The lens for [place], solved once at the distance the shot opens on and then held.
     *
     * It used to be solved at the closest point of the push-in, which is the wrong end of the
     * move for a room that can hold the whole 4 m start: the lens was sized for 3 m and held
     * while the camera stood at 4 m, so the opening frames of those shots framed the figure
     * smaller than every other shot in the film. Solving at the opening distance sizes the lens
     * for the widest framing the shot actually uses. The renderer sets the projection once from
     * this and never moves it, so the camera math here uses the same single lens.
     */
    fun lensFor(place: PlaceParameters): Double = verticalFovFor(openingDistanceFor(place))

    /** The lens [place] is shot with. */
    fun verticalFovFor(place: PlaceParameters): Double = lensFor(place)

    /**
     * The distance the camera would like, from the preferred figure fraction.
     */
    fun preferredDistance(): Double =
        (FIGURE_HEIGHT / PREFERRED_FIGURE_FRACTION) / (2.0 * tan(Math.toRadians(VERTICAL_FOV_DEGREES) / 2.0))

    /**
     * The furthest the camera can stand inside a place of this radius: the figure sits
     * [FIGURE_WALL_MARGIN] in front of the back wall, and the camera keeps
     * [CAMERA_WALL_MARGIN] from the front wall.
     */
    fun maxDistanceFor(radiusMeters: Double): Double {
        val depth = 2.0 * radiusMeters
        return (depth - FIGURE_WALL_MARGIN - CAMERA_WALL_MARGIN).coerceAtLeast(0.4)
    }

    fun roomFor(place: PlaceParameters): Room {
        val radius = place.radiusMeters
        val figureZ = -(radius - FIGURE_WALL_MARGIN)
        // The floor reads a little brighter than the walls: the shadow has to land on
        // something visible, and the figure's feet need a surface to stand on.
        val floorColor = when (place.floorKind) {
            PlaceFloorKind.CONCRETE -> Triple(0.020, 0.020, 0.025)
            PlaceFloorKind.EARTH -> Triple(0.024, 0.019, 0.014)
            PlaceFloorKind.CLAY -> Triple(0.026, 0.018, 0.012)
            PlaceFloorKind.SAND -> Triple(0.030, 0.026, 0.018)
            PlaceFloorKind.GRAVEL -> Triple(0.026, 0.025, 0.023)
            PlaceFloorKind.WATER -> Triple(0.010, 0.014, 0.018)
            PlaceFloorKind.WOOD -> Triple(0.022, 0.016, 0.011)
            PlaceFloorKind.TILE -> Triple(0.024, 0.024, 0.026)
            PlaceFloorKind.STONE -> Triple(0.021, 0.021, 0.022)
            PlaceFloorKind.MARBLE -> Triple(0.026, 0.026, 0.027)
            PlaceFloorKind.ASPHALT -> Triple(0.012, 0.012, 0.013)
            PlaceFloorKind.METAL -> Triple(0.018, 0.018, 0.019)
        }
        val roughness = if (place.floorKind == PlaceFloorKind.WATER) 0.25 else 0.95
        return Room(
            halfWidth = radius,
            halfDepth = radius,
            ceilingMeters = place.ceilingMeters,
            figureZ = figureZ,
            wallColor = place.wallAlbedo,
            floorColor = floorColor,
            floorRoughness = roughness,
            furnitureCount = place.furnitureCount,
            fogDensity = place.fogDensity
        )
    }

    /**
     * The camera at [progress] of the push-in, for a place of [radiusMeters].
     *
     * The push-in keeps the distance it has in the reference shot (3.75 m down to 3.05 m)
     * wherever the place is big enough, and shortens itself in a place too small for it.
     */
    /**
     * How far the figure may walk from the middle of the room before it reaches the wall,
     * on each side.
     */
    fun maxTravelFor(place: PlaceParameters): Double =
        (place.radiusMeters - FIGURE_WALL_MARGIN).coerceAtLeast(0.0)

    /** Where the figure stands [seconds] into the shot, walking along the room's width. */
    fun figureXFor(place: PlaceParameters, seconds: Double): Double {
        val limit = maxTravelFor(place)
        // Start half a radius to the left of the middle, not against the wall: a camera that
        // starts at the wall fills a third of the frame with that wall.
        val start = -place.radiusMeters * 0.5
        return (start + WALK_SPEED * seconds).coerceIn(-limit, limit)
    }

    /** The three frame sizes a shot can be composed at (item 9.7). */
    const val SHOT_WIDE = "WIDE"
    const val SHOT_MEDIUM = "MEDIUM"
    const val SHOT_CLOSE = "CLOSE"

    /** How far each size stands back from the reference distance. Wide backs off, close steps in. */
    fun shotSizeScale(shotSize: String): Double = when (shotSize.uppercase()) {
        SHOT_WIDE -> 1.30
        SHOT_CLOSE -> 0.72
        else -> 1.0
    }

    fun cameraFor(
        place: PlaceParameters,
        progress: Double,
        figureX: Double = 0.0,
        movement: String = MOVEMENT_PUSH_IN,
        shotSize: String = SHOT_MEDIUM
    ): Camera {
        val room = roomFor(place)
        val furthest = maxDistanceFor(place.radiusMeters)
        val sizeScale = shotSizeScale(shotSize)
        // R-7.2 fixes PUSH_IN at 4.0 m down to 3.0 m over the shot. R-7.7 keeps the camera
        // inside the place's geometry, so a room too shallow to stand 4 m back starts closer
        // and says so in the log; nothing here invents a distance the map does not name.
        val start = minOf(openingDistanceFor(place) * sizeScale, furthest)
        val end = minOf(PUSH_IN_END_METRES * sizeScale, furthest)
        val eased = progress.coerceIn(0.0, 1.0)
        // A locked shot does not push: it holds the distance the shot opens on. A lateral truck
        // holds its distance too and moves sideways instead, so the depth between the near
        // barrier and the figure changes on screen without the frame rotating.
        // Item 2 (Mostafa, 20/12): the camera is locked in the anticipation and the push
        // happens at the peak only. A push spread evenly across the shot spends the move
        // before anything has happened, so the frame is already closing when the story needs
        // it to be still. The push now starts at PEAK_START_PROGRESS and is eased into.
        val push = if (eased <= PEAK_START_PROGRESS) {
            0.0
        } else {
            val t = (eased - PEAK_START_PROGRESS) / (1.0 - PEAK_START_PROGRESS)
            t * t * (3.0 - 2.0 * t)
        }
        val distance = when (movement) {
            MOVEMENT_LOCKED, MOVEMENT_TRUCK_LATERAL -> start
            else -> start + (end - start) * push
        }
        val fov = lensFor(place)
        val frameHeight = frameHeightAt(distance, fov)
        val halfWidth = frameWidthAt(distance, fov) / 2.0
        val eyeZ = room.figureZ + distance
        // The camera follows the figure part of the way, so the room sweeps past it instead
        // of the figure walking on the spot in front of a still picture. A locked shot keeps
        // the follow - the figure would otherwise walk out of a frame that never moves - and
        // only drops the push, which is the movement the note is about.
        val track = CAMERA_TRACK
        val truck = if (movement == MOVEMENT_TRUCK_LATERAL) {
            // Eased so the slide starts and ends still: a linear truck reads as a dolly that
            // is switched on and off.
            val ease = eased * eased * (3.0 - 2.0 * eased)
            TRUCK_TRAVEL_METRES * (ease - 0.5)
        } else {
            0.0
        }
        val eyeX = figureX * track + truck
        // The look-at sits left of the figure so the figure lands on the right third, and it
        // travels with him: what stays fixed is his place in the frame, not a point in the room.
        // A look-at pinned to the room was tried twice and measured wrong both times. Pinned to
        // the room's centre (run 83) the trucked shots opened with the figure on the left third -
        // segment 6 read centreX 0.399 against an accepted 0.50..0.86 and failed thirteen frames.
        // Pinned to his own starting point (run 84) the whole shot drifted the other way - the
        // same segment read 0.870 at frame 24 and 0.912 by frame 28, and 181 of its 205 frames
        // failed, because a 0.55 m truck across the frame moves him further than the bound's
        // 0.36 of width allows. Tracking him holds the composition the pushed shots already pass
        // with, and the truck still translates the camera, so the near foreground still sweeps
        // against the room.
        val lookAtX = figureX - LOOK_AT_LEFT_FRACTION * halfWidth
        // The shake is the peak's, not the shot's: it only exists inside the same window as
        // the push, it is deterministic (two sines at different rates, so no two frames repeat
        // the same offset), and its amplitude is small enough to read as a held camera rather
        // than a handheld one.
        val shake = if (movement == MOVEMENT_PUSH_IN && eased > PEAK_START_PROGRESS) {
            val t = (eased - PEAK_START_PROGRESS) / (1.0 - PEAK_START_PROGRESS)
            PEAK_SHAKE_METRES * t
        } else {
            0.0
        }
        val shakeX = shake * sin(eased * 37.0)
        val shakeY = shake * sin(eased * 53.0 + 1.1)
        return Camera(
            eyeX = eyeX,
            eyeY = EYE_HEIGHT,
            eyeZ = eyeZ,
            lookAtX = lookAtX + shakeX,
            lookAtY = (FIGURE_FEET_FRACTION - 0.5) * frameHeight + shakeY,
            lookAtZ = room.figureZ,
            distanceToFigure = distance,
            verticalFovDegrees = fov,
            figureX = figureX,
            figureFraction = FIGURE_HEIGHT / frameHeight
        )
    }

    /** A one-line summary for the manifest and the test report. */
    fun describe(place: PlaceParameters, progress: Double): String {
        val camera = cameraFor(place, progress)
        return String.format(
            java.util.Locale.ROOT,
            "place=%s radius=%.2f ceiling=%.2f distance=%.2f lens=%.1f figure=%.3f eyeZ=%.2f",
            place.id,
            place.radiusMeters,
            place.ceilingMeters,
            camera.distanceToFigure,
            camera.verticalFovDegrees,
            camera.figureFraction,
            camera.eyeZ
        )
    }
}
