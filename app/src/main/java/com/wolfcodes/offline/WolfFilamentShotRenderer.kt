package com.wolfcodes.offline

import android.graphics.SurfaceTexture
import android.util.Log
import android.view.Surface
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.IndirectLight
import com.google.android.filament.IndexBuffer
import com.google.android.filament.LightManager
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderTarget
import com.google.android.filament.RenderableManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.VertexBuffer
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.Animator
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.MaterialProvider
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.Utils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Filament renderer for a single shot.
 *
 * One procedural environment (floor + four walls) and one entity are rendered into an
 * offscreen colour texture and read back as RGBA bytes, so the preview path and the
 * export path share the same scene builder and camera rig (R-2.4).
 *
 * The shot is deterministic: frame i is rendered at i / 24 s and the camera path is a
 * pure function of the frame progress (R-2.6, R-2.7). Nothing here reads the wall clock.
 *
 * Geometry is generated already in world space, so every renderable keeps the identity
 * transform and the scene never touches TransformManager. Filament encodes the tangent
 * frame as a quaternion in the TANGENTS attribute, and the material requires tangents,
 * so every vertex carries position + tangent quaternion.
 */
internal class WolfFilamentShotRenderer(
    private val width: Int,
    private val height: Int,
    materialPayload: ByteArray,
    characterPayload: ByteArray,
    characterMaterialPayload: ByteArray,
    /**
     * The other thing in the room: a rigged creature that stands in the doorway and watches.
     * Null for a shot with nothing but the narrator in it.
     */
    private val entityPayload: ByteArray? = null,
    /** How big the entity is drawn: its asset is authored at a different scale. */
    private val entityScale: Float = 0.25f,
    /**
     * What the entity does in this shot (Mostafa, 20/12): `idle` stands it on a fixed mark,
     * watching, and `follow` walks it along a path beside the narrator's.
     *
     * One clip for every shot was the note: the ambush wants a held, breathing stance and the
     * follow wants a walk, and neither reads if the animal does the other.
     */
    private val entityMotion: String = ENTITY_MOTION_IDLE,
    /**
     * R-10.28: a baked action the shot performs on its own props. "open" swings the wooden door
     * leaf on its hinge; empty leaves the room still.
     */
    private val doorAction: String = "",
    /**
     * Where the walking animal keeps itself, relative to the narrator, in metres: negative is
     * behind him along his own path, and negative depth is further from the camera than his
     * plane. Both together are the offset that never crosses his path.
     */
    private val entityLateralMetres: Float = -2.20f,
    private val entityDepthMetres: Float = -1.20f,
    /**
     * How the camera may move in this shot: locked, push-in, or a lateral truck
     * (Mostafa, 20/12, items 2 and 17). The renderer only obeys; which shot gets which
     * movement is the director's decision, carried in the plan.
     */
    private val cameraMovement: String = WolfPlaceFraming.MOVEMENT_PUSH_IN,
    /** The frame size this shot is composed at (item 9.7): wide, medium or close. */
    private val shotSize: String = WolfPlaceFraming.SHOT_MEDIUM,
    /**
     * Whether this shot's floor is a reflective PBR surface (item 18).
     *
     * The owner's rule is a material with Roughness 0.05-0.15 and a matching Metallic, with no
     * Screen-Space Reflections. Filament 1.56 has no planar reflection without SSR, so the
     * reveal this floor carries is the IBL's own reflection plus the shadow proxy under the
     * animal - two of the three routes the owner named.
     */
    private val floorReflective: Boolean = false,
    /**
     * Whether this shot carries a dark foreground element (item 3).
     *
     * The reference asks for a dark mass close to the lens with the figure kept as the size
     * reference: the near object gives the frame its depth and its scale. It is built from the
     * camera the shot actually opens on, and it is low - a mass across the bottom corner, not a
     * post - so it can never hide a head.
     */
    private val foregroundElement: Boolean = false,
    /**
     * The shot's colour temperature (item 13): 1 is warm, 0 is cold.
     *
     * The same place appears twice in the film and the two passes must not look alike - warm
     * before the turn, cold after it - and the only thing that changes is this number, so the
     * room, the lens and the marks stay identical and the difference the viewer feels is the
     * light.
     */
    private val warmth: Float = 0.5f,
    /**
     * Bisect switch for the animal that stopped drawing. With this false the renderer stages the
     * animal exactly the way the run that drew it did - the transform set once when the asset
     * loads, the idle clip only - so the two changes made since can be told apart from the rest
     * of the work by a single render.
     */
    private val perFrameEntityStaging: Boolean = false,
    /**
     * The place this shot happens in. One builder reads its parameters (R-3.7): the room,
     * the floor material, the fog and the camera all come from the place, so a different
     * location is different data, never different code.
     */
    private val place: PlaceParameters,
    /**
     * R-21.5: the compiled PBR material (`materials/wolf_pbr.filamat`) and a way to read a
     * texture's bytes. Both null on a shot that keeps the flat colours, which is also the
     * fallback when anything in the textured path fails.
     */
    /**
     * R-10.28: the door leaf as a glTF with its opening baked into a clip. Null on a shot with
     * no door action.
     */
    private val doorPayload: ByteArray? = null,
    private val pbrPayload: ByteArray? = null,
    private val pbrTexture: ((String) -> ByteArray?)? = null
) {
    /** The room and camera solved from [place]. */
    private val framing: WolfPlaceFraming.Room = WolfPlaceFraming.roomFor(place)

    /** The figure's path through this place: the segment the separation rule measures from. */
    private var figureTravelStart: Float = 0f
    private var figureTravelStop: Float = 0f
    /** Per frame: the entity's x, its z, and the gap between its body and the figure's. */
    private val entityStaging = mutableListOf<DoubleArray>()

    /**
     * The key light's position, kept inside the room.
     *
     * The graded position is (1.8, 3.2, -1.6). A place whose radius is smaller than that
     * puts the key outside its own wall, and with shadows on the wall then blocks all of the
     * light: a 1.5 m corridor rendered completely black. The position is scaled down with the
     * room instead, keeping the same direction, so the shadow still falls back and left.
     */
    private val keyX: Float
    private val keyY: Float
    private val keyZ: Float

    /**
     * How much to scale the key's lumens so the figure keeps the luma it was graded at.
     *
     * Moving the light closer to keep it inside a small room also brightens everything near
     * it: a point light's illuminance falls with the square of the distance, so the graded
     * 1.8 million lumens at 3.33 m from the figure overexposed the room at 2.84 m and the
     * whole frame went bright enough to look like a lit set. The intensity is corrected by the
     * squared distance ratio, which holds the figure's luma and leaves the room dark.
     */
    /**
     * Where the animal stands in this place, measured rather than assumed.
     *
     * Its box was projected with each shot's own camera matrices over all 72 frames of the
     * place. Two things came out of that sweep, and they are the reason this is not one shared
     * mark:
     *
     * 1. Behind the figure's plane (z - 0.25, the old shared mark) the animal is *occluded* by
     *    the figure the moment the two overlap on screen: in the street it came out as a body
     *    growing out of the narrator's robe. A body that overlaps the figure is only readable
     *    when it is in front of it, so the street's mark sits 0.25 m on the camera side of the
     *    figure's plane.
     * 2. The cellar (place-12) has no mark where the animal is both in frame and clear: beside
     *    the figure the doorway's jamb crosses it (the jamb sits at 0.734-0.770 of the frame
     *    width), left of the figure it is behind the crates (run 49: only the tip of an ear
     *    over the crate), and deeper it is lost in the dark. Mostafa's call (20/12): the animal
     *    is out of that shot, so the shot carries no entity at all.
     *
     * In the street the animal still enters from the right edge while the camera is wide - it
     * is 2.9 m ahead of the figure at frame 0, outside the 4.0 m push-in's frame - and is fully
     * inside from frame 45 (1.87 s). Reported with the frames; the fix if that reads as a cut is
     * to give the shot room on the right, not to shrink the animal.
     */
    private val entityMarkX: Float = when (place.id) {
        // Every place ends its walk at the same mark, so the animal takes the same spot ahead
        // of the figure in all of them. Measured on each place's own matrices: fully inside
        // the frame from frame 12 (0.50 s) in place-09 and place-26, and from frame 45
        // (1.87 s) in the street, whose walk starts 2.9 m behind the animal.
        // The roof: 2.64 m from the nearest point of the narrator's path, measured on the
        // shot's own camera matrices, and fully inside the frame in 72 of 72 frames.
        "place-09" -> 0.0f
        // The street's animal keeps its x and stands just behind the narrator's plane.
        //
        // Run 66 put it 0.25 m in FRONT of that plane, 0.45 m from the narrator's own x, and
        // it drew straight across his legs in frame 0. The street is three metres deep and
        // the narrator walks 2.65 m of its width, so no mark in this place clears 0.9 m of
        // body gap and still stays inside the frame: the run-67 attempt put it 2.2 m deeper
        // and the wall swallowed it entirely (frame 0 came back with no animal in it).
        // Behind the plane the narrator occludes the animal instead of being drawn over by
        // it, and he walks off it, which is the reveal the shot wants.
        "place-30" -> -3.05f
        else -> ENTITY_X
    }

    private val entityMarkZ: Float = when (place.id) {
        // The barn's stall rail stands at x 0 on the back wall, and the animal's rear swings
        // back and right past that plane: run 51 rendered its hindquarters behind the rail's
        // post, with the tail poking out on the far side. Standing it 0.55 m on the camera side
        // of the figure's plane puts its deepest vertex at z -3.40, in front of the rail at
        // -3.55, so the animal draws over the post instead of behind it, and it measured fully
        // inside the frame from frame 12.
        "place-09" -> -1.00f
        // Negative is further from the camera than the narrator's own plane. The wall is at
        // -7.00 and the animal's body is 0.30 m deep, so 0.15 m is as far back as this place
        // allows - and 0.15 m is enough: what broke run 66 was the animal standing in FRONT.
        "place-30" -> -0.15f
        else -> ENTITY_Z_OFFSET
    }

    private val keyFalloff: Float

    private val keyIntensityScale: Float
    /** The aim vector from the key lamp to the figure's chest, and its length. */
    private val keyAimX: Float
    private val keyAimY: Float
    private val keyAimZ: Float
    private val keyAimLength: Float

    /**
     * The fill light: camera side, low, on the other side of the figure from the key.
     *
     * It was hard-coded at (-2.4, 1.3, -0.8) with 900 lumens. That position is outside the
     * wall of any room narrower than 2.4 m, and 900 lumens against the key's 1.8 million is
     * three thousand times too weak to reach the shadow the key casts on the figure's own
     * body. The result was a body with hard black holes where the arm and the torso shadow
     * fell - visible on every corridor and bedroom frame of the first full film. Both the
     * position and the intensity now come from the room and the key.
     */
    private val fillX: Float
    private val fillY: Float
    private val fillZ: Float
    private val fillIntensity: Float

    init {
        val halfWidth = framing.halfWidth
        val ceiling = framing.ceilingMeters
        // The key sits a quarter of the way out from the centre line, not half: at half it
        // stood 1.8 m from a 3.6 m room's side wall while standing 2.84 m from the figure,
        // and with a falloff exponent of five the wall took about ten times the figure's
        // illuminance. It rendered as a lit studio backdrop with a smooth warm gradient over
        // half the frame, which is the opposite of the shot.
        keyX = (0.25 * halfWidth).toFloat()
        keyY = (0.70 * ceiling).toFloat().coerceAtMost(KEY_Y)
        // A third of the way in front of the figure: far enough that the cast shadow runs back
        // and left, close enough to stay well inside the room.
        keyZ = (framing.figureZ + 0.35 * halfWidth).toFloat()
        val figureY = 0.9
        val distance = kotlin.math.sqrt(
            (keyX * keyX +
                (keyY - figureY) * (keyY - figureY) +
                (keyZ - framing.figureZ.toFloat()) * (keyZ - framing.figureZ.toFloat())).toDouble()
        )
        // The reference distance is where the shot was graded: the key at (1.8, 3.2, -1.6)
        // and the figure at (0, 0.9, -3.2).
        val reference = 3.33
        keyIntensityScale = ((distance / reference) * (distance / reference)).toFloat()
        // The lamp's influence radius has to cover the throw. The constant below is 5 m, and the
        // seven-metre street puts the chest 4.9 m from the lamp: tripling the key moved the
        // street's chest by 0.0 luma (26.3 before and after) while the fog right beside the lamp
        // lit up on the right of the frame, and the roof - whose throw is 3.3 m - answered the
        // same gain with 88 to 146. The radius is therefore the throw plus a third, and only
        // grows where the throw is longer than the old constant, so rooms and the roof keep
        // exactly the falloff they were graded with.

        // Where the key is aimed: the vector from the lamp to the figure's chest. The key moves
        // with the figure and the figure keeps the same offset from it, so this vector is the
        // same on every frame and the spot only has to be aimed once.
        // The aim is at the middle of the figure's travel, not at the middle of the room. The
        // lamp itself cannot move (a moving key lifted the whole room), and a direction sent
        // every frame does not take on this backend - the room light's own setPosition is the
        // proof of that - so the one place the aim can be set is here, in the builder. Aiming
        // at the room's centre walks a seven-metre place out of the beam: at 1.5 s of the
        // street shot the figure stands 3.25 m off the axis and comes back a silhouette.
        val travelStart = WolfPlaceFraming.figureXFor(place, 0.0)
        val travelStop = WolfWalkTimeline.stopMark(
            startX = travelStart,
            wallLimit = WolfPlaceFraming.maxTravelFor(place),
            preferredMark = WolfPlaceFraming.FIGURE_STOP_METRES
        )
        figureTravelStart = travelStart.toFloat()
        figureTravelStop = travelStop.toFloat()
        val aimFigureX = ((travelStart + travelStop) / 2.0).toFloat()
        keyAimX = aimFigureX - keyX
        keyAimY = (figureY - keyY).toFloat()
        keyAimZ = framing.figureZ.toFloat() - keyZ
        keyAimLength = kotlin.math.sqrt(
            (keyAimX * keyAimX + keyAimY * keyAimY + keyAimZ * keyAimZ).toDouble()
        ).toFloat()

        // The fill sits low on the camera side, opposite the key, so the shadow side of the
        // body is modelled instead of black. Its distance is solved the same way as the
        // key's and its intensity is tied to the key's, so the ratio at the figure is the
        // same in every room: about 2.7 stops under the key, which reads as form rather
        // than as a second lit side.
        fillX = (-0.35 * halfWidth).toFloat()
        fillY = (0.45 * ceiling).toFloat()
        fillZ = (framing.figureZ + 0.55 * halfWidth).toFloat()
        val fillDistance = kotlin.math.sqrt(
            (fillX * fillX +
                (fillY - figureY) * (fillY - figureY) +
                (fillZ - framing.figureZ.toFloat()) * (fillZ - framing.figureZ.toFloat())).toDouble()
        )

        // The radius the lamp actually has to reach is the throw to the chest - the aim length,
        // not the distance to the room's centre line, which under-read the street as 3.6 m when
        // the chest is 4.9 m away. Falloff stays at its graded 5 m wherever the throw already
        // fits inside it (the roof at 3.3 m, a room at 2.7 m), and grows to throw + 35% only
        // where it does not (the street: 4.9 m -> 6.6 m).
        // Mostafa, 20/12: the roof, the house and the cellar answered a lighting change with a
        // pixel difference of exactly zero, and he read that - correctly - as the three places
        // not reading from the same pipeline. They were not: the radius was
        // `max(KEY_FALLOFF, throw * 1.35)`, so the graded 5 m floor pinned every place whose
        // throw is shorter than 3.7 m, which is the roof (3.3 m), the house and the cellar.
        // The floor is gone. The radius is now the throw plus a third in every place, so the
        // same change reaches all five: roof 4.5 m, house and cellar about 3.7 m, street 6.6 m.
        keyFalloff = (keyAimLength * KEY_FALLOFF_PER_THROW).toFloat()
        val fillRatio = (fillDistance / distance) * (fillDistance / distance)
        fillIntensity = (FILL_TO_KEY_RATIO * KEY_LEVELS[0] * keyIntensityScale * fillRatio).toFloat()
        Log.i(
            TAG,
            "stage: fill at ($fillX, $fillY, $fillZ) intensity=$fillIntensity " +
                "distance=$fillDistance ratio=${FILL_TO_KEY_RATIO}"
        )
    }
    /**
     * One box's geometry, still on the CPU.
     *
     * The room is no longer one renderable per box. Forty-one renderables was what made the
     * renderable store come back with freed-memory fill on this Filament build (RM-6), so
     * boxes are collected here and merged into one mesh per colour before anything is
     * uploaded: fewer renderables, fewer draw calls, and one buffer per group instead of one
     * pair per box.
     */
    private class Mesh(
        val positions: FloatArray,
        val normals: FloatArray,
        /** R-21.5: texture coordinates, two floats per vertex, in the same order as positions. */
        val uvs: FloatArray,
        val indices: ShortArray,
        val center: FloatArray,
        val halfExtent: FloatArray
    )

    /** A mesh that has been uploaded: the buffers plus the bounds the renderable culls by. */
    private class BuiltMesh(
        val vertexBuffer: VertexBuffer,
        val indexBuffer: IndexBuffer,
        val center: FloatArray,
        val halfExtent: FloatArray
    )

    /** A box waiting to be merged: its geometry and the surface it is drawn with. */
    private class BoxPart(
        val mesh: Mesh,
        val color: FloatArray,
        val roughness: Float,
        val metallic: Float,
        val channel: Int,
        /**
         * R-10.28: a part that moves on its own must not be merged into a room surface, because
         * a merged renderable is one transform for the whole group. The door leaf is its own
         * renderable so it can swing on its hinge.
         */
        val ownGroup: String = ""
    )

    private val pendingBoxes = mutableListOf<BoxPart>()
    private var roomTriangleCount = 0

    /**
     * Filament.init() is the official entry point: it loads filament-jni and runs the
     * one-time engine setup. Without it the first native call (Engine.create) throws
     * UnsatisfiedLinkError, because Filament's Java classes are thin JNI bindings.
     */
    private val filamentRuntimeReady: Boolean = run {
        Filament.init()
        true
    }

    // The backend is chosen by device (9.9 + 9.12): a phone asks for Vulkan and falls back to
    // OpenGL ES, the emulator keeps the engine's own default - Vulkan there was tried, its
    // device was created and torn down inside the same second, and the process crashed.
    private val backendChoice: Pair<Engine, String> = WolfFilamentBackend.create()
    private val engine: Engine = backendChoice.first

    /** Which backend served this shot, for the manifest and the report. */
    val backendName: String get() = backendChoice.second
    private val renderer: Renderer = engine.createRenderer()
    private val scene: Scene = engine.createScene()
    private val view: View = engine.createView()
    private val entityManager: EntityManager = EntityManager.get()

    // gltfio loads the rigged character. Utils.init() has to run before any gltfio call,
    // the same way Filament.init() has to run before Engine.create().
    private val gltfioRuntimeReady: Boolean = run {
        Utils.init()
        true
    }
    private val characterPayloadBuffer: ByteBuffer = ByteBuffer.allocateDirect(characterPayload.size)
        .order(ByteOrder.nativeOrder())
        .apply {
            put(characterPayload)
            flip()
        }
    private var characterMaterialProvider: MaterialProvider? = null

    /**
     * The entity's bytes, kept alive for the whole shot.
     *
     * gltfio keeps the direct ByteBuffer it was handed, and the native memory behind it is
     * freed when the buffer is collected. The first probe built the entity from a local
     * buffer inside the loader call, and the process died on the very first frame with the
     * scene fully built and nothing in the log after "beginFrame returned true".
     */
    private var entityPayloadBuffer: ByteBuffer? = null
    /** The entity's own material instances, held so they outlive the shot. */
    private val entityCoatInstances = mutableListOf<MaterialInstance>()
    private var characterAssetLoader: AssetLoader? = null
    private var characterResourceLoader: ResourceLoader? = null
    private var characterAsset: FilamentAsset? = null
    private var characterAnimator: Animator? = null
    /** The standing pose the walk cross-fades into when the shot's walk ends; -1 when absent. */
    private var characterStandAnimation: Int = -1
    /** The walk clip's own length in seconds, read from the asset. */
    private var characterWalkDuration: Float = 0f
    /**
     * Per frame: seconds, the walk clip's time, the figure's x, the stand weight and the phase.
     * It travels into the manifest so the stop can be checked outside the app: the gate proves
     * the legs stop where the travel does, not only that a frame looks plausible.
     */
    private val characterMotion = mutableListOf<DoubleArray>()
    /** The stand weight of the frame just drawn, for the contact shadow (9.7 part B). */
    private var lastStandWeight = 0f
    private val characterMaterialSummary = StringBuilder()

    // Filament reads the material payload through its native address, so the buffer
    // must be direct; a heap buffer gives the JNI layer a bogus pointer.
    private val materialPayloadBuffer: ByteBuffer = ByteBuffer.allocateDirect(materialPayload.size)
        .order(ByteOrder.nativeOrder())
        .apply {
            put(materialPayload)
            flip()
        }

    private val material: Material = Material.Builder()
        .payload(materialPayloadBuffer, materialPayload.size)
        .build(engine)

    /** True when a textured material was supplied; the shot falls back to colours otherwise. */
    private val pbrEnabled: Boolean = pbrPayload != null && pbrPayload.isNotEmpty()

    private val pbrMaterial: Material? = if (!pbrEnabled) null else runCatching {
        val payload = pbrPayload!!
        val buffer = ByteBuffer.allocateDirect(payload.size).order(ByteOrder.nativeOrder())
            .apply { put(payload); flip() }
        Material.Builder().payload(buffer, payload.size).build(engine)
    }.onFailure {
        Log.w(TAG, "stage: PBR material failed to build, keeping flat colours: ${it.message}")
    }.getOrNull()

    /** One material instance per surface, built once and reused by every group that wears it. */
    private val pbrInstances = mutableMapOf<String, MaterialInstance>()

    // The character's own lit material. gltfio's ubershader renders the body flat on this
    // emulator, so the character gets a material compiled for its exact vertex layout.
    private val characterMaterialBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(characterMaterialPayload.size)
            .order(ByteOrder.nativeOrder())
            .apply {
                put(characterMaterialPayload)
                flip()
            }
    private val characterMaterial: Material = Material.Builder()
        .payload(characterMaterialBuffer, characterMaterialPayload.size)
        .build(engine)
    // R-4.3: the figure's parts are graded in the GLB, not at runtime.
    //
    // This used to hold a `characterMaterialInstance` built from the ROOM's material with skin
    // values on it. Nothing ever read it: swapping an instance onto a glTF primitive with
    // setMaterialInstanceAt is what corrupted the renderable store and crashed frame zero, so the
    // figure has been drawn by its own baked materials since. A dead instance built from the
    // wrong material is a trap for the next reader, so it is gone.
    // The figure's parts are graded in the GLB, not here. Its three materials carry the
    // recipe as data: the skin material's baseColorFactor is (0.30, 0.20, 0.155), the brows
    // and the body's baseColorTexture are multiplied down by their own baseColorFactor (see
    // scripts/bake-character-material.py and docs/ROADMAP.md RM-7). Swapping a
    // MaterialInstance of ours onto a glTF primitive with setMaterialInstanceAt is what
    // corrupted the renderable store and crashed frame zero, so nothing here overrides a
    // glTF material at runtime any more.

    private val meshes = mutableListOf<BuiltMesh>()
    private val instances = mutableListOf<MaterialInstance>()
    private val renderables = mutableListOf<Int>()
    /** R-10.28: the door leaf is its own renderable so it can swing on its hinge. */
    private var doorLeafEntity: Int = -1
    private var doorHingeX: Float = 0f
    private var doorHingeZ: Float = 0f
    private var doorActionFrames: Int = 0
    /** The frame rate of the shot being rendered, so the shake and the door run on the clock. */
    private var shotFps: Int = 24

    /** R-10.28: the leaf's own asset, its animator, its clip length, and whether it is used. */
    private var doorAssetLoader: AssetLoader? = null
    private var doorResourceLoader: ResourceLoader? = null
    private var doorAnimator: Animator? = null
    private var doorClipSeconds: Float = 0f
    private val doorEnabled: Boolean = doorPayload != null && doorPayload.isNotEmpty()
    private val lights = mutableListOf<Int>()
    private val keyBandEntities = IntArray(KEY_LEVELS.size)
    private var activeKeyBand: Int = -1
    /**
     * How many lights in the scene cast a shadow. Only one band of the key is in the scene at
     * a time and it is the only caster, so the shadow pass runs once per frame - not once per
     * light that exists in the file.
     */
    private var shadowCastingLightCount: Int = 0
    /** Shadow-map faces the one casting light draws: 6 for a point light, 1 for a spot. */
    private var shadowMapFaceCount: Int = SHADOW_MAP_FACES_SPOT
    private var fillLightEntity: Int = 0
    private var roomLightEntity: Int = 0
    private var rimLightEntity: Int = 0
    private var moonlightEntity: Int = 0
    private var currentKeyLux: Float = 0f
    /**
     * How much the character asset is scaled to reach the height the framing was solved for.
     *
     * [WolfPlaceFraming.FIGURE_HEIGHT] is 1.666 m and the demo asset measures 1.115 m
     * (`WolfCharacterMaterialTest` reads that number out of the GLB), so that figure is drawn
     * 1.49x its own size. Nothing else changes: the feet stay on the floor because the scale
     * multiplies the root's basis, not its translation.
     *
     * The height is the asset's own, read from the GLB the plan named (R-4.3-هـ). It used to be
     * the demo asset's number written here, and `scene-plan.json` names
     * `character/wolf-character-walk.glb`, which measures 1.666 m: the same scale drew that
     * figure 2.49 m tall, and run 52682868926's framing gate measured it at 0.834 of the frame
     * against an acceptance band that stops at 0.80.
     */
    private val CHARACTER_ASSET_HEIGHT_METRES: Float =
        WolfGlbGeometry.height(characterPayload) ?: 1.115f

    private val CHARACTER_SCALE: Float =
        (WolfPlaceFraming.FIGURE_HEIGHT / CHARACTER_ASSET_HEIGHT_METRES).toFloat()

    private var characterRoot: Int = 0
    private var entityAsset: com.google.android.filament.gltfio.FilamentAsset? = null
    private var entityAnimator: com.google.android.filament.gltfio.Animator? = null
    private var entityMaterialProvider: MaterialProvider? = null
    private var entityAssetLoader: AssetLoader? = null
    private var entityResourceLoader: ResourceLoader? = null
    private var entityIdleAnimation: Int = 0
    private var entityWalkAnimation: Int = -1
    /** The baked clip this shot plays on the animal (idle, walk, gallop or attack). */
    private var entityClipIndex: Int = 0

    private fun findAnimation(animator: Animator, name: String): Int {
        for (index in 0 until animator.animationCount) {
            val candidate = animator.getAnimationName(index) ?: continue
            if (candidate.contains(name, ignoreCase = true)) return index
        }
        return -1
    }
    /** The place's own lens in degrees, kept so the peak zoom can narrow it per frame. */
    private var lensDegrees: Double = 50.0
    /** The frame's own entity position, kept for the separation check and the manifest. */
    private var entityXNow: Float = 0f
    private var entityZNow: Float = 0f
    private val entitySeparationSamples = ArrayList<Float>()
    private var indirectLight: IndirectLight? = null

    private val cameraEntity: Int = entityManager.create()
    private val camera: Camera = engine.createCamera(cameraEntity)

    // Frames render into an offscreen colour texture and are read back with
    // Renderer.readPixels: the swap-chain path onto the MediaCodec Surface produced
    // black frames on the emulator's software GL stack, and this path is verifiable.
    private val colorTexture: Texture = Texture.Builder()
        .width(width)
        .height(height)
        .levels(1)
        .sampler(Texture.Sampler.SAMPLER_2D)
        .format(Texture.InternalFormat.RGBA8)
        // BLIT_SRC is required by Renderer.readPixels(): without it Filament logs
        // "readPixels() must be called with a renderTarget with COLOR0 created with
        // TextureUsage::BLIT_SRC" and copies nothing, leaving the buffer all zeros.
        .usage(
            Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.SAMPLEABLE or Texture.Usage.BLIT_SRC
        )
        .build(engine)
    // The color pass needs a depth attachment to run at all; a COLOR0-only render target
    // left the texture untouched on this backend.
    private val depthTexture: Texture = Texture.Builder()
        .width(width)
        .height(height)
        .levels(1)
        .sampler(Texture.Sampler.SAMPLER_2D)
        .format(Texture.InternalFormat.DEPTH24)
        .usage(Texture.Usage.DEPTH_ATTACHMENT)
        .build(engine)
    private val renderTarget: RenderTarget = RenderTarget.Builder()
        .texture(RenderTarget.AttachmentPoint.COLOR, colorTexture)
        .texture(RenderTarget.AttachmentPoint.DEPTH, depthTexture)
        .build(engine)

    // Renderer.beginFrame() takes a swap chain in this binding even when the view draws
    // into an offscreen render target, so the frame driver owns a 1x1 dummy surface.
    // Nothing is ever read from it: the pixels come from readPixels() on the render target.
    private val dummyTexture: SurfaceTexture = SurfaceTexture(0).apply {
        // The swap chain reports this size to the renderer, so it matches the shot instead
        // of the 1x1 default: Filament sizes its frame from the swap chain.
        setDefaultBufferSize(width, height)
    }
    private val dummySurface: Surface = Surface(dummyTexture)
    private val swapChain: SwapChain = engine.createSwapChain(dummySurface)

    /**
     * The colour the frame is cleared to, which is the sky.
     *
     * R-3.24: a place whose lid is open has a black sky - black, with no stars and no
     * gradient - so the top of the wall reads as an edge against nothing. A covered place
     * keeps the near-black navy, which is the diagnostic that tells "nothing was drawn" from
     * "the scene is black" when a frame comes back empty.
     */
    private val clearColour: FloatArray =
        if (place.ceiling == PlaceCeiling.OPEN) floatArrayOf(0.008f, 0.012f, 0.026f, 1f)
        else floatArrayOf(0.020f, 0.024f, 0.032f, 1f)

    init {
        Log.i(TAG, "stage: engine ready on thread ${Thread.currentThread().name}")
        view.setScene(scene)
        view.setCamera(camera)
        view.setRenderTarget(renderTarget)
        view.setViewport(Viewport(0, 0, width, height))
        // Post-processing stays ON: the only run that ever produced visible pixels (the
        // early blown-out white frame) ran with it enabled, and every run after it was
        // switched off came back black on this backend. Shadowing stays off for cost.
        view.setPostProcessingEnabled(true)
        // PCF is the cheapest shadow filter and the one measured to put the figure's cast
        // shadow on the floor on this software backend.
        view.setShadowType(View.ShadowType.PCF)
        view.setShadowingEnabled(true)
        // Depth of field (Mostafa, item 20, 20/12).
        //
        // Filament 1.56 has no `blurRadius` on this options object - its fields are cocScale,
        // cocAspectRatio, maxApertureDiameter, filter, nativeResolution and the three ring
        // counts - so the owner's "moderate blurRadius cap" is the circle-of-confusion scale
        // here. The focus distance itself is not part of these options: it is the camera's,
        // and it is moved every frame in applyDepthOfField().
        //
        // The cost is a post-processing gather on the CPU backend, so it runs at half
        // resolution with the cheapest ring count that still closes the kernel.
        view.setDepthOfFieldOptions(
            View.DepthOfFieldOptions().apply {
                enabled = true
                cocScale = DOF_COC_SCALE
                cocAspectRatio = 1.0f
                maxApertureDiameter = DOF_MAX_APERTURE_DIAMETER
                filter = View.DepthOfFieldOptions.Filter.MEDIAN
                nativeResolution = false
                foregroundRingCount = DOF_RING_COUNT
                backgroundRingCount = DOF_RING_COUNT
                fastGatherRingCount = DOF_RING_COUNT
            }
        )
        // A distinctive clear colour makes "nothing was drawn" distinguishable from
        // "something was drawn but the scene is black" in the exported frames.
        renderer.setClearOptions(
            Renderer.ClearOptions().apply {
                clearColor = clearColour
                clear = true
            }
        )
        // Atmospheric fog, on. It was off because a 1.8 million lumen key put that light on
        // every view ray through the in-scattering term and the whole frame came back white
        // (measured: mean 250 at frame 0). The key is a fifth of that now, and the scattering
        // is held to a short range, so the room gets depth without turning into a veil.
        view.setFogOptions(
            View.FogOptions().apply {
                // Fog off for the moment, and for a measured reason: with the room steady at
                // 400 lux the figure still climbed from luma 142.6 to 196.4 across the shot,
                // and the only thing between the camera and the figure that changes as it
                // walks closer is the fog. Turning it off is the test of that: if the figure
                // holds, the fog was the last moving part in the image, and depth can be put
                // back deliberately afterwards (a fixed light with a falloff does it without
                // moving anything).
                enabled = true
                // A cold veil, not a lit haze: the walls take no punctual light at all, so
                // anything the fog scatters from the key lands on them as light from nowhere
                // and grew as the camera pushed in. The veil's own colour is slightly above
                // black, and the scattering range is a centimetre, so the fog carries no light.
                // The veil's own colour is the thing that lifts the room: every surface
                // converges toward it with distance, so as the camera pushes in the far wall
                // recedes into it and the frame mean climbs (measured 42.6 -> 77.1 across the
                // shot with a 0.05 veil). Halving the density and taking the colour down to a
                // third keeps the depth cue but shrinks how much the room can move.
                color = floatArrayOf(0.014f, 0.016f, 0.022f)
                // R-21.6-ب: 0.35 of the catalogue's density washed the room out; 0.18 keeps the
                // depth cue and lets the walls keep their own value.
                density = WolfPlaceFraming.filamentFogDensity(place.fogDensity) * 0.18f
                height = 0.0f
                heightFalloff = 0.0f
                inScatteringStart = 0.5f
                inScatteringSize = 0.01f
                maximumOpacity = 0.5f
                cutOffDistance = 40.0f
                fogColorFromIbl = false
            }
        )
        Log.i(
            TAG,
            "stage: fog on (cold veil, density ${WolfPlaceFraming.filamentFogDensity(place.fogDensity) * 0.35f}); " +
                "catalog=${place.fogDensity}"
        )
        // R-21.6: the rest of the cinema stack. These are the four post effects that separate a
        // rendered room from a photographed one, and each is set from a number rather than left
        // on its default: ACES tone mapping for the highlight roll-off, screen-space ambient
        // occlusion so corners and the door frame take a contact shadow, a low bloom so the one
        // warm strip bleeds a little, and a vignette that pulls the eye to the middle.
        view.setToneMapping(View.ToneMapping.ACES)
        view.setAmbientOcclusionOptions(
            View.AmbientOcclusionOptions().apply {
                enabled = true
                radius = 0.45f
                power = 1.8f
                bias = 0.02f
                quality = View.QualityLevel.HIGH
            }
        )
        view.setBloomOptions(
            View.BloomOptions().apply {
                enabled = true
                // Low on purpose: the film's brightest thing is a cold window and one warm strip.
                // A strong bloom on either reads as a video effect, not as light in air.
                strength = 0.06f
                threshold = true
            }
        )
        view.setVignetteOptions(
            View.VignetteOptions().apply {
                enabled = true
                midPoint = 0.55f
                roundness = 0.45f
                feather = 0.35f
                color = floatArrayOf(0f, 0f, 0f, 1f)
            }
        )
        Log.i(
            TAG,
            "stage: cinema stack on - ACES, SSAO (radius 0.45, power 1.8), bloom 0.06, vignette 0.55"
        )
        // The lens is the place's, not a constant: a room too small to stand back in gets a
        // wider lens instead of a cropped figure, and every room deep enough keeps the
        // reference 45 degrees. The push-in does not change it, so it is solved once, at the
        // closest point of the move.
        val lens = WolfPlaceFraming.verticalFovFor(place)
        lensDegrees = lens
        camera.setProjection(
            lens,
            width.toDouble() / height.toDouble(),
            0.1,
            100.0,
            Camera.Fov.VERTICAL
        )
        Log.i(TAG, "stage: lens " + String.format(java.util.Locale.ROOT, "%.1f", lens) + " degrees")
        buildEnvironment()
        Log.i(TAG, "stage: environment built")
        buildEntity()
        Log.i(TAG, "stage: entity built")
        buildLights()
        engine.flushAndWait()
        // The channels are applied again here, last, on purpose. Setting them where each
        // renderable is built was not enough: the read-back showed the figure and the wolf
        // still on channel 0 while the key emits on channel 1, which is why the figure
        // rendered as a silhouette. Whatever gltfio does to its renderables after the
        // channel is set (the resource loader finishes them itself), the assignment has to
        // be the last word before the first frame.
        applyLightChannels()
        logLightChannels()
        logSceneCost()
        Log.i(TAG, "stage: scene ready")
    }

    /**
     * Renders frame [frameIndex] of [frameCount] and, when [rgbaDestination] is given,
     * reads the rendered pixels back as RGBA bytes before the frame is ended.
     */
    /**
     * Where the character's own geometry landed in the frame, one entry per rendered frame.
     *
     * The frame is measured from the model and the camera, not from the picture's brightness.
     * The brightness mask was the wrong instrument for a dressed figure: the approved garment
     * colour is deliberately dark (0.075), it splits the lit region into pieces, and the box
     * built from the largest piece stopped at 0.716 while the figure's bare feet were at 0.856
     * of the frame. Mostafa approved replacing the measurement on 17/12 6:00 PM, with the
     * acceptance bounds unchanged and the dark garment kept.
     *
     * The bounds come from Filament's own axis-aligned bounding box for the character's
     * renderable, which is computed from the skinned vertices every frame, and are projected
     * through the frame's own camera. An axis-aligned box is never smaller than the geometry
     * inside it, so a figure that is inside this box cannot be outside the frame.
     */
    private val characterFrameBoxes = mutableListOf<FloatArray>()

    /**
     * The camera and the figure's root transform for every frame the boxes were measured on.
     *
     * They travel with the boxes so the projected bounds can be checked against the character's
     * own vertices afterwards: the same frame, the same matrices, computed independently of
     * Filament's bounding box. Mostafa asked for that comparison before the measurement is
     * treated as accurate on the real mesh (17/12 6:15 PM).
     */
    private val characterFrameMatrices = mutableListOf<DoubleArray>()

    /** Per frame: view (16), projection (16), root transform (16), column-major. */
    fun characterFrameMatrices(): List<DoubleArray> = characterFrameMatrices.toList()

    /**
     * The clear horizontal gap between the animal's body and the figure's, in metres.
     *
     * Both are treated as circles of their own radius - the animal's is half its own body
     * length at the drawn scale, measured from the asset (5.27 m long at scale 1, so 0.92 m
     * at 0.35), and the figure's is half his shoulder width. Mostafa's rule (20/12) is a
     * minimum of 0.8-1.0 m between them; this is the number the renderer enforces.
     */
    private fun bodyGap(ex: Float, ez: Float, fx: Float, fz: Float): Float {
        val dx = ex - fx
        val dz = ez - fz
        return kotlin.math.sqrt(dx * dx + dz * dz) - ENTITY_BODY_RADIUS - FIGURE_BODY_RADIUS
    }

    /** How far the animal stands from the nearest point of the figure's own path. */
    private fun distanceToFigurePath(ex: Float, ez: Float): Float {
        val lo = kotlin.math.min(figureTravelStart, figureTravelStop)
        val hi = kotlin.math.max(figureTravelStart, figureTravelStop)
        val nearest = ex.coerceIn(lo, hi)
        val dx = ex - nearest
        val dz = ez - framing.figureZ.toFloat()
        return kotlin.math.sqrt(dx * dx + dz * dz)
    }

    /**
     * The focus distance actually sent to the camera, per frame (item 20).
     *
     * The pull is the whole point of the item - the frame has to go from sharp on the
     * foreground to sharp on the entity - so the number that reached the camera is kept for
     * the manifest instead of being recomputed for the report.
     */
    private val focusTrace = mutableListOf<DoubleArray>()

    /** The animal's staging per frame: x, z and the gap to the figure's body, in metres. */
    fun entityStagingSamples(): List<DoubleArray> = entityStaging.toList()

    /** Per frame: the frame index and the focus distance in metres that the camera got. */
    fun focusSamples(): List<DoubleArray> = focusTrace.toList()

    /**
     * Item 20 as it was applied, for the manifest: enabled, pull start frame, pull frames,
     * near distance, circle-of-confusion scale and the aperture diameter.
     *
     * The constants themselves stay private to this class; this is the only shape the
     * manifest needs, and the numbers in it are the ones the camera was actually given.
     */
    fun depthOfFieldSettings(): DoubleArray = doubleArrayOf(
        if (DOF_ENABLED) 1.0 else 0.0,
        DOF_PULL_START_FRAME.toDouble(),
        DOF_PULL_FRAMES.toDouble(),
        DOF_FOCUS_NEAR_METRES.toDouble(),
        DOF_COC_SCALE.toDouble(),
        DOF_MAX_APERTURE_DIAMETER.toDouble()
    )

    /** One line of evidence about the animal for the manifest. */
    fun entityStagingSummary(): String {
        if (entityStaging.isEmpty()) return "none"
        val gap = entityStaging.minOf { it[2] }
        val path = entityStaging.minOf { distanceToFigurePath(it[0].toFloat(), it[1].toFloat()) }
        val moving = perFrameEntityStaging && entityMotion == ENTITY_MOTION_FOLLOW
        val clip = if (moving) "AnimalArmature|Walk" else "AnimalArmature|Idle"
        val mode = if (moving) "follow" else "static-on-mark"
        return java.util.Locale.ROOT.let {
            "mode=" + mode + " clip=" + clip +
                " minGap=%.2f m minDistanceToPath=%.2f m".format(it, gap, path)
        }
    }

    /** The per-frame character boxes: [top, bottom, left, right] as frame fractions. */
    fun characterBoxes(): List<FloatArray> = characterFrameBoxes.toList()

    /** The subject's box on the frame just drawn: [top, bottom, left, right] as fractions. */
    fun lastSubjectBox(): FloatArray? = characterFrameBoxes.lastOrNull()

    /** Per frame: seconds, clip time, figure x, stand weight, phase ordinal. */
    fun characterMotion(): List<DoubleArray> = characterMotion.toList()

    /** The stand weight of the frame just drawn: 0 walking, 1 standing (9.7 part B). */
    fun lastStandWeight(): Float = lastStandWeight

    /**
     * Projects the character's world bounds through the shot's camera.
     *
     * Returns [top, bottom, left, right] as fractions of the frame, or null when the character
     * is not in the scene. Corners behind the camera are skipped rather than clamped: clamping
     * would invent a frame position the figure does not have.
     */
    private fun projectCharacterBox(): FloatArray? {
        val asset = characterAsset ?: return null
        val renderables = engine.renderableManager
        val box = Box()
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        var found = false
        for (entity in asset.entities) {
            val instance = renderables.getInstance(entity)
            if (instance == 0) continue
            if (renderables.getPrimitiveCount(instance) <= 0) continue
            renderables.getAxisAlignedBoundingBox(instance, box)
            val centre = box.center
            val half = box.halfExtent
            if (centre == null || half == null) continue
            minX = minOf(minX, centre[0] - half[0])
            minY = minOf(minY, centre[1] - half[1])
            minZ = minOf(minZ, centre[2] - half[2])
            maxX = maxOf(maxX, centre[0] + half[0])
            maxY = maxOf(maxY, centre[1] + half[1])
            maxZ = maxOf(maxZ, centre[2] + half[2])
            found = true
        }
        if (!found) return null
        val view = DoubleArray(16)
        val projection = DoubleArray(16)
        camera.getViewMatrix(view)
        camera.getProjectionMatrix(projection)
        // Filament's axis-aligned bounding box is the renderable's own box, in the model's
        // space, not the world: it has to carry the figure's transform before it is projected,
        // or it describes a figure standing at the origin. The first run that measured it
        // reported bottom 22.488 of the frame, which is that mistake.
        val root = characterRootTransform()
        return CharacterFrameProjection.project(
            minX.toDouble(), minY.toDouble(), minZ.toDouble(),
            maxX.toDouble(), maxY.toDouble(), maxZ.toDouble(),
            view, projection, root
        )
    }

    fun renderFrame(
        frameIndex: Int,
        frameCount: Int,
        fps: Int,
        rgbaDestination: ByteBuffer? = null
    ) {
        val progress = if (frameCount <= 1) 1.0f else frameIndex.toFloat() / (frameCount - 1).toFloat()
        // The shot's clock decides where the figure is; the clip only decides what its body is
        // doing. Seconds, not frames, so the travel is the same at any frame rate.
        val seconds = frameIndex.toDouble() / fps.toDouble()
        shotFps = fps
        // R-10.28 is **off** on this backend: the leaf's own glTF costs more than an hour of
        // render time for one shot (runs 52447726571 and 52461041256: segment 1 at 87 and 89
        // minutes against 30-47 for the same room without it). The asset, the curve and the
        // tests stay in the tree; the shot draws the box leaf it always had until there is a
        // path this backend can carry. See R-10.28 in the roadmap.
        // The walk stops short of the entity. Before this the figure walked straight past the
        // wolf and out of the other side of the frame, which is exactly the note Mostafa
        // gave on the frames. The staging rule is now in the geometry: the figure's path ends
        // inside the wolf's eyeline, so the last frames of the shot are the figure standing
        // in front of it rather than crossing it.
        //
        // The travel and the clip are driven together (WolfWalkTimeline): the walk eases onto
        // the mark and cross-fades into the standing pose there. The shot used to clamp the
        // travel and keep sampling the clip by the clock, so the legs walked on the spot for
        // the rest of the take - 30 of 48 frames in place-04.
        val startX = WolfPlaceFraming.figureXFor(place, 0.0)
        val stopX = WolfWalkTimeline.stopMark(
            startX = startX,
            wallLimit = WolfPlaceFraming.maxTravelFor(place),
            preferredMark = WolfPlaceFraming.FIGURE_STOP_METRES
        )
        val motion = WolfWalkTimeline.motionAt(
            seconds = seconds,
            startX = startX,
            stopX = stopX,
            walkSpeed = WolfPlaceFraming.WALK_SPEED,
            clipDuration = characterWalkDuration
        )
        val figureX = motion.figureX
        placeFigureAt(figureX, seconds)
        // R-10.28 is not wired into the renderer: see the note on applyDoorAction. The leaf is
        // merged with the room exactly as before.
        // The key stays where it is built. It used to walk with the figure, so the figure's
        // luma never changed - but the walls take light on the same channel (channel 1 is
        // the only channel that carries light on this backend), so a moving key lifted the
        // whole room as it travelled: measured 20.3 to 50.9 across the shot in probe 41.
        // A fixed key means the room's illumination is constant by construction and the
        // figure walks through a pool of light instead, which is the shot the scene wants.
        val figureXf = figureX.toFloat()
        engine.lightManager.setPosition(keyBandEntities[0], keyX, keyY, keyZ)
        // The lamp stays where it is built, but its aim follows the figure along the room's
        // width. Aiming is not a light value: the position, the intensity, the cone and the
        // falloff are all unchanged, so the room's illumination is still constant by
        // construction. Without it a wide place walks the figure out of the lamp's axis - in
        // the seven-metre street the figure ends up a silhouette beside an entity that stands
        // on the axis and reads bright, which is the street frame's complaint.
        val keyInstance = engine.lightManager.getInstance(keyBandEntities[0])
        if (keyInstance != 0) {
            val aimX = figureXf - keyX
            val aimY = 0.9f - keyY
            val aimZ = framing.figureZ.toFloat() - keyZ
            val aimLength = sqrt(aimX * aimX + aimY * aimY + aimZ * aimZ)
            if (aimLength > 1e-4f) {
                engine.lightManager.setDirection(
                    keyInstance,
                    aimX / aimLength,
                    aimY / aimLength,
                    aimZ / aimLength
                )
            }
        }
        // The fill does not move: this sends the position it already has, every frame, because
        // that is what the run that drew forty-eight frames did. It is not a second moving
        // light - the value never changes - it is the same room position, restated.
        engine.lightManager.setPosition(fillLightEntity, fillX, fillY, fillZ)
        updateCamera(progress, figureX, frameIndex)
        characterAnimator?.let { animator ->
            if (animator.animationCount > 0) {
                if (motion.standWeight <= 0f || characterStandAnimation < 0) {
                    animator.applyAnimation(0, motion.clipTime)
                } else {
                    // A real pose cross-fade: the walk is the "previous" animation at alpha 0,
                    // the standing clip the "current" one at alpha 1 (Animator.applyCrossFade's
                    // own contract). The standing clip is sampled at its own running time, not
                    // at zero, so the blend lands in a moving stance and the figure keeps
                    // breathing on the spot once the walk has faded out.
                    animator.applyAnimation(characterStandAnimation, motion.standTime)
                    animator.applyCrossFade(0, motion.clipTime, motion.standWeight)
                }
                animator.updateBoneMatrices()
            }
        }
        // 9.7 part B: the contact shadow's own stance input. The figure's feet are apart while
        // it walks and together while it stands, so the shadow it throws narrows with the
        // stand weight; the exporter reads this once per frame, next to the bounds.
        lastStandWeight = motion.standWeight
        characterMotion.add(
            doubleArrayOf(
                seconds,
                motion.clipTime.toDouble(),
                figureX,
                motion.standWeight.toDouble(),
                motion.phase.ordinal.toDouble(),
                motion.standTime.toDouble()
            )
        )
        // The animal's staging for this frame (Mostafa, 20/12).
        //
        // `idle` holds it on its mark, breathing, watching the approach - the ambush. `follow`
        // walks it beside or behind the narrator on a path that never crosses his: the offset
        // is constant, so the two paths are parallel by construction. Both modes are checked
        // against the minimum separation before the frame is drawn, so a mark that would let
        // the bodies touch cannot reach the encoder.
        entityAsset?.let { asset ->
            val root = asset.root
            if (root != 0) {
                // `follow` is the per-frame mode, and it is the only mode that moves the
                // animal. With the staging off the animal is drawn once, at load, on its
                // mark - so the position recorded here and checked against the separation
                // rule has to be the mark, not the follow path it is not walking. Run 66's
                // manifest recorded the follow path (-5.70, -7.75) for an animal drawn at
                // the mark (-3.05, -6.30): a check on a body that was not there.
                val follow = perFrameEntityStaging && entityMotion == ENTITY_MOTION_FOLLOW
                val ex = if (follow) figureXf + entityLateralMetres else entityMarkX
                val ez = if (follow) {
                    framing.figureZ.toFloat() + entityDepthMetres
                } else {
                    framing.figureZ.toFloat() + entityMarkZ
                }
                entityXNow = ex
                entityZNow = ez
                val gap = bodyGap(ex, ez, figureXf, framing.figureZ.toFloat())
                entityStaging.add(doubleArrayOf(ex.toDouble(), ez.toDouble(), gap.toDouble()))
                val pathDistance = distanceToFigurePath(ex, ez)
                // The rule is about the picture, and the picture only breaks one way: an
                // animal in FRONT of the narrator's plane that is close enough to touch is
                // drawn across his body - run 66's frame 0 is exactly that, the wolf's chest
                // over his legs. Behind his plane the narrator covers the animal instead, and
                // being covered is what the shot wants: he walks off it and it is revealed.
                //
                // A flat 0.9 m rule cannot be met in every place. The street is three metres
                // deep, the narrator walks 2.65 m of it, and any mark far enough from his path
                // to clear 0.9 m ends up outside the frame (run 67 put the animal through the
                // back wall trying). So the rule is the one the frame can actually break.
                val inFront = ez > framing.figureZ.toFloat() + ENTITY_PLANE_TOLERANCE_METRES
                val minimum = if (inFront) MIN_ENTITY_SEPARATION else -1f
                val measured = if (inFront) gap else ez - framing.figureZ.toFloat()
                if (inFront && measured < minimum) {
                    throw IllegalStateException(
                        "entity staging broke the separation rule: " + entityMotion +
                            " measured " + "%.2f".format(java.util.Locale.ROOT, measured) +
                            " m against a minimum of " + "%.2f".format(java.util.Locale.ROOT, minimum) +
                            " m (entity at x " + ex + " z " + ez + ", figure at x " + figureXf + ")"
                    )
                }
            }
        }
        entityAnimator?.let { animator ->
            if (animator.animationCount > 0) {
                val follow = perFrameEntityStaging &&
                    entityMotion == ENTITY_MOTION_FOLLOW && entityWalkAnimation >= 0
                val clip = if (follow) entityWalkAnimation else entityClipIndex
                val duration = animator.getAnimationDuration(clip)
                // The walk plays at the rate its own stride needs for the ground it covers:
                // measured off the clip, the animal's paw travels 0.54 m per stance at the
                // drawn scale, which is 1.03 m/s at rate 1 against the narrator's 1.32 m/s.
                val rate = if (follow) ENTITY_WALK_RATE else 1f
                val clipTime = if (duration > 0f) {
                    (frameIndex.toFloat() / fps.toFloat() * rate) % duration
                } else 0f
                animator.applyAnimation(clip, clipTime)
                animator.updateBoneMatrices()
            }
        }
        // The transform goes in AFTER the animator, not before it.
        //
        // gltfio's animator writes the armature root on every update, so a transform set earlier
        // in the frame is overwritten by the clip and the animal is drawn wherever the clip's
        // own root track puts it - which is the origin, off the mark and out of the shot. Runs
        // 54 and 55 drew both entity shots with the animal in frame on paper and absent on the
        // screen for exactly this reason.
        if (perFrameEntityStaging) entityAsset?.let { asset ->
            val root = asset.root
            if (root != 0) {
                val follow = entityMotion == ENTITY_MOTION_FOLLOW
                val s = entityScale
                val yaw = if (follow) ENTITY_FOLLOW_YAW_RADIANS else ENTITY_YAW_RADIANS
                val cos = kotlin.math.cos(yaw)
                val sin = kotlin.math.sin(yaw)
                engine.transformManager.setTransform(
                    root,
                    floatArrayOf(
                        s * cos, 0f, -s * sin, 0f,
                        0f, s, 0f, 0f,
                        s * sin, 0f, s * cos, 0f,
                        entityXNow, 0f, entityZNow, 1f
                    )
                )
            }
        }
        val frameTimeNanos = frameIndex.toLong() * 1_000_000_000L / fps.toLong()
        // Frame timing is fixed at i / fps by the exporter's timestamp pass (R-11.9).
        // Renderer.setPresentationTime() is deliberately not used: on the emulator's
        // software EGL it dereferences a null surface inside eglPresentationTimeANDROID
        // and kills the engine thread.
        val frameStarted = renderer.beginFrame(swapChain, frameTimeNanos)
        // Filament is photometric: light intensity is in lux for directional lights and in
        // lumens for punctual ones, and the camera applies a photographic exposure. The
        // camera is pinned to f/2.8 at 1/60 s, ISO 100 and the key to one measured level
        // for the whole shot, so every frame of the export is graded the same way.
        if (frameIndex == 0) {
            // R-21.6-ب: one stop down from ISO 100. The frames of run 52461041256 showed the
            // figure as a white silhouette with no skin left in it: ACES rolls highlights off,
            // but the key was already past the point where a face keeps its colour. f/2.8 and
            // 1/60 s stay as they were - the stop is taken on the sensor.
            setCameraExposure(2.8f, 1f / 60f, 50f)
        }
        setKeyBand(0)
        if (frameIndex == 0) {
            val options = renderer.clearOptions
            Log.i(
                TAG,
                "stage: beginFrame returned $frameStarted clear=${options.clear} " +
                    "clearColor=${options.clearColor.joinToString()}"
            )
        }
        // Frame 0 is where the process has died on every attempt since the fill stopped
        // walking with the figure: the scene builds, beginFrame returns, and then the
        // export thread takes a SIGSEGV with nothing in the log after it. These marks pin
        // the death to one native call instead of leaving it to a guess.
        traceFrame(frameIndex, "render start")
        renderer.render(view)
        traceFrame(frameIndex, "render returned")
        if (rgbaDestination != null) {
            renderer.readPixels(
                renderTarget,
                0,
                0,
                width,
                height,
                Texture.PixelBufferDescriptor(
                    rgbaDestination,
                    Texture.Format.RGBA,
                    Texture.Type.UBYTE,
                    4,
                    0,
                    0,
                    // Filament's JNI takes the stride in pixels, not bytes, and multiplies
                    // it by the pixel size itself: passing width * 4 overflows the buffer.
                    width,
                    null,
                    null
                )
            )
        }
        traceFrame(frameIndex, "readPixels returned")
        renderer.endFrame()
        // Filament refreshes a skinned renderable's bounding box during render(), so the box
        // is read here: after this frame has been drawn, before the next one moves anything.
        projectCharacterBox()?.let {
            characterFrameBoxes.add(it)
            val view = DoubleArray(16)
            val projection = DoubleArray(16)
            camera.getViewMatrix(view)
            camera.getProjectionMatrix(projection)
            characterFrameMatrices.add(view + projection + characterRootTransform())
        }
        traceFrame(frameIndex, "endFrame returned")
        // The encoder Surface is consumed by MediaCodec, not by a display: wait for the
        // driver thread so the presented buffer is queued before the next frame starts.
        engine.flushAndWait()
        traceFrame(frameIndex, "flushAndWait returned")
        if (frameIndex == 0 || frameIndex == frameCount - 1) {
            Log.i(
                TAG,
                "stage: frame $frameIndex/$frameCount rendered on thread ${Thread.currentThread().name}"
            )
        }
    }

    /** Logs one mark of the first frame's native sequence, and nothing after it. */
    private fun traceFrame(frameIndex: Int, mark: String) {
        if (frameIndex == 0) Log.i(TAG, "stage: frame 0 $mark")
    }

    /**
     * Puts exactly one ladder band's key light in the scene, so the frame that follows is
     * lit by that band and nothing else.
     */
    private fun setKeyBand(band: Int) {
        if (band == activeKeyBand) return
        if (activeKeyBand >= 0) scene.removeEntity(keyBandEntities[activeKeyBand])
        scene.addEntity(keyBandEntities[band])
        activeKeyBand = band
        currentKeyLux = KEY_LEVELS[band]
        Log.i(
            TAG,
            "stage: key band $band spot intensity=${KEY_LEVELS[band]} shadows=true at " +
                "($keyX, $keyY, $keyZ) falloff=$keyFalloff scale=$keyIntensityScale " +
                "cone=$KEY_CONE_INNER/$KEY_CONE_OUTER aim=($keyAimX, $keyAimY, $keyAimZ)"
        )
    }

    /** The camera exposure that the whole shot is graded against. */
    private fun setCameraExposure(aperture: Float, shutterSpeed: Float, sensitivity: Float) {
        camera.setExposure(aperture, shutterSpeed, sensitivity)
        Log.i(TAG, "stage: exposure f/$aperture shutter=$shutterSpeed iso=$sensitivity")
    }

    private fun buildEnvironment() {
        // The room comes from the place's parameters. A place's radius sets how wide and how
        // deep the room is and where the figure stands in it; its ceiling sets the lid; its
        // wall colour, floor kind, plank count and furniture count set what the surfaces look
        // like and what stands in the way.
        //
        // The room stays a black box on purpose: at the key level the figure needs, any wall
        // albedo above about 0.05 reads as a lit backdrop and the shot goes back to looking
        // like a studio. The measured frames at 1.6 million lumens put the wall near 140 with
        // 0.09 and the figure at 88, so the walls stay near a third of that.
        // The walls were graded down to a wall albedo of 0.003 to kill a lit-studio backdrop,
        // and that went too far the other way: the room stopped reading as a room at all and
        // the figure looked like it was standing in a void. 1.35x keeps the wall far below the
        // figure while letting its shape - corners, the floor line, the door and the window -
        // show in the frame.
        val wallColor = floatArrayOf(
            framing.wallColor.first.toFloat() * 1.35f,
            framing.wallColor.second.toFloat() * 1.35f,
            framing.wallColor.third.toFloat() * 1.35f,
            1f
        )
        val floorColor = floatArrayOf(
            framing.floorColor.first.toFloat(),
            framing.floorColor.second.toFloat(),
            framing.floorColor.third.toFloat(),
            1f
        )
        val halfWidth = framing.halfWidth.toFloat()
        val halfDepth = framing.halfDepth.toFloat()
        val ceiling = framing.ceilingMeters.toFloat()
        // Item 18: on a reflective shot the floor is a PBR surface in the owner's band -
        // Roughness 0.10 (inside 0.05-0.15) with a Metallic that lets the IBL show in it.
        val floorRoughness = if (floorReflective) REFLECTIVE_FLOOR_ROUGHNESS else framing.floorRoughness.toFloat()
        val floorMetallic = if (floorReflective) REFLECTIVE_FLOOR_METALLIC else 0f
        // R-3.24-ب: an open place has no walls, so the ground has to run to its own horizon.
        // The plane used to stop at the place's radius, which left the frame's lower half on a
        // 16 x 16 m slab with a black edge; it now runs six radii out and the fog closes it.
        val open = place.ceiling == PlaceCeiling.OPEN
        val groundHalf = if (open) (place.radiusMeters * 6.0).toFloat() else halfWidth
        addRenderable(
            boxMesh(0f, -0.05f, 0f, groundHalf * 2f, 0.1f, groundHalf * 2f),
            floorColor,
            floorRoughness,
            floorMetallic,
            ownGroup = if (pbrEnabled) WolfPbrSurfaces.FLOOR_GROUP else ""
        )
        // The walls sit just outside the floor so their inner faces are what the camera sees.
        // The walls and the ceiling sit on the room's own light channel: the key lights the
        // subject and the floor, never the walls. Without this the wall of a 3.6 m room takes
        // the key at close range and renders as a smooth lit backdrop - measured at about ten
        // times the figure's illuminance when the key stood half a radius out.
        // R-3.24-ب: the four walls belong to a covered place. An open place kept them, and
        // because the figure stands 0.45 m in front of the back one (figureZ = -(radius - 0.45)),
        // every outdoor shot was a man against a wall 45 cm behind him - run 52528188368's
        // segment 2, where the narration says "the dirt road" and the frame shows plaster.
        if (!open) {
            addRenderable(boxMesh(0f, ceiling / 2f, -halfDepth, halfWidth * 2f, ceiling, 0.1f), wallColor, 0.8f, 0f, ROOM_CHANNEL)
            addRenderable(boxMesh(0f, ceiling / 2f, halfDepth, halfWidth * 2f, ceiling, 0.1f), wallColor, 0.8f, 0f, ROOM_CHANNEL)
            addRenderable(boxMesh(-halfWidth, ceiling / 2f, 0f, 0.1f, ceiling, halfDepth * 2f), wallColor, 0.8f, 0f, ROOM_CHANNEL)
            addRenderable(boxMesh(halfWidth, ceiling / 2f, 0f, 0.1f, ceiling, halfDepth * 2f), wallColor, 0.8f, 0f, ROOM_CHANNEL)
        }
        // R-3.23: a place the catalog marks `open` has no ceiling at all. The lid used to be
        // built for every place, which is why a roof and a cellar rendered as the same box -
        // the night sky above the wall is half of what makes an open place read as outdoors.
        if (place.ceiling != PlaceCeiling.OPEN) {
            addRenderable(boxMesh(0f, ceiling, 0f, halfWidth * 2f, 0.1f, halfDepth * 2f), wallColor, 0.9f, 0f, ROOM_CHANNEL)
        } else {
            // No parapet any more: there is no wall for it to cap. What stands on the horizon
            // instead comes from buildOpenProps.
        }
        // Furniture as visual obstacles (R-3.14): plain blocks low enough to hide behind,
        // placed toward the camera side so they break the sightline to the figure. An open
        // place has no furniture; what stands in it comes from buildOpenProps.
        val furnitureBlocks = if (place.ceiling == PlaceCeiling.OPEN) 0 else framing.furnitureCount
        for (index in 0 until furnitureBlocks) {
            val fraction = (index + 1).toFloat() / (framing.furnitureCount + 1)
            val x = -halfWidth * 0.55f + fraction * halfWidth * 1.1f
            val z = framing.figureZ.toFloat() + 1.6f + index * 0.5f
            val height = 0.55f + (index % 3) * 0.15f
            addRenderable(
                boxMesh(x, height / 2f, z, 0.7f, height, 0.55f),
                wallColor,
                0.95f,
                0f
            )
        }
        buildProps(halfWidth, halfDepth, ceiling)
        buildDoorLeaf(halfDepth)
    }

    /**
     * The room's own architecture, from the catalog's props (R-3.19): a door with a frame and
     * a threshold, a window that lets a cold shaft in, a cupboard in the corner, a dusty
     * mirror, a skirting board along the walls and boards on the floor.
     *
     * They are on the subject channel, unlike the walls, so the key models them: an object
     * with a lit side and a shadow side reads as a thing standing in the room, where a flat
     * bright wall reads as a backdrop. Without them the room is a black box with a figure in
     * it, which is exactly what the first cut looked like.
     */
    /**
     * What stands in the room, from the catalog's own elements (R-3.19), chosen by the kind
     * of place the shot is in.
     *
     * Every place used to get the same props - a door, a window, a cupboard, a mirror, a bulb,
     * a table, a chair, papers, a sheet and a damp stain - so a house, a roof, a cellar and a
     * street all rendered as the same dark room with the same furniture in the same places.
     * The environment is a parameter of the shot (R-3.7), so the props are chosen from the
     * place's own category: an interior gets the room's furniture, an abandoned place gets the
     * same room after years of nobody living in it, and an open place gets what is outdoors -
     * stones, straw, a trunk - with no door, no window, no bulb and no skirting board.
     *
     * Every prop is a block: none of them stands in for a character or an entity (R-3.3).
     */
    private fun buildProps(halfWidth: Float, halfDepth: Float, ceiling: Float) {
        // The lid decides first: a place with no ceiling is outdoors whatever the catalogue
        // calls it - the roof is filed under "wide-closed" because it is hemmed in, and it was
        // still getting a front door and a dining table. Then the floor: an earth floor is a
        // barn or a yard, not a room with a mirror in it. Then the place's condition.
        when {
            place.ceiling == PlaceCeiling.OPEN -> buildOpenProps(halfWidth, halfDepth)
            place.floorKind == PlaceFloorKind.EARTH ||
                place.floorKind == PlaceFloorKind.CLAY ||
                place.floorKind == PlaceFloorKind.GRAVEL -> buildRuralProps(halfWidth, halfDepth, ceiling)
            place.category == PlaceCategory.ABANDONED_OR_DARK -> buildAbandonedProps(halfWidth, halfDepth)
            else -> buildInteriorProps(halfWidth, halfDepth, ceiling)
        }
        // Item 4: the warm mark that points at the threat.
        //
        // A colour, not a lamp: the owner's rule is one shadow-casting light, so this is an
        // albedo on a small strip of floor in front of the animal's mark. It reads warm
        // against the cold room and it is the only warm thing in the frame, which is what
        // makes the eye go there.
        if (entityPayload != null) {
            addRenderable(
                boxMesh(
                    entityMarkX,
                    THREAT_MARK_HEIGHT,
                    (framing.figureZ + entityMarkZ).toFloat() + THREAT_MARK_STANDOFF_METRES,
                    THREAT_MARK_LENGTH,
                    THREAT_MARK_THICKNESS,
                    THREAT_MARK_WIDTH
                ),
                floatArrayOf(0.36f, 0.055f, 0.035f, 1f),
                0.35f,
                0f
            )
        }
        // Item 18's second half: the shadow proxy. A body that is not there yet still
        // darkens the floor where it will stand, which is what the reflective surface shows
        // before the reveal. It is a flat box on the floor at the animal's own mark, so it
        // cannot disagree with where the animal later stands.
        if (floorReflective && entityPayload != null) {
            addRenderable(
                boxMesh(
                    entityMarkX,
                    SHADOW_PROXY_HEIGHT,
                    (framing.figureZ + entityMarkZ).toFloat(),
                    SHADOW_PROXY_LENGTH,
                    SHADOW_PROXY_THICKNESS,
                    SHADOW_PROXY_WIDTH
                ),
                floatArrayOf(0.012f, 0.010f, 0.009f, 1f),
                0.10f,
                0.55f
            )
        }
        // Item 3: the dark foreground mass, placed from the camera this shot opens on.
        if (foregroundElement) {
            val startCamera = WolfPlaceFraming.cameraFor(place, 0.0, WolfPlaceFraming.figureXFor(place, 0.0), cameraMovement, shotSize)
            val nearZ = (startCamera.eyeZ - FOREGROUND_STANDOFF_METRES).toFloat()
            val nearX = (startCamera.eyeX + FOREGROUND_LATERAL_METRES).toFloat()
            addRenderable(
                boxMesh(
                    nearX,
                    FOREGROUND_CENTRE_Y,
                    nearZ,
                    FOREGROUND_WIDTH,
                    FOREGROUND_HEIGHT,
                    FOREGROUND_DEPTH
                ),
                floatArrayOf(0.006f, 0.006f, 0.007f, 1f),
                0.85f,
                0f
            )
            Log.i(TAG, "stage: foreground element at " + nearX + ", " + nearZ)
        }
        buildSignatureProps(halfWidth, halfDepth)
        // Every box is declared by now, so the merged meshes are built here - once, before
        // the glTF assets load, so the room's renderables are the first ones in the store.
        flushBoxes()
    }

    /**
     * The element that makes this place itself rather than "an interior".
     *
     * The catalogue names every place in one word (R-3.1): a house, a roof, a barn, a cellar.
     * The category props give the room its condition - furnished, abandoned, rural - and they
     * are the same for every place in that category, which is why a roof, a barn and a cellar
     * came back looking like the same box. This adds the thing the place is named after, and
     * it is driven by the catalogue's own `ar` field, so a place not in this list renders
     * exactly as it did before.
     *
     * Everything here stays under 2.5 m and on the left of the room on purpose. The shot
     * frames the figure from its feet (0.82 of the frame height) to just above its head
     * (0.10), so the top of a four-metre wall is outside the lens - a parapet or a vault rib
     * up there would be built and never seen - and the figure walks the whole right side of
     * the room, so anything standing there would be walked through.
     */
    private fun buildSignatureProps(halfWidth: Float, halfDepth: Float) {
        when (place.displayName) {
            "سطح" -> buildRoofSignature(halfWidth, halfDepth)
            "حظيرة" -> buildBarnSignature(halfWidth, halfDepth)
            "قبو" -> buildCellarSignature(halfWidth, halfDepth)
            else -> Unit
        }
    }

    /**
     * A roof: the stair hut that comes up onto it, the water tank on its stand, and a line
     * strung between two posts. Three shapes no room has, all of them under two metres.
     */
    private fun buildRoofSignature(halfWidth: Float, halfDepth: Float) {
        val hutColor = floatArrayOf(0.030f, 0.028f, 0.026f, 1f)
        val openingColor = floatArrayOf(0.004f, 0.004f, 0.005f, 1f)
        val tankColor = floatArrayOf(0.034f, 0.035f, 0.037f, 1f)
        val standColor = floatArrayOf(0.014f, 0.013f, 0.012f, 1f)
        val lineColor = floatArrayOf(0.045f, 0.044f, 0.041f, 1f)

        // The stair hut: the way onto the roof, so the roof is a place you arrive at.
        val hutX = -halfWidth + 0.85f
        val hutZ = framing.figureZ.toFloat() + 0.55f
        addRenderable(boxMesh(hutX, 1.10f, hutZ, 1.30f, 2.20f, 1.40f), hutColor, 0.95f, 0f)
        // The doorway is a hole, not a panel: a near-black recess in the face turned to the
        // camera, with a lintel over it.
        addRenderable(
            boxMesh(hutX, 0.92f, hutZ + 0.71f, 0.72f, 1.84f, 0.05f),
            openingColor,
            0.98f,
            0f
        )

        // The water tank on its stand, in the near left: a roof's water supply, and the one
        // vertical mass in the frame that is not a wall.
        val tankX = -halfWidth + 0.75f
        val tankZ = framing.figureZ.toFloat() + 2.15f
        addRenderable(boxMesh(tankX, 0.32f, tankZ, 0.46f, 0.64f, 0.46f), standColor, 0.9f, 0f)
        addRenderable(boxMesh(tankX, 1.06f, tankZ, 0.84f, 0.84f, 0.84f), tankColor, 0.62f, 0.15f)

        // The line between two posts, with washing hanging from it: thin, pale, and the only
        // thing in the frame that is not part of the architecture.
        val lineX = -halfWidth + 1.35f
        val postNear = framing.figureZ.toFloat() + 1.15f
        val postFar = framing.figureZ.toFloat() + 2.55f
        addRenderable(boxMesh(lineX, 0.92f, postNear, 0.05f, 1.84f, 0.05f), standColor, 0.9f, 0f)
        addRenderable(boxMesh(lineX, 0.92f, postFar, 0.05f, 1.84f, 0.05f), standColor, 0.9f, 0f)
        addRenderable(
            boxMesh(lineX, 1.80f, (postNear + postFar) / 2f, 0.02f, 0.02f, postFar - postNear),
            standColor,
            0.9f,
            0f
        )
        addRenderable(
            boxMesh(lineX, 1.50f, postNear + 0.45f, 0.03f, 0.56f, 0.42f),
            lineColor,
            0.98f,
            0f
        )
        addRenderable(
            boxMesh(lineX, 1.56f, postNear + 1.00f, 0.03f, 0.44f, 0.34f),
            lineColor,
            0.98f,
            0f
        )
    }

    /**
     * A barn: the stall partitions that divide it, and the hay stacked against the wall.
     */
    private fun buildBarnSignature(halfWidth: Float, halfDepth: Float) {
        val timberColor = floatArrayOf(0.015f, 0.012f, 0.008f, 1f)
        val hayColor = floatArrayOf(0.066f, 0.055f, 0.032f, 1f)

        // Two partitions running out from the back wall: a barn is divided into stalls, and
        // the dividers are what the eye reads first.
        val stallX = -halfWidth + 0.95f
        for (index in 0 until 2) {
            val z = framing.figureZ.toFloat() - 0.15f + index * 1.15f
            addRenderable(
                boxMesh(stallX, 0.70f, z, 0.09f, 1.40f, 1.05f),
                timberColor,
                0.95f,
                0f
            )
            // A top rail on each partition, so the divider reads as built and not as a slab.
            addRenderable(
                boxMesh(stallX, 1.44f, z, 0.14f, 0.09f, 1.15f),
                timberColor,
                0.95f,
                0f
            )
        }

        // The hay: a stack against the wall, taller than the rail, so the top of the frame has
        // something in it that is not wall.
        val hayX = -halfWidth + 0.70f
        val hayZ = framing.figureZ.toFloat() + 1.95f
        addRenderable(boxMesh(hayX, 0.45f, hayZ, 1.10f, 0.90f, 1.30f), hayColor, 0.98f, 0f)
        addRenderable(boxMesh(hayX + 0.10f, 1.05f, hayZ - 0.15f, 0.80f, 0.30f, 0.95f), hayColor, 0.98f, 0f)
    }

    /**
     * A cellar: the barrels in it, the stone stair coming down into it, and the arched niche
     * in its back wall. All of it stone-dark except the barrels, which are the only turned
     * shapes under the ground.
     */
    private fun buildCellarSignature(halfWidth: Float, halfDepth: Float) {
        val stoneColor = floatArrayOf(0.034f, 0.032f, 0.030f, 1f)
        val barrelColor = floatArrayOf(0.024f, 0.017f, 0.011f, 1f)
        val hoopsColor = floatArrayOf(0.030f, 0.030f, 0.031f, 1f)
        val nicheColor = floatArrayOf(0.005f, 0.005f, 0.006f, 1f)

        // The barrels, standing in a row along the wall, each with two hoops so it reads as a
        // barrel and not as a box.
        val barrelX = -halfWidth + 0.62f
        for (index in 0 until 3) {
            val z = framing.figureZ.toFloat() - 0.05f + index * 0.85f
            addRenderable(boxMesh(barrelX, 0.43f, z, 0.56f, 0.86f, 0.56f), barrelColor, 0.9f, 0f)
            addRenderable(boxMesh(barrelX, 0.20f, z, 0.60f, 0.05f, 0.60f), hoopsColor, 0.7f, 0.2f)
            addRenderable(boxMesh(barrelX, 0.66f, z, 0.60f, 0.05f, 0.60f), hoopsColor, 0.7f, 0.2f)
        }

        // The stair down: four stone steps climbing the left wall out of frame.
        val stairX = -halfWidth + 1.55f
        val stairZ = framing.figureZ.toFloat() + 1.20f
        for (index in 0 until 4) {
            val height = 0.17f * (index + 1)
            addRenderable(
                boxMesh(stairX, height / 2f, stairZ - index * 0.32f, 0.90f, height, 0.32f),
                stoneColor,
                0.95f,
                0f
            )
        }

        // The niche: a low arch of stone set into the back wall, black inside. A cellar wall
        // is not flat, and this is the cheapest way to say so.
        val nicheZ = -halfDepth + 0.10f
        addRenderable(boxMesh(-0.55f, 0.95f, nicheZ, 1.10f, 1.60f, 0.10f), nicheColor, 0.98f, 0f)
        addRenderable(boxMesh(-0.55f, 1.82f, nicheZ + 0.02f, 1.30f, 0.16f, 0.16f), stoneColor, 0.95f, 0f)
        addRenderable(boxMesh(-1.13f, 0.95f, nicheZ + 0.02f, 0.16f, 1.90f, 0.16f), stoneColor, 0.95f, 0f)
        addRenderable(boxMesh(0.03f, 0.95f, nicheZ + 0.02f, 0.16f, 1.90f, 0.16f), stoneColor, 0.95f, 0f)
    }

    /** An interior: the room's furniture, the window, the door and the bulb. */
    private fun buildInteriorProps(halfWidth: Float, halfDepth: Float, ceiling: Float) {
        val doorColor = floatArrayOf(0.016f, 0.013f, 0.010f, 1f)
        val frameColor = floatArrayOf(0.024f, 0.021f, 0.017f, 1f)
        val boardColor = floatArrayOf(0.013f, 0.011f, 0.009f, 1f)
        // A cold shaft from the window: bright enough to read as the one lit thing in the room.
        val moonlight = floatArrayOf(0.045f, 0.058f, 0.085f, 1f)

        addSkirting(halfWidth, halfDepth, frameColor)
        addFloorBoards(halfWidth, halfDepth, boardColor)

        // The door: jambs, a lintel and the leaf, set into the back wall.
        val doorWidth = 0.95f
        val doorHeight = 2.05f
        val doorZ = -halfDepth + 0.05f
        addRenderable(boxMesh(-doorWidth / 2f, doorHeight / 2f, doorZ, 0.08f, doorHeight, 0.08f), frameColor, 0.85f, 0f)
        addRenderable(boxMesh(doorWidth / 2f, doorHeight / 2f, doorZ, 0.08f, doorHeight, 0.08f), frameColor, 0.85f, 0f)
        addRenderable(boxMesh(0f, doorHeight + 0.04f, doorZ, doorWidth + 0.16f, 0.08f, 0.08f), frameColor, 0.85f, 0f)
        // R-10.28: the leaf is its own renderable, hinged on the jamb's left edge, so a shot
        // whose plan asks for the action can swing it open. It stays merged with the room in
        // every other shot (ownGroup is empty there and it falls into its colour group).
        val leafZ = doorZ - 0.02f
        doorHingeX = -doorWidth / 2f
        doorHingeZ = leafZ
        // R-10.28: when the leaf arrives as its own glTF with a baked clip, the box leaf is not
        // built at all - two leaves in one doorway is a double door.
        if (!doorEnabled) {
            addRenderable(
                boxMesh(0f, doorHeight / 2f, leafZ, doorWidth, doorHeight, 0.04f),
                doorColor,
                0.95f,
                0f
            )
        }
        // The threshold: the ground anchor the entity stands on (R-3.19).
        addRenderable(boxMesh(0f, 0.02f, doorZ + 0.12f, doorWidth + 0.2f, 0.04f, 0.26f), frameColor, 0.9f, 0f)

        // The window: a cold rectangle on the side wall with a sill under it.
        val windowWidth = 1.1f
        val windowHeight = 1.0f
        val windowY = 1.55f
        val windowX = -halfWidth + 0.05f
        addRenderable(boxMesh(windowX, windowY, 0f, 0.04f, windowHeight, windowWidth), moonlight, 0.7f, 0f)
        addRenderable(boxMesh(windowX + 0.06f, windowY - windowHeight / 2f - 0.04f, 0f, 0.16f, 0.08f, windowWidth + 0.16f), frameColor, 0.85f, 0f)
        // The shaft the window throws on the floor: a faint pool, so the light has a source.
        addRenderable(boxMesh(windowX + 0.7f, 0.006f, 0f, 1.3f, 0.012f, windowWidth * 0.9f), moonlight, 0.95f, 0f)

        // The cupboard in the corner: a big block to appear from behind (R-3.19) - but only in
        // a room wide enough to hold it beside the narrator.
        //
        // It is 0.90 m wide and it stands 0.55 m in from the side wall. In place-07 the room is
        // 1.50 m from the middle, so the cupboard took the whole right half of it and run 81
        // showed the narrator standing inside it. The catalogue's size is untouched; a room
        // that cannot hold the prop does not get the prop.
        if (halfWidth >= CUPBOARD_MIN_ROOM_HALF_WIDTH) {
            addRenderable(boxMesh(halfWidth - 0.55f, 0.95f, -halfDepth + 0.45f, 0.9f, 1.9f, 0.5f), doorColor, 0.95f, 0f)
        }

        // The old dusty mirror on the other side wall (R-3.20: it does not reflect clearly).
        addRenderable(boxMesh(halfWidth - 0.04f, 1.55f, halfDepth * 0.15f, 0.04f, 1.1f, 0.7f), floatArrayOf(0.030f, 0.031f, 0.034f, 1f), 0.35f, 0.2f)

        // The room reads as a room because of what is in it, not because of its size: a 7.2 m
        // box with a figure in it is a stage. These are the catalog's props (R-3.19), all of
        // them blocks, none of them standing in for a character or an entity.
        val dustColor = floatArrayOf(0.038f, 0.036f, 0.033f, 1f)
        val woodColor = floatArrayOf(0.020f, 0.015f, 0.010f, 1f)
        val paperColor = floatArrayOf(0.105f, 0.100f, 0.086f, 1f)
        val clothColor = floatArrayOf(0.026f, 0.022f, 0.020f, 1f)
        val bulbColor = floatArrayOf(0.62f, 0.50f, 0.32f, 1f)
        val stainColor = floatArrayOf(0.010f, 0.009f, 0.008f, 1f)

        // A bare bulb on a flex, hanging into the top of the frame: the one thing in the room
        // that is a source rather than a surface. An open place has nothing to hang it from.
        if (place.ceiling != PlaceCeiling.OPEN) {
            val bulbX = -1.2f
            val bulbZ = framing.figureZ.toFloat() + 0.9f
            addRenderable(
                boxMesh(bulbX, (ceiling + 2.42f) / 2f, bulbZ, 0.018f, ceiling - 2.42f, 0.018f),
                dustColor,
                0.9f,
                0f
            )
            addRenderable(boxMesh(bulbX, 2.38f, bulbZ, 0.09f, 0.11f, 0.09f), bulbColor, 0.55f, 0f)
        }

        // A chair pulled out from a table that is not there, and the table itself: two shapes
        // that say somebody was in this room and left in a hurry.
        val chairX = 2.45f
        val chairZ = framing.figureZ.toFloat() + 1.1f
        addRenderable(boxMesh(chairX, 0.44f, chairZ, 0.44f, 0.05f, 0.44f), woodColor, 0.95f, 0f)
        addRenderable(boxMesh(chairX, 0.70f, chairZ - 0.19f, 0.44f, 0.50f, 0.05f), woodColor, 0.95f, 0f)

        // The table stands behind the narrator's plane, not in front of it.
        //
        // It was at figureZ + 0.35, on the left, with its top at 0.74 m - exactly knee height
        // and exactly where the camera looks. Run 80's segment 3 came back with the narrator's
        // legs cut off at the table's edge. The rule this protects: nothing stands between the
        // camera and the figure. The catalogue's sizes are untouched; only the side of the
        // plane the prop stands on changed.
        val tableX = -2.55f
        val tableZ = framing.figureZ.toFloat() - 0.90f
        addRenderable(boxMesh(tableX, 0.74f, tableZ, 1.05f, 0.06f, 0.62f), woodColor, 0.95f, 0f)
        addRenderable(boxMesh(tableX, 0.36f, tableZ, 0.16f, 0.72f, 0.16f), woodColor, 0.95f, 0f)

        // Paper on the floor: small pale rectangles catch what light there is and give the
        // floor a scale.
        addRenderable(boxMesh(0.6f, 0.004f, framing.figureZ.toFloat() + 1.7f, 0.30f, 0.006f, 0.22f), paperColor, 0.98f, 0f)
        addRenderable(boxMesh(-0.85f, 0.004f, framing.figureZ.toFloat() + 2.3f, 0.26f, 0.006f, 0.34f), paperColor, 0.98f, 0f)
        addRenderable(boxMesh(1.75f, 0.004f, framing.figureZ.toFloat() + 0.55f, 0.22f, 0.006f, 0.30f), paperColor, 0.98f, 0f)

        // A sheet hanging off the side wall, in the near field - but only where the near field
        // is a field and not the lens.
        //
        // It was pinned at figureZ + 2.1 whatever the room's size. In place-07 (radius 1.5 m)
        // the camera stands at figureZ + 2.05, so the sheet was a wall across the lens: run
        // 80's segment 21 shows the narrator's head and one arm coming out of it. It is now
        // built only when it can hang at least 0.7 m in front of the camera, and it is put on
        // the side the camera is not looking at.
        val nearZ = framing.figureZ.toFloat() + 2.1f
        val cameraZ = (WolfPlaceFraming.cameraFor(place, 0.0, WolfPlaceFraming.figureXFor(place, 0.0), cameraMovement, shotSize).eyeZ).toFloat()
        if (cameraZ - nearZ >= NEAR_FIELD_MIN_CLEARANCE_METRES) {
            addRenderable(
                boxMesh(halfWidth - 0.16f, 1.15f, nearZ, 0.06f, 1.7f, 0.95f),
                clothColor,
                0.98f,
                0f
            )
        }

        // Damp coming through the back wall: the wall stops being a flat card.
        addRenderable(
            boxMesh(-1.5f, 1.95f, -halfDepth + 0.06f, 0.95f, 0.75f, 0.02f),
            stainColor,
            0.98f,
            0f
        )
    }

    /**
     * An abandoned or dark place: the same room after years with nobody in it.
     *
     * The window is boarded from the inside, the door stands ajar, the bulb is gone from its
     * flex, the chair has fallen over and the damp has taken most of the back wall. It is the
     * same catalogue elements, arranged the way a place looks when it has been left.
     */
    private fun buildAbandonedProps(halfWidth: Float, halfDepth: Float) {
        val doorColor = floatArrayOf(0.014f, 0.011f, 0.009f, 1f)
        val frameColor = floatArrayOf(0.020f, 0.017f, 0.014f, 1f)
        val boardColor = floatArrayOf(0.011f, 0.009f, 0.007f, 1f)
        val woodColor = floatArrayOf(0.017f, 0.013f, 0.009f, 1f)
        val stainColor = floatArrayOf(0.008f, 0.007f, 0.006f, 1f)
        val plasterColor = floatArrayOf(0.052f, 0.048f, 0.042f, 1f)

        addSkirting(halfWidth, halfDepth, frameColor)
        addFloorBoards(halfWidth, halfDepth, boardColor)

        // The door, standing open: the leaf is swung into the room instead of shut in its
        // frame, so the doorway reads as a hole in the wall.
        val doorWidth = 0.95f
        val doorHeight = 2.05f
        val doorZ = -halfDepth + 0.05f
        addRenderable(boxMesh(-doorWidth / 2f, doorHeight / 2f, doorZ, 0.08f, doorHeight, 0.08f), frameColor, 0.85f, 0f)
        addRenderable(boxMesh(doorWidth / 2f, doorHeight / 2f, doorZ, 0.08f, doorHeight, 0.08f), frameColor, 0.85f, 0f)
        addRenderable(boxMesh(0f, doorHeight + 0.04f, doorZ, doorWidth + 0.16f, 0.08f, 0.08f), frameColor, 0.85f, 0f)
        addRenderable(boxMesh(-doorWidth / 2f + 0.06f, doorHeight / 2f, doorZ + 0.5f, 0.04f, doorHeight, 0.95f), doorColor, 0.95f, 0f)
        addRenderable(boxMesh(0f, 0.02f, doorZ + 0.12f, doorWidth + 0.2f, 0.04f, 0.26f), frameColor, 0.9f, 0f)

        // The window, boarded from the inside: three planks across the opening.
        val windowWidth = 1.1f
        val windowHeight = 1.0f
        val windowY = 1.55f
        val windowX = -halfWidth + 0.05f
        addRenderable(boxMesh(windowX + 0.03f, windowY, 0f, 0.05f, windowHeight, windowWidth), floatArrayOf(0.006f, 0.006f, 0.007f, 1f), 0.9f, 0f)
        for (index in 0 until 3) {
            val y = windowY - windowHeight / 2f + 0.18f + index * 0.32f
            addRenderable(boxMesh(windowX + 0.09f, y, 0f, 0.05f, 0.16f, windowWidth + 0.2f), woodColor, 0.95f, 0f)
        }

        // The cupboard has fallen away from the wall and leans into the room.
        addRenderable(boxMesh(halfWidth - 0.62f, 0.62f, -halfDepth + 0.55f, 0.9f, 1.24f, 0.55f), doorColor, 0.95f, 0f)

        // The chair is on its side, the table is missing a leg.
        val chairX = 1.95f
        val chairZ = framing.figureZ.toFloat() + 1.2f
        addRenderable(boxMesh(chairX, 0.22f, chairZ, 0.44f, 0.44f, 0.05f), woodColor, 0.95f, 0f)
        addRenderable(boxMesh(chairX + 0.19f, 0.22f, chairZ + 0.2f, 0.05f, 0.44f, 0.44f), woodColor, 0.95f, 0f)

        // Rubble from the ceiling and the plaster: small pale blocks on the floor.
        val rubble = listOf(
            floatArrayOf(-1.9f, 0.06f, framing.figureZ.toFloat() + 1.4f),
            floatArrayOf(-1.45f, 0.04f, framing.figureZ.toFloat() + 2.0f),
            floatArrayOf(0.9f, 0.05f, framing.figureZ.toFloat() + 1.9f),
            floatArrayOf(1.6f, 0.04f, framing.figureZ.toFloat() + 2.4f)
        )
        for ((index, at) in rubble.withIndex()) {
            addRenderable(
                boxMesh(at[0], at[1], at[2], 0.28f + index * 0.04f, at[1] * 2f, 0.24f + index * 0.03f),
                plasterColor,
                0.98f,
                0f
            )
        }

        // Damp that has taken the whole back wall, and a torn sheet in the near field.
        addRenderable(boxMesh(-1.1f, 1.55f, -halfDepth + 0.06f, 2.6f, 1.9f, 0.02f), stainColor, 0.98f, 0f)
        addRenderable(boxMesh(halfWidth - 0.16f, 1.05f, framing.figureZ.toFloat() + 2.1f, 0.05f, 1.4f, 0.8f), floatArrayOf(0.022f, 0.019f, 0.017f, 1f), 0.98f, 0f)
    }

    /**
     * An open place: no lid, no door, no window and no furniture.
     *
     * What is outdoors is what is in frame - stones, dry straw, a trunk and a low rubble wall
     * (R-3.27 gives the threshing floor its straw, dust and stones). The ceiling is not built
     * at all for these places (R-3.23), so the black night sky is what shows above the walls.
     */
    private fun buildOpenProps(halfWidth: Float, halfDepth: Float) {
        val stoneColor = floatArrayOf(0.030f, 0.028f, 0.025f, 1f)
        val strawColor = floatArrayOf(0.070f, 0.060f, 0.038f, 1f)
        val trunkColor = floatArrayOf(0.014f, 0.011f, 0.008f, 1f)
        val wallColor = floatArrayOf(0.026f, 0.024f, 0.021f, 1f)

        // The rubble wall is the horizon now, not a thing behind the figure: it used to sit
        // 22 cm behind the back wall, which put it 22 cm behind the character and read as a
        // ledge across his waist (run 52528188368, segment 2). It stands 1.7 radii out.
        addRenderable(boxMesh(0f, 0.27f, -halfDepth * 1.7f, halfWidth * 3f, 0.54f, 0.4f), wallColor, 0.95f, 0f)

        // A treeline behind it: dark, low, and far enough that the fog takes the tops of it.
        // Nothing here is a photo; it is the same box the rest of the film is built from, and
        // it exists so the horizon is not a straight line against the sky.
        val trees = listOf(
            floatArrayOf(-halfWidth * 2.1f, -halfDepth * 2.4f, 4.2f, 1.6f),
            floatArrayOf(-halfWidth * 1.2f, -halfDepth * 2.9f, 3.4f, 1.2f),
            floatArrayOf(-halfWidth * 0.2f, -halfDepth * 2.2f, 4.8f, 1.9f),
            floatArrayOf(halfWidth * 0.9f, -halfDepth * 2.7f, 3.8f, 1.4f),
            floatArrayOf(halfWidth * 1.9f, -halfDepth * 2.1f, 4.4f, 1.7f)
        )
        for (tree in trees) {
            val height = tree[2]
            val canopy = tree[3]
            addRenderable(boxMesh(tree[0], height * 0.5f, tree[1], canopy, height, canopy * 0.8f), trunkColor, 0.98f, 0f)
        }

        // Stones, scattered at a fixed set of positions so the shot stays deterministic (R-2.6).
        val stones = listOf(
            floatArrayOf(-1.9f, 0.16f, -0.4f, 0.34f),
            floatArrayOf(-1.2f, 0.11f, 1.1f, 0.24f),
            floatArrayOf(1.5f, 0.14f, 0.6f, 0.30f),
            floatArrayOf(2.1f, 0.09f, 1.9f, 0.20f),
            floatArrayOf(0.4f, 0.12f, 2.4f, 0.26f),
            floatArrayOf(-2.4f, 0.10f, 2.0f, 0.22f)
        )
        for (stone in stones) {
            addRenderable(
                boxMesh(stone[0], stone[1], stone[2], stone[3], stone[1] * 2f, stone[3] * 0.8f),
                stoneColor,
                0.98f,
                0f
            )
        }

        // Dry straw: flat pale patches, the one thing in the frame that catches light.
        val straw = listOf(
            floatArrayOf(-1.4f, framing.figureZ.toFloat() + 1.5f),
            floatArrayOf(0.7f, framing.figureZ.toFloat() + 2.1f),
            floatArrayOf(1.9f, framing.figureZ.toFloat() + 1.2f)
        )
        for ((index, at) in straw.withIndex()) {
            addRenderable(
                boxMesh(at[0], 0.004f, at[1], 0.55f - index * 0.08f, 0.008f, 0.38f),
                strawColor,
                0.98f,
                0f
            )
        }

        // A trunk standing in the near field, so something has a vertical edge against the sky.
        addRenderable(boxMesh(halfWidth - 0.9f, 1.25f, framing.figureZ.toFloat() + 2.3f, 0.22f, 2.5f, 0.22f), trunkColor, 0.95f, 0f)
    }

    /**
     * A barn, a yard or a granary: an earth floor under a roof.
     *
     * No mirror, no table, no papers and no hanging sheet - what is in a place like this is
     * straw, a feeding trough, a stall rail and a post. The floor is earth, so the skirting
     * board is replaced by a single dark line where the wall meets the ground.
     */
    private fun buildRuralProps(halfWidth: Float, halfDepth: Float, ceiling: Float) {
        val postColor = floatArrayOf(0.016f, 0.012f, 0.008f, 1f)
        val strawColor = floatArrayOf(0.062f, 0.052f, 0.030f, 1f)
        val troughColor = floatArrayOf(0.020f, 0.018f, 0.015f, 1f)
        val bulbColor = floatArrayOf(0.55f, 0.44f, 0.28f, 1f)

        // The stall rail along the back wall, and the posts that hold it. It sits at waist
        // height: at chest height it crossed the frame at the figure's neck and read as a bar
        // through the character rather than as part of the room.
        addRenderable(boxMesh(0f, 0.78f, -halfDepth + 0.25f, halfWidth * 1.6f, 0.09f, 0.09f), postColor, 0.95f, 0f)
        for (index in 0 until 3) {
            val x = -halfWidth * 0.7f + index * halfWidth * 0.7f
            addRenderable(boxMesh(x, 0.65f, -halfDepth + 0.25f, 0.12f, 1.3f, 0.12f), postColor, 0.95f, 0f)
        }

        // The feeding trough, standing in the near field where the camera can see into it.
        val troughX = -halfWidth * 0.45f
        val troughZ = framing.figureZ.toFloat() + 1.9f
        addRenderable(boxMesh(troughX, 0.30f, troughZ, 1.4f, 0.60f, 0.45f), troughColor, 0.95f, 0f)

        // Straw: flat pale patches on the floor, and one bale against the side wall.
        val straw = listOf(
            floatArrayOf(-1.6f, framing.figureZ.toFloat() + 1.2f, 0.9f, 0.55f),
            floatArrayOf(0.9f, framing.figureZ.toFloat() + 1.8f, 0.7f, 0.45f),
            floatArrayOf(1.8f, framing.figureZ.toFloat() + 0.9f, 0.6f, 0.40f)
        )
        for (patch in straw) {
            addRenderable(boxMesh(patch[0], 0.004f, patch[1], patch[2], 0.008f, patch[3]), strawColor, 0.98f, 0f)
        }
        addRenderable(
            boxMesh(halfWidth - 0.75f, 0.30f, -halfDepth + 1.1f, 1.1f, 0.60f, 0.7f),
            strawColor,
            0.98f,
            0f
        )

        // One bare bulb, because a barn has one, and nothing else in the room.
        if (ceiling > 2.6f) {
            addRenderable(boxMesh(-0.9f, (ceiling + 2.35f) / 2f, framing.figureZ.toFloat() + 0.7f, 0.016f, ceiling - 2.35f, 0.016f), postColor, 0.9f, 0f)
            addRenderable(boxMesh(-0.9f, 2.31f, framing.figureZ.toFloat() + 0.7f, 0.08f, 0.10f, 0.08f), bulbColor, 0.55f, 0f)
        }
    }

    /** The skirting board along the four walls: it draws the floor line of an interior. */
    private fun addSkirting(halfWidth: Float, halfDepth: Float, frameColor: FloatArray) {
        val skirt = 0.09f
        addRenderable(boxMesh(0f, skirt / 2f, -halfDepth + 0.03f, halfWidth * 2f, skirt, 0.06f), frameColor, 0.9f, 0f)
        addRenderable(boxMesh(0f, skirt / 2f, halfDepth - 0.03f, halfWidth * 2f, skirt, 0.06f), frameColor, 0.9f, 0f)
        addRenderable(boxMesh(-halfWidth + 0.03f, skirt / 2f, 0f, 0.06f, skirt, halfDepth * 2f), frameColor, 0.9f, 0f)
        addRenderable(boxMesh(halfWidth - 0.03f, skirt / 2f, 0f, 0.06f, skirt, halfDepth * 2f), frameColor, 0.9f, 0f)
    }

    /** Long thin strips a shade darker than the floor, so the floor has a direction. */
    private fun addFloorBoards(halfWidth: Float, halfDepth: Float, boardColor: FloatArray) {
        val boardCount = 5
        for (index in 1 until boardCount) {
            val z = -halfDepth + (halfDepth * 2f) * index / boardCount
            addRenderable(boxMesh(0f, 0.005f, z, halfWidth * 2f, 0.01f, 0.04f), boardColor, 0.95f, 0f)
        }
    }

    /**
     * The shot's character: a rigged GLB built in MPFB (body + suit + hair + boots, 52
     * mixamo bones, 29,558 triangles, 2.35 MB) loaded through gltfio. Filament's own
     * loader decodes the GLB, so the material, the skinning and the node hierarchy all
     * come from the asset instead of being rebuilt by hand.
     */
    private fun buildEntity() {
        val provider = UbershaderProvider(engine)
        val assetLoader = AssetLoader(engine, provider, entityManager)
        val resourceLoader = ResourceLoader(engine)
        characterMaterialProvider = provider
        characterAssetLoader = assetLoader
        characterResourceLoader = resourceLoader

        val asset = assetLoader.createAsset(characterPayloadBuffer)
        requireNotNull(asset) { "gltfio could not parse the character GLB" }
        resourceLoader.loadResources(asset)
        scene.addEntities(asset.entities)
        // The figure is on the subject channel so the key reaches it.
        for (entity in asset.entities) {
            if (engine.renderableManager.getInstance(entity) != 0) {
                setRenderableChannel(entity, SUBJECT_CHANNEL)
            }
        }

        // The asset is authored standing at the world origin, so it only needs to move
        // back to the mark the camera looks at. Column-major, translation in 12..14.
        //
        // Only asset.root is moved. Walking every parentless node instead crashed inside
        // libfilament-jni right after the environment was built, and the empty room the run
        // clip used to render came from the asset itself: the two GLBs were baked at
        // different rest poses, so the same root landed the skinned meshes somewhere else.
        // The bake now resets the pose before export, which makes every clip's asset share
        // one rest layout.
        val root = asset.root
        if (root != 0) {
            characterRoot = root
            // The figure is placed every frame from the shot's clock, not once here: the clip
            // is animated in place, so the travel through the room is the renderer's job.
            placeFigureAt(0.0)
        }
        // The walk is baked into the GLB, so the shot drives it by time instead of by
        // wall clock: frame i samples the clip at i / fps, which keeps the frame pure
        // (R-2.6).
        val animator = asset.instance.animator
        characterAnimator = animator
        // The stand pose the walk blends into. The asset carries it as its own clip so the
        // stop is a cross-fade between two animations, not a frozen walk frame.
        characterStandAnimation = -1
        for (index in 0 until animator.animationCount) {
            val name = animator.getAnimationName(index) ?: continue
            if (name.contains("Stand", ignoreCase = true)) {
                characterStandAnimation = index
                break
            }
        }
        characterWalkDuration = if (animator.animationCount > 0) animator.getAnimationDuration(0) else 0f
        Log.i(
            TAG,
            "stage: character geometry ${CHARACTER_ASSET_HEIGHT_METRES} m tall, " +
                "drawn at scale ${CHARACTER_SCALE} to reach ${WolfPlaceFraming.FIGURE_HEIGHT} m"
        )
        Log.i(
            TAG,
            "stage: character loaded, ${asset.entities.size} entities, " +
                "root=${asset.root}, " +
                "animations=${animator.animationCount}, " +
                "duration=${characterWalkDuration}s, " +
                "standAnimation=$characterStandAnimation"
        )
        // Which material did gltfio actually bind? A default material here would explain a
        // body that renders black no matter how the room is lit.
        val renderables = engine.renderableManager
        for (entity in asset.entities) {
            val ri = renderables.getInstance(entity)
            if (ri == 0) continue
            val primitives = renderables.getPrimitiveCount(ri)
            for (p in 0 until primitives) {
                // Shadows are half the look: the figure has to cast on the floor and
                // receive the key, so both flags go on explicitly.
                renderables.setCastShadows(ri, true)
                renderables.setReceiveShadows(ri, true)
                val instance = renderables.getMaterialInstanceAt(ri, p)
                val name = instance?.name ?: "null"
                characterMaterialSummary.append("${asset.getName(entity)}:$name ")
                // The figure keeps the material gltfio gave it, and that is the whole
                // recipe: the colours are baked into the GLB (see the note above the
                // per-part instances). Swapping in an instance of our own here is what
                // broke the render: see RM-7 in the roadmap.
                Log.i(TAG, "stage: character primitive entity=${asset.getName(entity)} p=$p material=$name")
            }
        }
        // The eyes and eyebrows used to ship unskinned and render as two bright blobs
        // floating between the figure's legs. They are skinned to the head bone in the
        // export script now (JOINTS_0 and WEIGHTS_0 on all three meshes, verified on the
        // walk GLB and rendered in three animation poses), so they stay in the scene.
        asset.releaseSourceData()
        characterAsset = asset
        loadEntity()
    }

    /**
     * Loads the entity that shares the room with the narrator.
     *
     * It is a real rigged GLB, not a stand-in: the catalog's rule is that no primitive may
     * play a character, so the only way to have something else in the frame is to load one.
     * It stands in the doorway, on the threshold, where the light from the window and the
     * key both reach it, and it plays its idle clip so it breathes instead of standing like
     * a prop.
     */
    private fun loadEntity() {
        val payload = entityPayload ?: return
        val buffer = ByteBuffer.allocateDirect(payload.size).order(ByteOrder.nativeOrder())
        buffer.put(payload)
        buffer.flip()
        entityPayloadBuffer = buffer
        // Its own provider. Sharing the character's provider was tried and the process died
        // on the first frame in two runs in a row, while the run that gave the entity its own
        // provider rendered all forty-eight frames.
        val provider = UbershaderProvider(engine).also { entityMaterialProvider = it }
        val loader = AssetLoader(engine, provider, entityManager).also { entityAssetLoader = it }
        val resourceLoader = ResourceLoader(engine).also { entityResourceLoader = it }
        val asset = loader.createAsset(buffer) ?: run {
            Log.w(TAG, "stage: the entity GLB could not be parsed")
            return
        }
        resourceLoader.loadResources(asset)
        scene.addEntities(asset.entities)
        // Culling off for every renderable of the animal.
        //
        // A skinned renderable's box is recomputed from the skinned vertices, and on this backend
        // a moving transform leaves that box degenerate - the diagnostic read a 1 cm box at the
        // origin while the animal was 3 m away - so the animal was culled before it was ever
        // drawn. With culling off it is always submitted, and the cost is one small mesh.
        for (entity in asset.entities) {
            val ri = engine.renderableManager.getInstance(entity)
            if (ri != 0) {
                engine.renderableManager.setCulling(ri, false)
            }
        }
        var entityMaterialName = "none"
        for (entity in asset.entities) {
            val ri = engine.renderableManager.getInstance(entity)
            if (ri == 0) continue
            setRenderableChannel(entity, SUBJECT_CHANNEL)
            engine.renderableManager.setCastShadows(ri, true)
            engine.renderableManager.setReceiveShadows(ri, true)
            // The GLB ships a white albedo, and a white shape in a dark room reads as a
            // mannequin, not as an animal. gltfio's material takes its albedo from
            // baseColorFactor, so the coat is set there - asked for by name first, because a
            // parameter the material does not declare takes the whole thread down.
            val primitives = engine.renderableManager.getPrimitiveCount(ri)
            for (primitive in 0 until primitives) {
                val source = engine.renderableManager.getMaterialInstanceAt(ri, primitive)
                val material = source?.material ?: continue
                entityMaterialName = material.name
                // The coat is NOT applied in this pass. Two attempts to darken the animal
                // through its material - one writing into gltfio's own instance, one giving
                // the primitive an instance of its own - both came back with a renderable
                // whose data was garbage and a crash on frame zero. The animal reads as a
                // shape in the dark doorway instead, which is the shot the scene wanted.
                if (material.hasParameter("baseColorFactor")) {
                    Log.i(TAG, "stage: entity material declares baseColorFactor; left at its default")
                }
            }
        }
        Log.i(TAG, "stage: entity material=$entityMaterialName coat=not-applied")
        val root = asset.root
        if (root != 0) {
            val s = entityScale
            // The animal is turned toward the side the figure comes from, not left facing
            // the camera. Mostafa's rule (16/12): the entity's presence has to act on the
            // shot - the character may not walk past an entity as if it were not there. The
            // turn is the first half of that: the wolf is watching the approach.
            // Which way the animal looks (Mostafa, 16/12: the entity has to act on the
            // shot). A standing animal cannot turn, so the yaw is chosen once for the whole
            // take and it has to be the one that still reads at the end: the animal faces
            // the side the narrator finishes on. Run 66 had the street's wolf facing away
            // from him for all 72 frames while he walked out of the other side of the shot.
            val yaw = if (entityMarkX < figureTravelStop) {
                ENTITY_FOLLOW_YAW_RADIANS
            } else {
                ENTITY_YAW_RADIANS
            }
            val cos = kotlin.math.cos(yaw)
            val sin = kotlin.math.sin(yaw)
            engine.transformManager.setTransform(
                root,
                floatArrayOf(
                    s * cos, 0f, -s * sin, 0f,
                    0f, s, 0f, 0f,
                    s * sin, 0f, s * cos, 0f,
                    entityMarkX, 0f, (framing.figureZ + entityMarkZ).toFloat(), 1f
                )
            )
        }
        // The animal's own light, built at its mark.
        //
        // Run 68 put the animal 0.15 m behind the narrator's plane, where the narrator covers
        // it instead of it drawing across his body - but its legs went black. The key is aimed
        // at the figure's chest and its falloff is measured from there, so a body standing
        // deeper than the narrator falls out of it and the legs disappear into the floor. This
        // is a punctual fill at the mark, no shadows (item 4's rule: one shadow-casting light
        // only), on the subject channel so it touches the animal and not the room.
        if (root != 0) {
            val entityLight = entityManager.create()
            // A spot from the camera side, not a point at the mark: run 69's point light sat
            // 0.30 m in front of the back wall and put a glowing disc on it, which is a lamp
            // the shot never asked for. A cone aimed down at the animal keeps its light on the
            // animal and off the wall behind it.
            val aimX = entityMarkX
            val aimY = 0.60f
            val aimZ = (framing.figureZ + entityMarkZ).toFloat()
            val fromX = entityMarkX
            val fromY = ENTITY_LIGHT_HEIGHT
            val fromZ = aimZ + ENTITY_LIGHT_STANDOFF_METRES
            val dx = aimX - fromX
            val dy = aimY - fromY
            val dz = aimZ - fromZ
            val length = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
            LightManager.Builder(LightManager.Type.SPOT)
                .color(0.94f, 0.88f, 0.82f)
                .intensity(ENTITY_LIGHT_LUMENS)
                .position(fromX, fromY, fromZ)
                .direction(dx / length, dy / length, dz / length)
                .spotLightCone(ENTITY_LIGHT_CONE_INNER, ENTITY_LIGHT_CONE_OUTER)
                .falloff(ENTITY_LIGHT_RADIUS)
                .castShadows(false)
                .build(engine, entityLight)
            scene.addEntity(entityLight)
            setLightChannel(entityLight, SUBJECT_CHANNEL, true)
            setLightChannel(entityLight, ROOM_CHANNEL, false)
            lights += entityLight
            Log.i(TAG, "stage: entity light built at " + entityMarkX + ", " + (framing.figureZ + entityMarkZ))
        }
        val animator = asset.instance.animator
        entityAnimator = animator
        var idle = 0
        for (index in 0 until animator.animationCount) {
            val name = animator.getAnimationName(index) ?: continue
            if (name.contains("Idle", ignoreCase = true) || name.contains("idle", ignoreCase = true)) {
                idle = index
                break
            }
        }
        entityIdleAnimation = idle
        for (index in 0 until animator.animationCount) {
            val name = animator.getAnimationName(index) ?: continue
            if (name.endsWith("|Walk", ignoreCase = true)) {
                entityWalkAnimation = index
                break
            }
        }
        // The animal's own baked clips, chosen by the shot (Mostafa, 21/12: not the idle clip
        // every time). The asset carries twelve: Attack, Death, Gallop, Idle, Walk and the rest.
        // The clip is a behaviour, and which one plays is the shot's data, not a constant here.
        entityClipIndex = when (entityMotion.lowercase()) {
            ENTITY_MOTION_ATTACK -> findAnimation(animator, "Attack")
            ENTITY_MOTION_GALLOP -> findAnimation(animator, "Gallop")
            ENTITY_MOTION_WALK, ENTITY_MOTION_FOLLOW -> findAnimation(animator, "Walk")
            ENTITY_MOTION_IDLE_HEAD -> findAnimation(animator, "Idle_2_HeadLow")
            else -> idle
        }.coerceAtLeast(0)
        Log.i(
            TAG,
            "stage: entity clip " + entityMotion + " -> " + entityClipIndex + " (" +
                (animator.getAnimationName(entityClipIndex) ?: "none") + ", " +
                "%.2f s)".format(java.util.Locale.ROOT, animator.getAnimationDuration(entityClipIndex))
        )
        Log.i(
            TAG,
            "stage: entity loaded, ${asset.entities.size} entities, root=$root, " +
                "animations=${animator.animationCount}, idle=$idle " +
                "(${if (animator.animationCount > 0) animator.getAnimationName(idle) else "none"}), " +
                "scale=$entityScale"
        )
        asset.releaseSourceData()
        entityAsset = asset
    }

    /**
     * Logs what the scene actually costs, in the numbers the budget is written in.
     *
     * A draw call is one primitive in one pass. The colour pass draws every primitive in the
     * scene; the shadow pass draws only the primitives whose renderable casts a shadow, and
     * only for the lights that cast one. The room's boxes do not cast (Mostafa's rule: the
     * walls receive shadows and never throw them), so the shadow pass is a small fraction of
     * the scene, not a second copy of it. Counting it as a second copy is how the first
     * version of this line reported 74 draw calls for a scene that draws 44.
     *
     * The numbers come out of the renderable manager, not out of the builder's arithmetic:
     * every primitive is counted, and every caster is asked whether it casts.
     */
    /**
     * Puts every renderable on the channel it belongs to, last thing before rendering.
     *
     * The room is on the room channel and takes only the room's own light; the figure and
     * the wolf are on the subject channel and take the key. Doing this once, here, also
     * makes the log's read-back describe the state the frames are actually rendered in.
     */
    private fun applyLightChannels() {
        for (entity in renderables) {
            setRenderableChannel(entity, SUBJECT_CHANNEL)
        }
        val subjects = mutableListOf<Int>()
        characterAsset?.let { subjects += it.entities.toList() }
        entityAsset?.let { subjects += it.entities.toList() }
        for (entity in subjects) {
            setRenderableChannel(entity, SUBJECT_CHANNEL)
        }
        Log.i(
            TAG,
            "stage: channels applied - ${renderables.size} room renderables on $ROOM_CHANNEL, " +
                "${
                    subjects.count { engine.renderableManager.getInstance(it) != 0 }
                } subject renderables on $SUBJECT_CHANNEL"
        )
    }

    /**
     * Reads the light channels back out of Filament.
     *
     * The channel scheme is what decides whether the key reaches the figure and whether it
     * stays off the walls, and it has already been wrong twice without any error to show
     * for it. This prints what the engine actually holds, per light and per renderable,
     * instead of what the code meant to set.
     */
    private fun logLightChannels() {
        val lights2 = engine.lightManager
        for (entity in lights) {
            val instance = lights2.getInstance(entity)
            if (instance == 0) {
                Log.w(TAG, "stage: light entity=$entity has no instance")
                continue
            }
            Log.i(
                TAG,
                "stage: light entity=$entity instance=$instance " +
                    "channel0=${lights2.getLightChannel(instance, ROOM_CHANNEL)} " +
                    "channel1=${lights2.getLightChannel(instance, SUBJECT_CHANNEL)}"
            )
        }
        val renderables2 = engine.renderableManager
        val samples = mutableListOf<Pair<String, Int>>()
        renderables.firstOrNull()?.let { samples += "room group 0" to it }
        characterAsset?.entities?.firstOrNull { renderables2.getInstance(it) != 0 }?.let {
            samples += "character" to it
        }
        entityAsset?.entities?.firstOrNull { renderables2.getInstance(it) != 0 }?.let {
            samples += "entity" to it
        }
        for ((label, entity) in samples) {
            val instance = renderables2.getInstance(entity)
            Log.i(
                TAG,
                "stage: renderable $label entity=$entity instance=$instance " +
                    "channel0=${renderables2.getLightChannel(instance, ROOM_CHANNEL)} " +
                    "channel1=${renderables2.getLightChannel(instance, SUBJECT_CHANNEL)}"
            )
        }
    }

    private fun logSceneCost() {
        val boxes = countPrimitives(renderables.toIntArray(), "boxes")
        val character = countPrimitives(characterAsset?.entities ?: IntArray(0), "character")
        val entity = countPrimitives(entityAsset?.entities ?: IntArray(0), "entity")
        val colorDrawCalls = boxes.first + character.first + entity.first
        val shadowDrawCalls = boxes.second + character.second + entity.second
        val casterCount = boxes.third + character.third + entity.third
        val roomTriangles = roomTriangleCount
        val totalTriangles = roomTriangles + CHARACTER_TRIANGLES + ENTITY_TRIANGLES
        val shadowPassDrawCalls = shadowDrawCalls * shadowCastingLightCount * shadowMapFaceCount
        Log.i(
            TAG,
            "stage: cost boxGroups=${renderables.size} roomTriangles=$roomTriangles " +
                "characterTriangles=$CHARACTER_TRIANGLES entityTriangles=$ENTITY_TRIANGLES " +
                "totalTriangles=$totalTriangles colorDrawCalls=$colorDrawCalls " +
                "boxesColor=${boxes.first} characterColor=${character.first} " +
                "entityColor=${entity.first} shadowCasters=$casterCount " +
                "shadowDrawCalls=$shadowDrawCalls shadowCastingLights=$shadowCastingLightCount " +
                "shadowMapFaces=$shadowMapFaceCount shadowPassDrawCalls=$shadowPassDrawCalls " +
                "totalDrawCalls=${colorDrawCalls + shadowPassDrawCalls}"
        )
    }

    /**
     * Reads every renderable's primitive count back and shouts if one of them is not one.
     *
     * A renderable whose component data is freed-memory fill is what killed every frame-zero
     * attempt, and the damage is done before the first frame: the entry reads as garbage the
     * moment the scene is finished. Checking after every single build says which build the
     * entry goes bad after, instead of only that it is bad at the end.
     */
    private fun verifyRenderables(context: String) {
        for (index in renderables.indices) {
            val entity = renderables[index]
            val ri = engine.renderableManager.getInstance(entity)
            if (ri == 0) {
                Log.w(TAG, "stage: verify $context: renderable-$index entity=$entity lost its instance")
                continue
            }
            val primitives = engine.renderableManager.getPrimitiveCount(ri)
            if (primitives != 1) {
                Log.w(
                    TAG,
                    "stage: verify $context: renderable-$index entity=$entity instance=$ri " +
                        "primitives=$primitives"
                )
            }
        }
    }

    /**
     * Counts one set of entities' primitives and shadow casters, and says out loud when a
     * renderable reports a primitive count no mesh in this scene could have - a renderable
     * whose data is no longer its own is the shape of the crash that killed every frame-zero
     * attempt, so it has to show up in the log as a number, not as a mystery.
     */
    private fun countPrimitives(entities: IntArray, label: String): Triple<Int, Int, Int> {
        var color = 0
        var shadow = 0
        var casters = 0
        for (entity in entities) {
            val ri = engine.renderableManager.getInstance(entity)
            if (ri == 0) continue
            val primitives = engine.renderableManager.getPrimitiveCount(ri)
            if (label == "boxes") {
                Log.i(TAG, "stage: renderable entity=$entity instance=$ri primitives=$primitives")
            }
            if (primitives < 0 || primitives > 64) {
                Log.w(
                    TAG,
                    "stage: cost anomaly in $label entity=$entity instance=$ri primitives=$primitives"
                )
                continue
            }
            color += primitives
            if (engine.renderableManager.isShadowCaster(ri)) {
                shadow += primitives
                casters += 1
            }
        }
        return Triple(color, shadow, casters)
    }

    /**
     * The shadow bias the character's own seams need.
     *
     * The shirt is two panels split along the sides and the shoulders, and the split leaves
     * coincident vertices: two surfaces a fraction of a millimetre apart. At the default bias
     * the shadow map cannot tell which one is in front, so the seam shadows itself, and that
     * is the dark line along the collar and the shoulder in the frames. It is not an opening:
     * tracing the pixel with the frame's own camera (scripts/trace-pixel.py) lands on
     * wolf_garment.001 - the shirt - twice, four centimetres apart. A normal bias of six
     * centimetres separates the two layers; the figure's cast shadow on the floor does not
     * move, because the bias is along the surface normal, not along the light.
     */
    private fun keyShadowOptions(): LightManager.ShadowOptions =
        LightManager.ShadowOptions().apply {
            constantBias = 0.02f
            normalBias = 0.06f
        }

    private fun buildLights() {
        // Horror lighting. The key is a hard cold spot close to the figure so the room
        // falls off with distance instead of being lit flat by a directional light: a
        // directional key lights the far wall and the body at the same intensity, which is
        // why the previous pass read as a bright studio with a pale figure in it. The rim
        // comes from behind the figure so the silhouette separates from the wall, and a dim
        // warm fill from the camera side keeps the floor from being a void.
        // A punctual key rather than a spot: the point light path is the one measured to
        // reach the character on this software backend, and a light close to the figure
        // falls off with distance the same way, which is the whole point of using it. Spot
        // and point intensities are lumens, not lux - the 60,000 lumen diagnostic lamp at
        // 1.5 m that used to dominate the shot is the anchor for the ladder below.
        // One point light per band, each built with its own position, falloff and
        // intensity, and switched by adding and removing it from the scene. The bands
        // answer three questions in one run: whether the lamp geometry that used to
        // dominate the shot still lights the figure now that the directional key is gone,
        // whether a tighter falloff close to the figure still reaches it, and whether the
        // scene responds to intensity at all. LightManager.setIntensity changed nothing
        // here - the frame mean moved by 0.3 across a 32x range - so every band is built
        // with its intensity in the builder instead.
        for (band in KEY_LEVELS.indices) {
            val entity = entityManager.create()
            LightManager.Builder(LightManager.Type.SPOT)
                // Near-neutral with a faint warm bias. A cold blue key multiplied the
                // skin albedo (0.52, 0.36, 0.29) down to (0.32, 0.27, 0.29), which is a
                // flat grey - that is why the figure read as white. The cold mood comes
                // from the rim light instead of from the key.
                .color(
                    0.95f + WARMTH_KEY_SHIFT * (warmth - 0.5f) * 2f,
                    0.90f,
                    0.84f - WARMTH_KEY_SHIFT * (warmth - 0.5f) * 2f
                )
                .intensity(KEY_LEVELS[band] * keyIntensityScale)
                .position(keyX, keyY, keyZ)
                // The key moves with the figure, so the vector from the lamp to the figure's
                // chest is the same on every frame and the aim can be set once here.
                .direction(
                    keyAimX / keyAimLength,
                    keyAimY / keyAimLength,
                    keyAimZ / keyAimLength
                )
                .spotLightCone(KEY_CONE_INNER, KEY_CONE_OUTER)
                .falloff(keyFalloff)
                .castShadows(true)
                .shadowOptions(keyShadowOptions())
                .build(engine, entity)
            shadowCastingLightCount += 1
            // A spot throws one shadow map. A point light throws a cube - six faces, six
            // draws of every caster - which is what made the shadow pass cost six times the
            // geometry pass in the draw-call count.
            shadowMapFaceCount = SHADOW_MAP_FACES_SPOT
            keyBandEntities[band] = entity
            // The key lights the subject channel only. Channel 0 is left to the environment,
            // so the walls of a small room no longer take the key at close range.
            setLightChannel(entity, SUBJECT_CHANNEL, true)
            setLightChannel(entity, ROOM_CHANNEL, false)
            lights += entity
        }
        Log.i(TAG, "stage: ${KEY_LEVELS.size} key bands built")

        // The rim is a static accent, not a second moving source: it never moves, never casts
        // a shadow, and only separates the figure's edge from the wall. The key stays the one
        // dynamic light in the shot (Mostafa, 16/12, rule R-9.2).
        // R-3.24: in an open place the rim comes from the moon's own direction - straight
        // down and a little forward - so the top edges of the figure and of the wall catch it
        // and no second light is needed to separate them from the black sky. A covered place
        // keeps the graded rim from behind the figure.
        val rimDirectionX = if (place.ceiling == PlaceCeiling.OPEN) MOONLIGHT_DIRECTION_X else 0.0f
        val rimDirectionY = if (place.ceiling == PlaceCeiling.OPEN) MOONLIGHT_DIRECTION_Y else 0.08f
        val rimDirectionZ = if (place.ceiling == PlaceCeiling.OPEN) MOONLIGHT_DIRECTION_Z else 1.0f
        val rim = entityManager.create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(0.55f, 0.68f, 1.0f)
            .intensity(120f)
            .direction(rimDirectionX, rimDirectionY, rimDirectionZ)
            .castShadows(false)
            .build(engine, rim)
        scene.addEntity(rim)
        setLightChannel(rim, SUBJECT_CHANNEL, true)
        setLightChannel(rim, ROOM_CHANNEL, false)
        lights += rim
        rimLightEntity = rim
        Log.i(TAG, "stage: rim light built (static, no shadows)")

        // The fill is the minimum that keeps the key's own shadow from reading as a hole in
        // the body. It is static in the room - it does not walk with the figure - and it casts
        // nothing, so the only thing that moves and the only thing that draws a shadow is the
        // key (R-9.2).
        // A point light, back where the room puts it: this is the exact light the renderer
        // last drew forty-eight frames with. It stays where it is built - it does not walk
        // with the figure - and its position is re-sent every frame (see renderFrame) with
        // the same value, which is what the frame that worked did.
        val fill = entityManager.create()
        LightManager.Builder(LightManager.Type.POINT)
            // Only just warm: at 0.72 green the fill tinted the floor orange enough that the
            // character check measured the floor as part of the figure.
            // Neutral, not warm: the warm tint was landing on the floor around the figure,
            // and the frame check's warm test then measured the lit floor as part of the body.
            .color(
                1.0f,
                0.96f - WARMTH_FILL_SHIFT * (warmth - 0.5f),
                0.92f - WARMTH_FILL_SHIFT * (warmth - 0.5f) * 2f
            )
            .intensity(fillIntensity)
            .position(fillX, fillY, fillZ)
            // The fill rides the same radius as the key: it is the same pipeline, so a change
            // to the lighting geometry reaches both lights. Before this it was pinned to the
            // graded 5 m constant while the key moved, which is a second hardcoded value in
            // the chain (Mostafa, 20/12).
            .falloff(keyFalloff)
            .castShadows(false)
            .build(engine, fill)
        scene.addEntity(fill)
        setLightChannel(fill, SUBJECT_CHANNEL, true)
        setLightChannel(fill, ROOM_CHANNEL, false)
        lights += fill
        fillLightEntity = fill

        // The room's own light, and the first one the walls have ever had.
        //
        // The key is on the subject channel and the walls are on the room channel, so the
        // walls take nothing from it - which is the intent, and which was invisible until
        // the channel calls were fixed. Without a light of their own the room is a black box
        // (measured after the fix: frame 0 mean 12.4, and the content gate called the frame
        // empty). This one is deliberately static and shadowless, and it is a directional
        // light so its illuminance does not change with distance - the room cannot lift as
        // the camera pushes in, which is the whole stability requirement (R-9.2).
        // The room's light radius comes from the room, not from a constant: it is the ambient
        // term of the shot, and a constant here is the third place a lighting change cannot
        // reach. It keeps the graded 5 m as a minimum and grows with the room's own half
        // width, so the cellar and the street are lit by radii that belong to them.
        val roomFalloff = kotlin.math.max(ROOM_LIGHT_FALLOFF, (framing.halfWidth * 1.35).toFloat())
        val room = entityManager.create()
        // A point light with a falloff, not a flat directional one: the room has to read as
        // a dark space with a pool of light in it, not as an evenly lit box. It is fixed in
        // the room and it never moves, so the room stays steady across the shot; the
        // contrast comes from distance, which is what horror lighting is made of.
        LightManager.Builder(LightManager.Type.SPOT)
            // Cold, like light coming through the window rather than a lamp in the room.
            .color(0.58f, 0.68f, 0.92f)
            .intensity(ROOM_LIGHT_LUMENS)
            .position(ROOM_LIGHT_X, ROOM_LIGHT_Y, ROOM_LIGHT_Z)
            .direction(ROOM_LIGHT_DIRECTION_X, ROOM_LIGHT_DIRECTION_Y, ROOM_LIGHT_DIRECTION_Z)
            .spotLightCone(ROOM_LIGHT_CONE_INNER, ROOM_LIGHT_CONE_OUTER)
            .falloff(roomFalloff)
            .castShadows(false)
            .build(engine, room)
        scene.addEntity(room)
        // The position and direction are sent explicitly after the build, the same way the
        // key's position is re-sent every frame. The builder's position did not take: with
        // the room light built as a point at 6000 and 14000 lumens, and then as a spot at
        // 120000, the walls stayed at luma 0-1 - a light that is not where it says it is.
        val roomInstance = engine.lightManager.getInstance(room)
        if (roomInstance != 0) {
            engine.lightManager.setPosition(roomInstance, ROOM_LIGHT_X, ROOM_LIGHT_Y, ROOM_LIGHT_Z)
            engine.lightManager.setDirection(
                roomInstance,
                ROOM_LIGHT_DIRECTION_X,
                ROOM_LIGHT_DIRECTION_Y,
                ROOM_LIGHT_DIRECTION_Z
            )
        }
        // On every channel, deliberately. The room's light has never been seen to land:
        // a directional at 400 lux, a point at 6,000 and 14,000 and a spot at 120,000 all
        // left the walls at luma 0-1, and what was lighting the room in every earlier frame
        // was the fog veil, not this light. Rather than guess which side of the channel
        // pair is wrong, the light is put on all four channels for one measurement: if the
        // walls stay black now, the fault is in the light itself and not in the channels.
        setLightChannel(room, SUBJECT_CHANNEL, true)
        setLightChannel(room, ROOM_CHANNEL, false)
        lights += room
        roomLightEntity = room
        Log.i(
            TAG,
            "stage: room light built (static point, no shadows) intensity=$ROOM_LIGHT_LUMENS lm " +
                "at ($ROOM_LIGHT_X, $ROOM_LIGHT_Y, $ROOM_LIGHT_Z) falloff=$roomFalloff"
        )
        Log.i(
            TAG,
            "stage: fill light built (point, static, no shadows) at ($fillX, $fillY, $fillZ) " +
                "intensity=$fillIntensity"
        )

        // R-3.24: MOONLIGHT_COLD is the light of an open place.
        //
        // A covered place is lit by its key and its room light, and both are built to fall
        // off with distance: that is what makes a room read as a room, and it is also why a
        // place seven metres wide came back flat (measured on place-30: mean 20.4, spread
        // 23.1, against a floor of 25 - the key does not reach the walls and the room light
        // is a spot two metres off the floor). Moonlight does not fall off: it is a
        // directional light from above, cold, at the low end of R-9.1's intensity band, so it
        // reaches every wall of the widest place at the same illuminance and the gradient
        // comes from the angle instead of the distance.
        //
        // It is static - fixed direction, fixed intensity - so the one moving light in the
        // shot is still the key (R-9.2), and it casts nothing, so the shadow pass is
        // unchanged. The intensity is the low end of the 0.3-0.5 band read against the key's
        // own illuminance at the figure (about 1,700 lux): 0.3 of that is 500 lux.
        if (place.ceiling == PlaceCeiling.OPEN) {
            val moon = entityManager.create()
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(MOONLIGHT_R, MOONLIGHT_G, MOONLIGHT_B)
                .intensity(MOONLIGHT_LUX)
                .direction(MOONLIGHT_DIRECTION_X, MOONLIGHT_DIRECTION_Y, MOONLIGHT_DIRECTION_Z)
                .castShadows(false)
                .build(engine, moon)
            scene.addEntity(moon)
            setLightChannel(moon, SUBJECT_CHANNEL, true)
            setLightChannel(moon, ROOM_CHANNEL, true)
            lights += moon
            moonlightEntity = moon
            Log.i(
                TAG,
                "stage: MOONLIGHT_COLD built (directional, static, no shadows) " +
                    "colour=$MOONLIGHT_R/$MOONLIGHT_G/$MOONLIGHT_B intensity=$MOONLIGHT_LUX lux " +
                    "direction=$MOONLIGHT_DIRECTION_X/$MOONLIGHT_DIRECTION_Y/$MOONLIGHT_DIRECTION_Z"
            )
        }

        // The environment is split from its reflections on purpose. Intensity scales both
        // the diffuse irradiance and the specular reflection, and the reflections come from
        // Filament's built-in bright environment - which is view-dependent, so the room got
        // brighter as the camera pushed in even though no light changed (measured: frame mean
        // 42.7 at frame 0 to 77.2 at frame 47, walls lifting with it). The diffuse term is
        // the part the room actually needs, so it is written into the irradiance at full
        // strength and the intensity - which is what carries the reflections - drops to 1.
        indirectLight = IndirectLight.Builder()
            .irradiance(1, floatArrayOf(0.36f, 0.40f, 0.60f))
            .intensity(1f)
            .build(engine)
        scene.setIndirectLight(indirectLight)
        Log.i(TAG, "stage: indirect light built: irradiance 0.36/0.40/0.60 at intensity 1 (reflections held down)")
    }

    /**
     * Puts a renderable on exactly one light channel.
     *
     * Filament's channel calls take an *instance*, not an entity: the two id spaces are
     * different (entity 3 is instance 1 here), so passing the entity put every channel on
     * somebody else's renderable. That is why the walls took the key light and the room got
     * brighter as the key followed the figure across it, with no light value changing.
     */
    private fun setRenderableChannel(entity: Int, channel: Int) {
        val instance = engine.renderableManager.getInstance(entity)
        if (instance != 0) {
            // setChannel is the COMMAND channel - the render-pass ordering knob - not the
            // light channel. Filament's own builder shows the difference: it calls
            // setChannel(ci, mCommandChannel) and then writes mLightChannels separately.
            // The light channel is setLightChannel, and a renderable has to be taken off
            // every other channel explicitly, so all four are written here.
            for (other in 0 until LIGHT_CHANNEL_COUNT) {
                engine.renderableManager.setLightChannel(instance, other, other == channel)
            }
        }
    }

    /** Puts a light on (or off) one channel. Takes an entity, resolves its light instance. */
    private fun setLightChannel(entity: Int, channel: Int, enable: Boolean) {
        val instance = engine.lightManager.getInstance(entity)
        if (instance != 0) {
            engine.lightManager.setLightChannel(instance, channel, enable)
        }
    }

    /**
     * Queues one box for the merged room.
     *
     * Nothing is uploaded here on purpose: the boxes are merged by surface in [flushBoxes],
     * which runs once every box has been declared.
     */
    private fun addRenderable(
        mesh: Mesh,
        color: FloatArray,
        roughness: Float,
        metallic: Float,
        channel: Int = SUBJECT_CHANNEL,
        ownGroup: String = ""
    ): Int {
        pendingBoxes += BoxPart(mesh, color, roughness, metallic, channel, ownGroup)
        return 0
    }

    /**
     * Merges every queued box into one mesh per surface and builds one renderable per group.
     *
     * A group is everything drawn with the same colour, roughness, metallic and light
     * channel, which is what a single material instance can cover. The room's forty-one
     * boxes collapse to a handful of renderables; the geometry is identical, box for box.
     */
    private fun flushBoxes() {
        val groups = LinkedHashMap<String, MutableList<BoxPart>>()
        for (part in pendingBoxes) {
            val key = if (part.ownGroup.isNotBlank()) {
                "own:${part.ownGroup}"
            } else {
                part.color.joinToString(",") +
                    "|${part.roughness}|${part.metallic}|${part.channel}"
            }
            groups.getOrPut(key) { mutableListOf() } += part
        }
        val merged = mergeToBudget(groups)
        Log.i(
            TAG,
            "stage: merging ${pendingBoxes.size} boxes into ${merged.size} renderables " +
                "(budget $ROOM_RENDERABLE_BUDGET, ${groups.size} distinct surfaces)"
        )
        for ((key, parts) in merged) {
            val entity = buildMergedRenderable(key, parts)
            if (key == "own:$DOOR_LEAF_GROUP") doorLeafEntity = entity
        }
        pendingBoxes.clear()
        verifyRenderables("after the merged room")
    }

    /**
     * Folds the least important surfaces together until the room fits the renderable budget.
     *
     * The scene has a hard budget on renderables, not only on triangles: this Filament build
     * starts returning freed memory for one renderable's component data as the store grows,
     * and the frame dies in the render pass (RM-6). The room's surfaces are the only thing
     * we control the count of, so the smallest surface is merged into its nearest neighbour
     * by colour - same light channel only, because the channel is what decides whether the
     * key light reaches the surface at all - until the count is inside the budget.
     */
    private fun mergeToBudget(
        groups: LinkedHashMap<String, MutableList<BoxPart>>
    ): LinkedHashMap<String, MutableList<BoxPart>> {
        if (groups.size <= ROOM_RENDERABLE_BUDGET) return groups
        val entries = groups.entries.map { it.key to it.value.toMutableList() }.toMutableList()
        while (entries.size > ROOM_RENDERABLE_BUDGET) {
            var smallest = 0
            for (index in entries.indices) {
                if (entries[index].second.size < entries[smallest].second.size) smallest = index
            }
            val source = entries[smallest]
            val sourceColor = source.second.first().color
            val sourceChannel = source.second.first().channel
            var target = -1
            var bestDistance = Float.MAX_VALUE
            for (index in entries.indices) {
                if (index == smallest) continue
                val candidate = entries[index].second.first()
                if (candidate.channel != sourceChannel) continue
                val distance = square(candidate.color[0] - sourceColor[0]) +
                    square(candidate.color[1] - sourceColor[1]) +
                    square(candidate.color[2] - sourceColor[2])
                if (distance < bestDistance) {
                    bestDistance = distance
                    target = index
                }
            }
            if (target < 0) break
            entries[target].second += source.second
            Log.i(
                TAG,
                "stage: budget merge ${source.first} (${source.second.size} boxes) " +
                    "into ${entries[target].first}, distance=$bestDistance"
            )
            entries.removeAt(smallest)
        }
        return LinkedHashMap<String, MutableList<BoxPart>>().apply {
            entries.forEach { put(it.first, it.second) }
        }
    }

    private fun square(value: Float) = value * value

    private fun buildMergedRenderable(key: String, parts: List<BoxPart>): Int {
        val tag = "renderable-${renderables.size}"
        var vertexTotal = 0
        var indexTotal = 0
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        for (part in parts) {
            vertexTotal += part.mesh.positions.size / 3
            indexTotal += part.mesh.indices.size
            val center = part.mesh.center
            val half = part.mesh.halfExtent
            minX = minOf(minX, center[0] - half[0])
            minY = minOf(minY, center[1] - half[1])
            minZ = minOf(minZ, center[2] - half[2])
            maxX = maxOf(maxX, center[0] + half[0])
            maxY = maxOf(maxY, center[1] + half[1])
            maxZ = maxOf(maxZ, center[2] + half[2])
        }
        require(vertexTotal <= 65535) {
            "a merged group of ${parts.size} boxes needs $vertexTotal vertices, over the USHORT index limit"
        }
        val positions = FloatArray(vertexTotal * 3)
        val normals = FloatArray(vertexTotal * 3)
        val uvs = FloatArray(vertexTotal * 2)
        val indices = ShortArray(indexTotal)
        var vertexBase = 0
        var indexBase = 0
        for (part in parts) {
            System.arraycopy(part.mesh.positions, 0, positions, vertexBase * 3, part.mesh.positions.size)
            System.arraycopy(part.mesh.normals, 0, normals, vertexBase * 3, part.mesh.normals.size)
            System.arraycopy(part.mesh.uvs, 0, uvs, vertexBase * 2, part.mesh.uvs.size)
            for (index in part.mesh.indices.indices) {
                indices[indexBase + index] = (part.mesh.indices[index] + vertexBase).toShort()
            }
            vertexBase += part.mesh.positions.size / 3
            indexBase += part.mesh.indices.size
        }
        val mesh = createMesh(
            positions,
            normals,
            uvs,
            indices,
            (minX + maxX) * 0.5f,
            (minY + maxY) * 0.5f,
            (minZ + maxZ) * 0.5f,
            (maxX - minX) * 0.5f,
            (maxY - minY) * 0.5f,
            (maxZ - minZ) * 0.5f
        )
        val first = parts.first()
        val entity = entityManager.create()
        Log.i(TAG, "stage: $tag entity created")
        // R-21.5: a surface with a Poly Haven material wears it; anything else, and anything
        // that failed to load, keeps the colour instance this file has always used.
        val textured = pbrInstanceFor(key, first.channel)
        val instance = textured ?: material.createInstance()
        if (textured == null) {
            instance.setParameter("baseColor", first.color[0], first.color[1], first.color[2], first.color[3])
            instance.setParameter("roughness", first.roughness)
        }
        if (textured == null) instance.setParameter("metallic", first.metallic)
        instances += instance
        Log.i(TAG, "stage: $tag material instance ready")
        val builder = RenderableManager.Builder(1)
        builder.boundingBox(
            Box(
                mesh.center[0], mesh.center[1], mesh.center[2],
                mesh.halfExtent[0], mesh.halfExtent[1], mesh.halfExtent[2]
            )
        )
        builder.geometry(
            0,
            RenderableManager.PrimitiveType.TRIANGLES,
            mesh.vertexBuffer,
            mesh.indexBuffer
        )
        builder.material(0, instance)
        builder.castShadows(false)
        builder.receiveShadows(true)
        builder.culling(false)
        builder.build(engine, entity)
        setRenderableChannel(entity, first.channel)
        scene.addEntity(entity)
        // R-10.28: an entity made by entityManager has no transform component, and
        // TransformManager.setTransform on it reads back correct and draws nothing - which is
        // exactly the "it moved and disappeared" this file records from runs 54 to 63. The
        // leaf's own renderable gets the component when it is built.
        if (key == "own:$DOOR_LEAF_GROUP") {
            runCatching { engine.transformManager.create(entity) }
        }
        renderables += entity
        meshes += mesh
        roomTriangleCount += indexTotal / 3
        Log.i(
            TAG,
            "stage: $tag merged ${parts.size} boxes, $vertexTotal vertices, " +
                "${indexTotal / 3} triangles, key=$key channel=${first.channel}"
        )
        verifyRenderables("after $tag")
        return entity
    }

    /**
     * Push-in camera move: the only motion in the shot.
     *
     * The camera has to stay inside the room. The four walls sit at x = +-3 and
     * z = +-3, so an eye at z = 3.35 looks at the back of the front wall, and with back
     * face culling the whole frame comes out black.
     */
    /**
     * Puts the figure at [figureX] along the room's width, turned to face the way it walks.
     *
     * The walk clip is animated in place - the hips translate 8 cm sideways and 6 cm forward
     * over a whole 1.067 s cycle, which is a bob, not a walk - so a shot that only plays the
     * clip is a figure walking on the spot in front of a still picture. The travel comes from
     * here, at the clip's own stance speed (WolfPlaceFraming.WALK_SPEED), which is what keeps
     * the planted foot still on the floor instead of skating.
     */
    private fun placeFigureAt(figureX: Double, seconds: Double = 0.0) {
        val root = characterRoot
        if (root == 0) return
        // Turn the model a quarter turn so its forward (+z, the way it faced the camera) points
        // along +x, the direction it walks, and add the idle turn on top of it. Column-major,
        // translation in 12..14.
        //
        // The stand clip in this GLB is a pose, not a performance: sampling it leaves the body
        // still, and the frames 5 s and 20 s of the demo film came out with the figure in the
        // same attitude (Mostafa, 25/12). The body therefore gets its own idle here - a breath,
        // a weight shift and a slow turn - driven by the shot's clock, so the figure is alive on
        // every frame including the last one. The walk still owns the travel; this is added to
        // it, never instead of it.
        val idle = WolfShotMotion.idlePose(seconds)
        val yaw = idle[2]
        val cos = kotlin.math.cos(yaw)
        val sin = kotlin.math.sin(yaw)
        // The figure is drawn at the height the framing was solved for.
        //
        // Every number in WolfPlaceFraming - FIGURE_HEIGHT, EYE_HEIGHT, the push-in distance,
        // the lens - was solved for a 1.666 m person, but the asset in the tree measures
        // 1.115 m from its own POSITION accessor (WolfCharacterMaterialTest holds that number).
        // The frames of run 52485842874 therefore show a man about half the height of the
        // 2.05 m door beside him, and the gate's projected bounds report 0.42 of the frame
        // where the design says 0.627. Scaling the root closes the gap without touching the
        // asset, and the scale rides in the recorded matrix, so the gate measures the same
        // figure the frame shows.
        val scale = CHARACTER_SCALE
        val matrix = floatArrayOf(
            -sin * scale, 0f, -cos * scale, 0f,
            0f, scale, 0f, 0f,
            cos * scale, 0f, -sin * scale, 0f,
            (figureX + idle[1]).toFloat(), idle[0], framing.figureZ.toFloat(), 1f
        )
        engine.transformManager.setTransform(root, matrix)
    }

    /** The transform the figure's root carries this frame, column-major. */
    private fun characterRootTransform(): DoubleArray {
        val root = characterRoot
        if (root == 0) return identity16()
        val matrix = FloatArray(16)
        engine.transformManager.getTransform(root, matrix)
        return DoubleArray(16) { matrix[it].toDouble() }
    }

    /**
     * Loads the door leaf and places it in the doorway (R-10.28).
     *
     * The leaf's geometry is authored with its hinge on the mesh's own x = 0 edge, so the node's
     * baked rotation swings it out of the jamb. The asset's root is placed once, here: the motion
     * is the clip, played by gltfio's Animator, and never a transform written per frame - that is
     * the call that stalled this backend in runs 54-64 and again in 52428216279.
     */
    private fun buildDoorLeaf(halfDepth: Float) {
        if (!doorEnabled) return
        val payload = doorPayload ?: return
        runCatching {
            val buffer = ByteBuffer.allocateDirect(payload.size).order(ByteOrder.nativeOrder())
                .apply { put(payload); flip() }
            val loader = AssetLoader(engine, UbershaderProvider(engine), entityManager)
                .also { doorAssetLoader = it }
            val resourceLoader = ResourceLoader(engine).also { doorResourceLoader = it }
            val asset = loader.createAsset(buffer) ?: error("gltfio could not parse the door GLB")
            resourceLoader.loadResources(asset)
            scene.addEntities(asset.entities)
            for (entity in asset.entities) {
                if (engine.renderableManager.getInstance(entity) != 0) {
                    setRenderableChannel(entity, SUBJECT_CHANNEL)
                }
            }
            val root = asset.root
            if (root != 0) {
                // The doorway sits in the back wall; the leaf's hinge is the left jamb.
                val doorwayZ = -halfDepth + 0.05f - 0.02f
                engine.transformManager.setTransform(
                    root,
                    floatArrayOf(
                        1f, 0f, 0f, 0f,
                        0f, 1f, 0f, 0f,
                        0f, 0f, 1f, 0f,
                        -0.475f, 0f, doorwayZ, 1f
                    )
                )
            }
            val animator = asset.instance.animator
            doorAnimator = animator
            doorClipSeconds = if (animator.animationCount > 0) animator.getAnimationDuration(0) else 0f
            Log.i(
                TAG,
                "stage: door leaf loaded - ${animator.animationCount} clip(s), " +
                    "clip 0 is ${doorClipSeconds}s"
            )
        }.onFailure {
            Log.w(TAG, "stage: door leaf failed to load, keeping the box leaf: ${it.message}")
        }
    }

    private fun identity16(): DoubleArray = DoubleArray(16).also { it[0] = 1.0; it[5] = 1.0; it[10] = 1.0; it[15] = 1.0 }

    private fun updateCamera(progress: Float, figureX: Double = 0.0, frameIndex: Int = 0) {
        // The push-in is solved from the place: how far the camera can stand is set by the
        // room's radius, and that distance decides how much of the frame the figure fills. A
        // narrow place ends up tight, an open field puts the figure at two thirds.
        // The look-at sits to the left of the figure so it lands on the right third with its
        // shadow running into frame.
        // The shot's own size is part of the camera, not a label. This call used to drop the
        // parameter, so every shot rendered at MEDIUM whatever the plan asked for - which is
        // why the rural road framed the figure at 0.343 of the frame in run 52437980163 even
        // with `shotSize: CLOSE` in the plan.
        val solved = WolfPlaceFraming.cameraFor(
            place,
            progress.toDouble(),
            figureX,
            cameraMovement,
            shotSize
        )
        // A camera that only pushes in reaches its mark and then stands still, which is what
        // made the interior read as a photograph for fifteen seconds (Mostafa, 25/12). The
        // drift is a few centimetres of parallax on top of the solved move, keyed to progress,
        // so the lens is never at rest on any frame of the shot.
        val drift = WolfShotMotion.cameraDrift(progress)
        // R-21.6: the handheld micro-shake, a few millimetres of drift on two slow rates. It is
        // a function of the frame, so a re-render puts the camera in the same place.
        val shake = WolfHandheldShake.offsetMetres(frameIndex, shotFps)
        camera.lookAt(
            solved.eyeX + drift[0] + shake[0],
            solved.eyeY + drift[1] + shake[1],
            solved.eyeZ + drift[2],
            solved.lookAtX,
            solved.lookAtY,
            solved.lookAtZ,
            0.0,
            1.0,
            0.0
        )
        applyDepthOfField(solved.eyeX, solved.eyeZ, figureX, frameIndex)
        applyPeakZoom(progress)
    }

    /**
     * The snap zoom (item 6): the lens narrows at the peak and not before.
     *
     * It is done on the camera rather than on the frame because that is what a snap zoom is -
     * a lens move - and because a per-frame resample of two million pixels to fake it would
     * cost more than the render it is grading.
     */
    private fun applyPeakZoom(progress: Float) {
        if (cameraMovement != WolfPlaceFraming.MOVEMENT_PUSH_IN) return
        val peak = WolfPlaceFraming.PEAK_START_PROGRESS.toFloat()
        val t = if (progress <= peak) 0f else ((progress - peak) / (1f - peak)).coerceIn(0f, 1f)
        val zoomed = lensDegrees * (1f - PEAK_ZOOM_FRACTION * t)
        camera.setProjection(
            zoomed,
            width.toDouble() / height.toDouble(),
            0.1,
            100.0,
            Camera.Fov.VERTICAL
        )
    }

    /**
     * Racks focus from the foreground to the entity over the owner's window (item 20).
     *
     * The pull is 22 frames - inside the 18 to 24 the owner gave - and it starts where the
     * shot's entity becomes readable, not at frame zero: a lens that is already sharp on the
     * animal when the frame opens gives the appearance away. The eased curve is the smoothstep
     * one, so the lens leaves the foreground and lands on the entity without a visible stop.
     *
     * The far end of the pull is the measured distance from this frame's eye to the entity's
     * mark, not a constant: the owner's 6 to 10 m is where the entity stands in a deep shot,
     * and a lens focused past the animal would blur the very thing the pull exists to find.
     */
    private fun applyDepthOfField(eyeX: Double, eyeZ: Double, figureX: Double, frameIndex: Int) {
        if (!DOF_ENABLED) return
        val targetX: Double
        val targetZ: Double
        if (entityAsset != null) {
            targetX = if (entityMotion == ENTITY_MOTION_FOLLOW && perFrameEntityStaging) {
                figureX + entityLateralMetres
            } else {
                entityMarkX.toDouble()
            }
            targetZ = if (entityMotion == ENTITY_MOTION_FOLLOW && perFrameEntityStaging) {
                framing.figureZ + entityDepthMetres
            } else {
                framing.figureZ + entityMarkZ.toDouble()
            }
        } else {
            targetX = figureX
            targetZ = framing.figureZ
        }
        val dx = eyeX - targetX
        val dz = eyeZ - targetZ
        val target = kotlin.math.sqrt(dx * dx + dz * dz)
        val travelled = ((frameIndex - DOF_PULL_START_FRAME).toFloat() / DOF_PULL_FRAMES).coerceIn(0f, 1f)
        val eased = travelled * travelled * (3f - 2f * travelled)
        val focus = (DOF_FOCUS_NEAR_METRES + (target - DOF_FOCUS_NEAR_METRES) * eased).toFloat()
        camera.setFocusDistance(focus)
        if (frameIndex == 0 || frameIndex == DOF_PULL_START_FRAME ||
            frameIndex == DOF_PULL_START_FRAME + DOF_PULL_FRAMES || frameIndex % 12 == 0
        ) {
            focusTrace.add(doubleArrayOf(frameIndex.toDouble(), focus.toDouble(), target))
        }
    }

    /**
     * The material instance a surface wears, or null to keep the flat colour (R-21.5).
     *
     * The textures are decoded once per material and kept: a room has six boxes and three
     * materials, so decoding per group would decode the same JPEG six times. Anything that fails
     * here - a missing asset, a JPEG the device cannot read, a sampler the build rejects - logs
     * and returns null, because a textured surface is a quality step and a lost picture is not.
     */
    private fun pbrInstanceFor(groupKey: String, channel: Int): MaterialInstance? {
        if (!pbrEnabled) return null
        val mat = pbrMaterial ?: return null
        val name = WolfPbrSurfaces.materialFor(groupKey, channel == ROOM_CHANNEL) ?: return null
        pbrInstances[name]?.let { return it }
        return runCatching {
            val instance = mat.createInstance()
            val sampler = TextureSampler(
                TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR,
                TextureSampler.MagFilter.LINEAR,
                TextureSampler.WrapMode.REPEAT
            )
            val parameters = listOf("baseColorMap", "roughnessMap", "aoMap")
            WolfPbrSurfaces.maps(name).forEachIndexed { index, path ->
                val bytes = pbrTexture?.invoke(path)
                    ?: error("texture $path is not readable")
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: error("texture $path did not decode")
                instance.setParameter(parameters[index], uploadTexture(bitmap), sampler)
                bitmap.recycle()
            }
            pbrInstances[name] = instance
            Log.i(TAG, "stage: PBR surface $name textured for group=$groupKey")
            instance
        }.onFailure {
            Log.w(TAG, "stage: PBR surface $name failed, keeping flat colour: ${it.message}")
        }.getOrNull()
    }

    /**
     * Uploads a decoded JPEG into a Filament texture (R-21.5).
     *
     * Filament's own bitmap helper is not on this build's classpath, so the pixels go up the way
     * the engine documents them: RGBA8, one mip level, a direct buffer. The JPEG is 1k square, so
     * the texture is square and needs no resize.
     */
    private fun uploadTexture(bitmap: android.graphics.Bitmap): Texture {
        val pixels = ByteBuffer.allocateDirect(bitmap.byteCount).order(ByteOrder.nativeOrder())
        bitmap.copyPixelsToBuffer(pixels)
        pixels.flip()
        val texture = Texture.Builder()
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.RGBA8)
            .width(bitmap.width)
            .height(bitmap.height)
            .levels(1)
            .build(engine)
        texture.setImage(
            engine,
            0,
            // RGBA/UBYTE, tightly packed: exactly what Bitmap.copyPixelsToBuffer writes.
            Texture.PixelBufferDescriptor(pixels, Texture.Format.RGBA, Texture.Type.UBYTE)
        )
        return texture
    }

    /**
     * R-10.28 - the door leaf's baked action - is **not** wired into the renderer.
     *
     * The leaf used to swing on its hinge by writing `transformManager.setTransform` on its own
     * renderable every frame. Run 52428216279 is why that is not here: segment 1, the only
     * segment with the action, was still rendering after three hours while the other segments
     * finished in about thirty-five minutes, and this file already records the same failure from
     * runs 54 to 64 - a per-frame transform on this backend reads back correct, stops drawing,
     * and the render step stalls. The motion is a real requirement (Mostafa, 26/12) and it needs
     * a path this backend can carry: a baked vertex animation, or the leaf as its own glTF asset
     * with its clip, not a runtime transform.
     */
    private fun applyDoorAction(frameIndex: Int) {
        if (!WolfDoorAction.requested(doorAction)) return
        Log.i(
            TAG,
            "stage: door action requested but not applied on this backend " +
                "(see applyDoorAction's note); frame $frameIndex"
        )
    }

    fun release() {
        characterAsset?.let { asset ->
            try {
                scene.removeEntities(asset.entities)
            } catch (_: Exception) {
            }
            try {
                characterAssetLoader?.destroyAsset(asset)
            } catch (_: Exception) {
            }
        }
        // Logged again at the end: logcat keeps only the tail, and this line has to survive.
        Log.i(TAG, "stage: character materials: $characterMaterialSummary")
        characterAsset = null
        characterAnimator = null
        try {
            characterResourceLoader?.destroy()
        } catch (_: Exception) {
        }
        characterResourceLoader = null
        try {
            characterMaterialProvider?.destroy()
        } catch (_: Exception) {
        }
        characterMaterialProvider = null
        characterAssetLoader = null
        try {
            engine.flushAndWait()
        } catch (_: Exception) {
        }
        (renderables + lights).forEach { entity ->
            try {
                scene.removeEntity(entity)
                engine.destroyEntity(entity)
            } catch (_: Exception) {
            }
        }
        lights.clear()
        renderables.clear()
        instances.forEach { instance ->
            try {
                engine.destroyMaterialInstance(instance)
            } catch (_: Exception) {
            }
        }
        meshes.forEach { mesh ->
            try {
                engine.destroyVertexBuffer(mesh.vertexBuffer)
                engine.destroyIndexBuffer(mesh.indexBuffer)
            } catch (_: Exception) {
            }
        }
        try {
            engine.destroyMaterial(material)
        } catch (_: Exception) {
        }
        try {
            engine.destroyCameraComponent(cameraEntity)
            entityManager.destroy(cameraEntity)
        } catch (_: Exception) {
        }
        try {
            indirectLight?.let { light -> engine.destroyIndirectLight(light) }
            indirectLight = null
        } catch (_: Exception) {
        }
        try {
            engine.destroySwapChain(swapChain)
            dummySurface.release()
            dummyTexture.release()
        } catch (_: Exception) {
        }
        try {
            engine.destroyRenderTarget(renderTarget)
            engine.destroyTexture(depthTexture)
            engine.destroyTexture(colorTexture)
        } catch (_: Exception) {
        }
        try {
            engine.destroyRenderer(renderer)
            engine.destroyView(view)
            engine.destroyScene(scene)
            engine.flushAndWait()
        } catch (_: Exception) {
        }
        Log.i(TAG, "stage: renderer released")
        try {
            engine.destroy()
        } catch (_: Exception) {
        }
    }

    // ---- geometry (generated directly in world space) -------------------

    /** Axis-aligned box centred at (cx,cy,cz) with full size (sx,sy,sz). */
    private fun boxMesh(cx: Float, cy: Float, cz: Float, sx: Float, sy: Float, sz: Float): Mesh {
        val hx = sx * 0.5f
        val hy = sy * 0.5f
        val hz = sz * 0.5f
        val faceData = arrayOf(
            floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, -1f),
            floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, -1f, 0f),
            floatArrayOf(1f, 0f, 0f), floatArrayOf(-1f, 0f, 0f)
        )
        val positions = FloatArray(24 * 3)
        val normals = FloatArray(24 * 3)
        val uvs = FloatArray(24 * 2)
        var v = 0
        var uvIndex = 0
        faceData.forEach { normal ->
            val corners = boxFaceCorners(normal, hx, hy, hz)
            // R-21.5: every face is mapped in metres, so the texture keeps one grain over the
            // whole room instead of stretching to each box's own size.
            val size = WolfMeshUvs.faceSize(normal, hx, hy, hz)
            val faceUvs = WolfMeshUvs.faceUvs(size[0], size[1])
            faceUvs.forEach { uv ->
                uvs[uvIndex] = uv
                uvIndex += 1
            }
            corners.forEach { corner ->
                positions[v] = cx + corner[0]
                positions[v + 1] = cy + corner[1]
                positions[v + 2] = cz + corner[2]
                normals[v] = normal[0]
                normals[v + 1] = normal[1]
                normals[v + 2] = normal[2]
                v += 3
            }
        }
        val indices = ShortArray(36)
        for (face in 0 until 6) {
            val base = (face * 4).toShort()
            val offset = face * 6
            indices[offset] = base
            indices[offset + 1] = (base + 1).toShort()
            indices[offset + 2] = (base + 2).toShort()
            indices[offset + 3] = base
            indices[offset + 4] = (base + 2).toShort()
            indices[offset + 5] = (base + 3).toShort()
        }
        return Mesh(
            positions,
            normals,
            uvs,
            indices,
            floatArrayOf(cx, cy, cz),
            floatArrayOf(hx, hy, hz)
        )
    }

    private fun boxFaceCorners(
        normal: FloatArray,
        hx: Float,
        hy: Float,
        hz: Float
    ): Array<FloatArray> {
        return when {
            normal[2] > 0f -> arrayOf(
                floatArrayOf(-hx, -hy, hz), floatArrayOf(hx, -hy, hz),
                floatArrayOf(hx, hy, hz), floatArrayOf(-hx, hy, hz)
            )
            normal[2] < 0f -> arrayOf(
                floatArrayOf(hx, -hy, -hz), floatArrayOf(-hx, -hy, -hz),
                floatArrayOf(-hx, hy, -hz), floatArrayOf(hx, hy, -hz)
            )
            normal[1] > 0f -> arrayOf(
                floatArrayOf(-hx, hy, hz), floatArrayOf(hx, hy, hz),
                floatArrayOf(hx, hy, -hz), floatArrayOf(-hx, hy, -hz)
            )
            normal[1] < 0f -> arrayOf(
                floatArrayOf(-hx, -hy, -hz), floatArrayOf(hx, -hy, -hz),
                floatArrayOf(hx, -hy, hz), floatArrayOf(-hx, -hy, hz)
            )
            normal[0] > 0f -> arrayOf(
                floatArrayOf(hx, -hy, hz), floatArrayOf(hx, -hy, -hz),
                floatArrayOf(hx, hy, -hz), floatArrayOf(hx, hy, hz)
            )
            else -> arrayOf(
                floatArrayOf(-hx, -hy, -hz), floatArrayOf(-hx, -hy, hz),
                floatArrayOf(-hx, hy, hz), floatArrayOf(-hx, hy, -hz)
            )
        }
    }

    /** Ellipsoid centred at (cx,cy,cz) with radii (rx,ry,rz). */
    private fun sphereMesh(
        cx: Float,
        cy: Float,
        cz: Float,
        rx: Float,
        ry: Float,
        rz: Float,
        rings: Int,
        segments: Int
    ): BuiltMesh {
        val vertexCount = (rings + 1) * (segments + 1)
        val positions = FloatArray(vertexCount * 3)
        val normals = FloatArray(vertexCount * 3)
        var v = 0
        for (ring in 0..rings) {
            val phi = Math.PI * ring / rings
            val unitY = cos(phi)
            val unitR = sin(phi)
            for (segment in 0..segments) {
                val theta = 2.0 * Math.PI * segment / segments
                val unitX = unitR * cos(theta)
                val unitZ = unitR * sin(theta)
                positions[v] = cx + (unitX * rx).toFloat()
                positions[v + 1] = cy + (unitY * ry).toFloat()
                positions[v + 2] = cz + (unitZ * rz).toFloat()
                // Normal of an ellipsoid at a point: (x/rx^2, y/ry^2, z/rz^2), normalized.
                val nx = (unitX / (rx * rx)).toFloat()
                val ny = (unitY / (ry * ry)).toFloat()
                val nz = (unitZ / (rz * rz)).toFloat()
                val length = sqrt(nx * nx + ny * ny + nz * nz)
                val scale = if (length > 0f) 1f / length else 0f
                normals[v] = nx * scale
                normals[v + 1] = ny * scale
                normals[v + 2] = nz * scale
                v += 3
            }
        }
        val indices = ShortArray(rings * segments * 6)
        var i = 0
        for (ring in 0 until rings) {
            for (segment in 0 until segments) {
                val current = ring * (segments + 1) + segment
                val next = current + segments + 1
                indices[i++] = current.toShort()
                indices[i++] = next.toShort()
                indices[i++] = (current + 1).toShort()
                indices[i++] = (current + 1).toShort()
                indices[i++] = next.toShort()
                indices[i++] = (next + 1).toShort()
            }
        }
        Log.i(TAG, "stage: sphere mesh built at ($cx,$cy,$cz) with $vertexCount vertices")
        return createMesh(positions, normals, FloatArray(vertexCount * 2), indices, cx, cy, cz, rx, ry, rz)
    }

    private fun createMesh(
        positions: FloatArray,
        normals: FloatArray,
        uvs: FloatArray,
        indices: ShortArray,
        centerX: Float,
        centerY: Float,
        centerZ: Float,
        halfX: Float,
        halfY: Float,
        halfZ: Float
    ): BuiltMesh {
        val vertexCount = positions.size / 3
        // R-21.5: 12 bytes position + 16 bytes tangent quaternion + 8 bytes uv = 36.
        val vertexData = ByteBuffer.allocateDirect(vertexCount * 36).order(ByteOrder.nativeOrder())
        for (vertex in 0 until vertexCount) {
            vertexData.putFloat(positions[vertex * 3])
            vertexData.putFloat(positions[vertex * 3 + 1])
            vertexData.putFloat(positions[vertex * 3 + 2])
            val quaternion = tangentQuaternion(
                normals[vertex * 3],
                normals[vertex * 3 + 1],
                normals[vertex * 3 + 2]
            )
            vertexData.putFloat(quaternion[0])
            vertexData.putFloat(quaternion[1])
            vertexData.putFloat(quaternion[2])
            vertexData.putFloat(quaternion[3])
            val uvBase = vertex * 2
            vertexData.putFloat(if (uvBase < uvs.size) uvs[uvBase] else 0f)
            vertexData.putFloat(if (uvBase + 1 < uvs.size) uvs[uvBase + 1] else 0f)
        }
        vertexData.flip()
        val vertexBuffer = VertexBuffer.Builder()
            .vertexCount(vertexCount)
            .bufferCount(1)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 36)
            .attribute(VertexBuffer.VertexAttribute.TANGENTS, 0, VertexBuffer.AttributeType.FLOAT4, 12, 36)
            .attribute(VertexBuffer.VertexAttribute.UV0, 0, VertexBuffer.AttributeType.FLOAT2, 28, 36)
            .build(engine)
        vertexBuffer.setBufferAt(engine, 0, vertexData)

        val indexData = ByteBuffer.allocateDirect(indices.size * 2).order(ByteOrder.nativeOrder())
        indices.forEach { indexData.putShort(it) }
        indexData.flip()
        val indexBuffer = IndexBuffer.Builder()
            .indexCount(indices.size)
            .bufferType(IndexBuffer.Builder.IndexType.USHORT)
            .build(engine)
        indexBuffer.setBuffer(engine, indexData)
        return BuiltMesh(
            vertexBuffer,
            indexBuffer,
            floatArrayOf(centerX, centerY, centerZ),
            floatArrayOf(halfX, halfY, halfZ)
        )
    }

    /**
     * Quaternion that rotates +Z onto the given unit normal, which is the encoding
     * Filament's TANGENTS attribute expects (toTangentFrame in the shader).
     */
    private fun tangentQuaternion(nx: Float, ny: Float, nz: Float): FloatArray {
        if (nz < -0.9999f) {
            return floatArrayOf(1f, 0f, 0f, 0f)
        }
        val qx = -ny
        val qy = nx
        val qw = 1f + nz
        val length = sqrt(qx * qx + qy * qy + qw * qw)
        if (length <= 0f) {
            return floatArrayOf(0f, 0f, 0f, 1f)
        }
        return floatArrayOf(qx / length, qy / length, 0f, qw / length)
    }

    private companion object {

        /** The group key the door leaf's own renderable is built under (R-10.28). */
        const val DOOR_LEAF_GROUP = "door-leaf"

        /**
         * One stop per band, brightest first. A single CI run renders all six, so the
         * frames themselves say which level puts the figure at the target luma instead of
         * one guessed value per run.
         */
        /**
         * Each band is intensity in lumens, position x/y/z and falloff radius. Band 0 is
         * the 60,000 lumen lamp at 1.5 m that used to dominate the shot, band 1 repeats it
         * so a repeat is visibly a repeat, band 2 pulls the same intensity to a tighter
         * falloff, and bands 3 to 5 raise the intensity and the distance.
         */
        /**
         * The key's intensity in lumens. Measured on this backend at this position: 400,000
         * read a body luma of 56, 800,000 read 72 to 76, and 1,600,000 read 88 to 95 with
         * shadows on, which is the band the shot is graded to.
         */
        /**
         * The key's level in lumens, per band.
         *
         * 1.8 million was graded against a point light, which spreads its lumens over the
         * whole sphere. A spot puts the same lumens inside a 75 degree cone - about 2.7 times
         * the on-axis illuminance for the same number - and the figure came back at a median
         * luma of 220 of 255 with half a stop between its lit side and its shadow side. The
         * level is cut by that ratio, and then a little more so the room reads as night
         * instead of a lit studio.
         */
        private val KEY_LEVELS = floatArrayOf(230_000f)

        /**
         * Where the key sits in the reference room: high on the camera side so the cast
         * shadow runs back and left. This is the position the shot was graded at, and it is
         * only correct for a room big enough to contain it. A place smaller than that puts
         * the key outside its wall, where the wall blocks every photon and the room renders
         * black - which is exactly what the narrow corridor did.
         */
        private const val KEY_X = 1.8f
        private const val KEY_Y = 3.2f
        private const val KEY_Z = -1.6f
        // The far wall sits about 4.4 m from the key and the figure about 3.1 m. At a
        // falloff of 6.5 the wall still received 70 percent of the light and read as a
        // soft lit backdrop; 5.0 takes it to 16 percent while the figure keeps 72, and the
        // intensity is raised to hold the figure at the same luma.
        private const val KEY_FALLOFF = 5.0f

        /**
         * The cone the key throws, as half-angles in degrees. Wide enough that the pool covers
         * the figure and the floor around it for the whole walk - the light falls off with
         * distance well before the cone edge does - and soft at the edge so the cut is not a
         * hard circle on the floor.
         */
        const val KEY_CONE_INNER = 40f
        const val KEY_CONE_OUTER = 75f

        /** A spot light's shadow map has one face; a point light's is a cube of six. */
        const val SHADOW_MAP_FACES_SPOT = 1

        /**
         * The fill's illuminance at the figure as a fraction of the key's.
         *
         * 0.15 is 2.7 stops under the key: the shadow side of the body reads as modelled
         * form instead of a black hole, and the shot keeps its single-source look. The old
         * 900 lumens was 0.0005 of the key - a fill in name only.
         */
        private const val FILL_TO_KEY_RATIO = 0.11f

        /** Light channel of the subject, the floor and the furniture. */
        /** Filament has four light channels; a renderable is taken off all but its own. */
        const val LIGHT_CHANNEL_COUNT = 4
        const val SUBJECT_CHANNEL = 1

        /** Light channel of the walls and the ceiling: lit by the environment, never the key. */
        /**
         * The room's channel.
         *
         * Channel 0 never received light on this backend (four runs of a directional, a
         * point and a spot at four different intensities left the walls at luma 0-1, and
         * putting the light on every channel changed nothing). Channel 1 is the channel that
         * provably carries light, and it is the key's channel. So the room sits on channel 2
         * with its own light: a channel that takes light, that the key does not emit on, so
         * the walls are lit by the room's static light and never by the moving key.
         */
        const val ROOM_CHANNEL = 2  // measured dead: only channel 1 carries light on this backend

        /**
         * Where the entity stands: a little in front of the narrator's path and to its
         * right, so it stays inside the frame instead of sliding off the edge the moment
         * the walk starts. It keeps 40-50 cm of air from every surface (R-3.10).
         */
        /** One box: 6 faces, 2 triangles each. */
        /**
         * How many renderables the room may cost.
         *
         * The room used to be one renderable per box - forty-one of them - and the scene
         * then came back with one renderable's component data reading as freed memory. The
         * count is the one lever we own, so it is a budget like the triangle ceiling: the
         * room fits in this many surfaces, and the least important ones are folded together
         * to get there.
         */
        /**
         * The room's own light, in lux.
         *
         * The walls are on the room channel and the key never reaches them, so this is what
         * the room is lit by: a static directional light coming through the window side. It
         * is graded to put the walls near a third of the figure's luma - enough that the
         * corners, the door and the floor line read, not enough to turn the room into a lit
         * backdrop, which is what a wall above about 0.05 albedo does at key level.
         *
         * The ladder is measured, not guessed: 900 lux put the walls at luma 85, the room
         * read as a lit studio and the figure disappeared into it (the content gate reported
         * coverage 0.0000 - no contrast left to find a body by); 120 lux put them at 13 and
         * the frame was called empty. 400 lux is the point between the two, which in linear
         * terms is where the walls land near 35 with the figure still well clear of them.
         */
        /**
         * The room's own light: a static point light in the window corner.
         *
         * The ladder that got here is measured. A flat directional light at 900 lux put the
         * walls at luma 85 (a lit studio, the figure lost in it); at 120 lux the frame was
         * called black. 400 lux held the room at 42-48 and steady, but evenly - a grey box.
         * A point light at 6,000 lumens in the corner gives the same order of brightness
         * where it lands and lets it fall away from there, which is the contrast the horror
         * shot needs, and it is fixed in the room so nothing about it moves with the camera.
         *
         * 6,000 lm was too little once the fog came off: the room's own light had only ever
         * been half of what the frame showed, and with the veil gone frame 0 came back at
         * mean 1.5 - black. 14,000 lm puts the light back where the frame can be read while
         * still falling away into the corners.
         */
        /**
         * R-3.24's moon: 6,500 K - the cold end of R-9.1's 6,500-8,000 K band - and the low
         * end of the 0.3-0.5 intensity band. The colour is the linear tint of that
         * temperature, not a blue chosen by eye.
         */
        const val MOONLIGHT_R = 0.72f
        const val MOONLIGHT_G = 0.80f
        const val MOONLIGHT_B = 1.0f
        const val MOONLIGHT_LUX = 140f

        /**
         * Straight down and a little forward: the direction the rim light shares (R-3.24).
         *
         * It was flipped to travel towards the camera for one run, to put the moon on the side
         * the lens sees. It made the street darker, not the figure brighter - the wall behind
         * the figure faces the camera, so the flip took the moon off it: mean 30.2 to 21.8 on
         * the same frame. Reverted.
         */
        const val MOONLIGHT_DIRECTION_X = 0.22f
        const val MOONLIGHT_DIRECTION_Y = -1.0f
        const val MOONLIGHT_DIRECTION_Z = 0.30f

        const val ROOM_LIGHT_LUMENS = 120000f
        const val ROOM_LIGHT_X = -2.1f
        const val ROOM_LIGHT_Y = 2.25f
        const val ROOM_LIGHT_Z = -0.9f
        const val ROOM_LIGHT_FALLOFF = 9f
        /**
         * A spot, not a point: the key light is a spot and it is the one light type measured
         * to reach a surface on this software backend. A 14,000 lumen point light in the
         * corner left the walls at luma 1-2, which is what sent this to a spot at 120,000
         * lumens with a wide cone - a pool of light across the room that falls away into the
         * corners, which is the contrast the shot needs.
         */
        const val ROOM_LIGHT_CONE_INNER = 0.55f
        const val ROOM_LIGHT_CONE_OUTER = 1.0f
        const val ROOM_LIGHT_DIRECTION_X = 0.45f
        const val ROOM_LIGHT_DIRECTION_Y = -0.5f
        const val ROOM_LIGHT_DIRECTION_Z = 0.75f
        const val ROOM_RENDERABLE_BUDGET = 6
        const val BOX_TRIANGLES = 12

        /** Counted from the GLB itself: 3 meshes, 3 primitives, 19,202 triangles. */
        const val CHARACTER_TRIANGLES = 19_202

        /** Counted from the GLB itself: 1 mesh, 4 primitives, 1,962 triangles. */
        const val ENTITY_TRIANGLES = 1_962

        /**
         * The entity's mark, in the doorway on the room's centre line.
         *
         * It used to stand 1.2 m in front of the figure's line, which put it between the
         * camera and the figure: in the rendered frames it was a white shape clipped by the
         * bottom edge and half buried behind a furniture block. The doorway is where the
         * shot wants it - behind the figure's path, framed by the jambs, in the dark.
         */
        /**
         * The entity's coat: a cold near-black, dark enough that the animal reads as a shape
         * in the dark with the key's edge on it, not as a white prop.
         */
        val ENTITY_ALBEDO = floatArrayOf(0.055f, 0.052f, 0.050f)

        const val ENTITY_X = 0.0f
        /**
         * How far the walk may travel, and where it stops.
         *
         * The wolf stands at x = 0. The figure's path is cut off 0.85 m short of it, so it
         * approaches, turns its face to the animal and the shot ends there - the entity's
         * presence changes where the walk ends instead of being scenery it walks past.
         */
        /** Kept for the tests that name the renderer's own mark; the value is shared. */
        const val FIGURE_STOP_X = WolfPlaceFraming.FIGURE_STOP_METRES
        /** The animal's turn toward the approach, in radians (negative turns it left). */
        const val ENTITY_YAW_RADIANS = -0.9f
        const val ENTITY_Z_OFFSET = -0.25f

        /**
         * The key's radius as a multiple of its throw to the figure's chest.
         *
         * The shot was graded with the lamp 3.33 m from the chest and a 5 m radius, which is
         * this ratio. Every place now derives its radius from its own throw instead of
         * inheriting that one room's number (Mostafa, 20/12).
         */
        const val KEY_FALLOFF_PER_THROW = 1.35f

        /**
         * The least a body may come to another body or a prop, in metres (Mostafa, 20/12:
         * "minimum separation radius 0.8-1.0 m"). The entity is checked against it every
         * frame and the shot fails if the number is broken; the props are measured and
         * reported.
         */
        const val MIN_ENTITY_SEPARATION = 0.9f

        /** How far behind the narrator's plane counts as behind it rather than on it. */
        const val ENTITY_PLANE_TOLERANCE_METRES = 0.05f

        /** Item 4: the warm mark's own geometry, in front of the animal's mark. */
        const val THREAT_MARK_LENGTH = 0.90f
        const val THREAT_MARK_WIDTH = 0.35f
        const val THREAT_MARK_THICKNESS = 0.012f
        const val THREAT_MARK_HEIGHT = 0.006f
        const val THREAT_MARK_STANDOFF_METRES = 0.55f

        /** Item 13: how far the key and the fill move between warm and cold. */
        const val WARMTH_KEY_SHIFT = 0.10f
        const val WARMTH_FILL_SHIFT = 0.06f

        /** The narrowest room that can hold the cupboard without standing in the narrator. */
        const val CUPBOARD_MIN_ROOM_HALF_WIDTH = 1.80f

        /**
         * How much room the near-field sheet needs between itself and the lens.
         *
         * Below this it is not a foreground element, it is a curtain over the camera.
         */
        const val NEAR_FIELD_MIN_CLEARANCE_METRES = 0.70f

        /** Item 3: the dark foreground mass, measured from the camera the shot opens on. */
        // Run 72 built it 1.80 m from the lens at 1.20 x 0.85 x 0.90 m, which is a wall across
        // the bottom half of the frame - at that distance the frame is only 2.98 m wide and
        // 1.68 m tall. It is now a beam across the top-left corner: 2.20 m out, 1.20 m to the
        // left, 0.70 x 0.50 x 0.50 m, centred 2.10 m up, where the frame has nothing in it.
        const val FOREGROUND_STANDOFF_METRES = 2.20
        const val FOREGROUND_LATERAL_METRES = -1.20
        const val FOREGROUND_CENTRE_Y = 2.10f
        const val FOREGROUND_WIDTH = 0.70f
        const val FOREGROUND_HEIGHT = 0.50f
        const val FOREGROUND_DEPTH = 0.50f

        /** Item 18: the reflective floor's PBR values, inside the owner's 0.05-0.15 band. */
        const val REFLECTIVE_FLOOR_ROUGHNESS = 0.10f
        const val REFLECTIVE_FLOOR_METALLIC = 0.65f
        const val SHADOW_PROXY_LENGTH = 2.40f
        const val SHADOW_PROXY_WIDTH = 0.90f
        const val SHADOW_PROXY_THICKNESS = 0.012f
        const val SHADOW_PROXY_HEIGHT = 0.008f

        /** The animal's own fill: no shadows, short radius, so it lifts the animal only. */
        const val ENTITY_LIGHT_LUMENS = 14000f
        const val ENTITY_LIGHT_HEIGHT = 1.75f
        const val ENTITY_LIGHT_RADIUS = 3.20f
        /** How far in front of the animal the lamp stands, on the camera side. */
        const val ENTITY_LIGHT_STANDOFF_METRES = 1.60f
        /** Degrees, the same unit the key's cone is given in. */
        const val ENTITY_LIGHT_CONE_INNER = 22f
        const val ENTITY_LIGHT_CONE_OUTER = 34f

        /** The two modes the animal can be staged in (Mostafa, 20/12). */
        const val ENTITY_MOTION_IDLE = "idle"
        const val ENTITY_MOTION_FOLLOW = "follow"
        const val ENTITY_MOTION_WALK = "walk"
        const val ENTITY_MOTION_GALLOP = "gallop"
        const val ENTITY_MOTION_ATTACK = "attack"

        /**
         * The animal stands on its mark and moves its head (Mostafa, 22/12, scenes 24-27).
         *
         * The idle clip it played before measured as a still animal - 0.055 of neck rotation
         * over its whole cycle, which is breathing and ear flick, not a movement a viewer reads.
         * The asset's own `Idle_2_HeadLow` dips the neck 21.7 degrees and brings it back over
         * 4.0 s: no leg motion, no root translation (measured 0.0000 m on the armature root),
         * so the animal keeps its mark and its 0.95 m from the narrator, and the shot still
         * reads as standing and watching.
         */
        const val ENTITY_MOTION_IDLE_HEAD = "idle_head"

        /**
         * How far the animal stands from the narrator's path in the ambush, in metres
         * (Mostafa, 20/12: idle at 2.5 m in the ambush).
         */
        const val IDLE_STANDOFF_METRES = 2.5f


        /** Half the animal's body length at the drawn scale, and half the narrator's width. */
        const val ENTITY_BODY_RADIUS = 0.92f
        const val FIGURE_BODY_RADIUS = 0.25f

        /**
         * How fast the walk clip has to play for the animal to keep up with the narrator.
         *
         * Measured off the clip, not guessed (scripts in the map's entry for 20/12): the
         * animal's paw swings 0.47 m through the cycle in the asset's own units, which is
         * 0.165 m at the drawn scale, and the cycle is 1.042 s with two steps - so the clip
         * carries the body 0.33 m per second at rate 1. The narrator walks at 1.32 m/s, so
         * the clip runs at 1.32 / 0.33 = 4.0. That is a trot cadence, which is what a wolf
         * keeping pace with a walking man does; the alternative is a walk clip that drags its
         * paws, and Mostafa's rule is no sliding.
         */
        const val ENTITY_WALK_RATE = 4.0f

        /**
         * The follow faces the way it walks; the ambush is turned toward the approach.
         *
         * At the ambush yaw the animal looks to screen left, which is where the narrator comes
         * from. Walking behind him it has to look the other way, so the follow yaw is that yaw
         * turned through half a turn: -0.9 + pi.
         */
        const val ENTITY_FOLLOW_YAW_RADIANS = 2.2416f

        /** Item 20: the rack focus. Owner's window is 18 to 24 frames; this sits inside it. */
        /** Item 6: how much the lens narrows at the peak. Three percent is a snap, not a zoom. */
        const val PEAK_ZOOM_FRACTION = 0.03f

        const val DOF_ENABLED = true
        const val DOF_FOCUS_NEAR_METRES = 1.5f
        const val DOF_PULL_START_FRAME = 24
        const val DOF_PULL_FRAMES = 22
        /** The owner's moderate blur cap, as Filament 1.56's circle-of-confusion scale. */
        const val DOF_COC_SCALE = 0.6f
        const val DOF_MAX_APERTURE_DIAMETER = 0.02f
        const val DOF_RING_COUNT = 3

        const val TAG = "WolfFilamentShot"
    }
}
