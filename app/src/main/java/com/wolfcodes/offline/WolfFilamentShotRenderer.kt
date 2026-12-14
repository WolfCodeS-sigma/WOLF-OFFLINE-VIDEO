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
import com.google.android.filament.VertexBuffer
import com.google.android.filament.View
import com.google.android.filament.Viewport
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
    materialPayload: ByteArray
) {
    private class Mesh(
        val vertexBuffer: VertexBuffer,
        val indexBuffer: IndexBuffer,
        val center: FloatArray,
        val halfExtent: FloatArray
    )

    /**
     * Filament.init() is the official entry point: it loads filament-jni and runs the
     * one-time engine setup. Without it the first native call (Engine.create) throws
     * UnsatisfiedLinkError, because Filament's Java classes are thin JNI bindings.
     */
    private val filamentRuntimeReady: Boolean = run {
        Filament.init()
        true
    }

    // The emulator's GL stack reports feature level 1 through the SwiftShader translator and
    // renders nothing (every frame comes back black). Vulkan is tried first, because it goes
    // around that translator entirely; OpenGL stays as the fallback so the app still runs on
    // a device without a Vulkan driver.
    private val engine: Engine = run {
        val vulkan = runCatching {
            Engine.Builder().backend(Engine.Backend.VULKAN).build()
        }.getOrNull()
        if (vulkan != null) {
            Log.i(TAG, "stage: engine built with the VULKAN backend")
            vulkan
        } else {
            Log.i(TAG, "stage: engine built with the OPENGL backend (Vulkan unavailable)")
            Engine.create()
        }
    }
    private val renderer: Renderer = engine.createRenderer()
    private val scene: Scene = engine.createScene()
    private val view: View = engine.createView()
    private val entityManager: EntityManager = EntityManager.get()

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
    private val meshes = mutableListOf<Mesh>()
    private val instances = mutableListOf<MaterialInstance>()
    private val renderables = mutableListOf<Int>()
    private val lights = mutableListOf<Int>()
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

    // Diagnostic probes: a 256x256 target rendered with nothing but the clear colour, and
    // the same target rendered with the real scene. They answer, in one run, whether the
    // clear reaches a render target at all and whether the scene geometry draws into one.
    private val probeColor: Texture = Texture.Builder()
        .width(PROBE_SIZE)
        .height(PROBE_SIZE)
        .levels(1)
        .sampler(Texture.Sampler.SAMPLER_2D)
        .format(Texture.InternalFormat.RGBA8)
        .usage(
            Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.SAMPLEABLE or Texture.Usage.BLIT_SRC
        )
        .build(engine)
    private val probeDepth: Texture = Texture.Builder()
        .width(PROBE_SIZE)
        .height(PROBE_SIZE)
        .levels(1)
        .sampler(Texture.Sampler.SAMPLER_2D)
        .format(Texture.InternalFormat.DEPTH24)
        .usage(Texture.Usage.DEPTH_ATTACHMENT)
        .build(engine)
    private val probeTarget: RenderTarget = RenderTarget.Builder()
        .texture(RenderTarget.AttachmentPoint.COLOR, probeColor)
        .texture(RenderTarget.AttachmentPoint.DEPTH, probeDepth)
        .build(engine)
    private val probeCameraEntity: Int = entityManager.create()
    private val probeCamera: Camera = engine.createCamera(probeCameraEntity)
    private val probeViewEmpty: View = engine.createView()
    private val probeViewScene: View = engine.createView()
    private val probeEmptyPixels: ByteBuffer =
        ByteBuffer.allocateDirect(PROBE_SIZE * PROBE_SIZE * 4).order(ByteOrder.nativeOrder())
    private val probeScenePixels: ByteBuffer =
        ByteBuffer.allocateDirect(PROBE_SIZE * PROBE_SIZE * 4).order(ByteOrder.nativeOrder())

    // Renderer.beginFrame() takes a swap chain in this binding even when the view draws
    // into an offscreen render target, so the frame driver owns a 1x1 dummy surface.
    // Nothing is ever read from it: the pixels come from readPixels() on the render target.
    private val dummyTexture: SurfaceTexture = SurfaceTexture(0).apply {
        setDefaultBufferSize(1, 1)
    }
    private val dummySurface: Surface = Surface(dummyTexture)
    private val swapChain: SwapChain = engine.createSwapChain(dummySurface)

    init {
        Log.i(TAG, "stage: engine ready on thread ${Thread.currentThread().name}")
        view.setScene(scene)
        view.setCamera(camera)
        view.setRenderTarget(renderTarget)
        view.setViewport(Viewport(0, 0, width, height))
        // SwiftShader on the emulator is a software GL stack: keep the frame cheap and
        // avoid the post-processing and shadow passes that are enabled by default.
        view.setPostProcessingEnabled(false)
        view.setShadowingEnabled(false)
        // A distinctive clear colour makes "nothing was drawn" distinguishable from
        // "something was drawn but the scene is black" in the exported frames.
        renderer.setClearOptions(
            Renderer.ClearOptions().apply {
                clearColor = floatArrayOf(0.10f, 0.20f, 0.35f, 1f)
                clear = true
            }
        )
        camera.setProjection(
            45.0,
            width.toDouble() / height.toDouble(),
            0.1,
            100.0,
            Camera.Fov.VERTICAL
        )
        buildEnvironment()
        Log.i(TAG, "stage: environment built")
        buildEntity()
        Log.i(TAG, "stage: entity built")
        buildLights()
        configureProbes()
        engine.flushAndWait()
        Log.i(TAG, "stage: scene ready")
    }

    private fun configureProbes() {
        probeCamera.setProjection(
            45.0,
            1.0,
            0.1,
            100.0,
            Camera.Fov.VERTICAL
        )
        probeCamera.lookAt(0.0, 1.5, 2.6, 0.0, 1.05, 0.0, 0.0, 1.0, 0.0)
        probeViewEmpty.setCamera(probeCamera)
        probeViewEmpty.setRenderTarget(probeTarget)
        probeViewEmpty.setViewport(Viewport(0, 0, PROBE_SIZE, PROBE_SIZE))
        probeViewEmpty.setPostProcessingEnabled(false)
        probeViewEmpty.setShadowingEnabled(false)
        probeViewScene.setScene(scene)
        probeViewScene.setCamera(probeCamera)
        probeViewScene.setRenderTarget(probeTarget)
        probeViewScene.setViewport(Viewport(0, 0, PROBE_SIZE, PROBE_SIZE))
        probeViewScene.setPostProcessingEnabled(false)
        probeViewScene.setShadowingEnabled(false)
        Log.i(TAG, "stage: probes configured")
    }

    /**
     * Renders frame [frameIndex] of [frameCount] and, when [rgbaDestination] is given,
     * reads the rendered pixels back as RGBA bytes before the frame is ended.
     */
    fun renderFrame(
        frameIndex: Int,
        frameCount: Int,
        fps: Int,
        rgbaDestination: ByteBuffer? = null
    ) {
        val progress = if (frameCount <= 1) 1.0f else frameIndex.toFloat() / (frameCount - 1).toFloat()
        updateCamera(progress)
        val frameTimeNanos = frameIndex.toLong() * 1_000_000_000L / fps.toLong()
        // Frame timing is fixed at i / fps by the exporter's timestamp pass (R-11.9).
        // Renderer.setPresentationTime() is deliberately not used: on the emulator's
        // software EGL it dereferences a null surface inside eglPresentationTimeANDROID
        // and kills the engine thread.
        val frameStarted = renderer.beginFrame(swapChain, frameTimeNanos)
        if (frameIndex == 0) {
            // Probe A: an empty view rendered with a magenta clear colour. If the read-back is
            // magenta, the clear and the render target path work; if it is black, they do not.
            renderer.setClearOptions(
                Renderer.ClearOptions().apply {
                    clearColor = floatArrayOf(1f, 0f, 1f, 1f)
                    clear = true
                }
            )
            renderer.render(probeViewEmpty)
            readProbe(probeEmptyPixels)
            restoreClearOptions()
        }
        if (frameIndex == 1) {
            Log.i(TAG, "stage: probe A clear-only ${describeProbe(probeEmptyPixels)}")
            // Probe B: the real scene rendered into the same target with the normal clear.
            renderer.render(probeViewScene)
            readProbe(probeScenePixels)
        }
        if (frameIndex == 2) {
            Log.i(TAG, "stage: probe B scene ${describeProbe(probeScenePixels)}")
        }
        if (frameIndex == 0) {
            val options = renderer.clearOptions
            Log.i(
                TAG,
                "stage: beginFrame returned $frameStarted clear=${options.clear} " +
                    "clearColor=${options.clearColor.joinToString()}"
            )
        }
        renderer.render(view)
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
        renderer.endFrame()
        // The encoder Surface is consumed by MediaCodec, not by a display: wait for the
        // driver thread so the presented buffer is queued before the next frame starts.
        engine.flushAndWait()
        if (frameIndex == 0 || frameIndex == frameCount - 1) {
            Log.i(
                TAG,
                "stage: frame $frameIndex/$frameCount rendered on thread ${Thread.currentThread().name}"
            )
        }
    }

    private fun readProbe(destination: ByteBuffer) {
        destination.clear()
        renderer.readPixels(
            probeTarget,
            0,
            0,
            PROBE_SIZE,
            PROBE_SIZE,
            Texture.PixelBufferDescriptor(
                destination,
                Texture.Format.RGBA,
                Texture.Type.UBYTE,
                4,
                0,
                0,
                PROBE_SIZE,
                null,
                null
            )
        )
    }

    private fun restoreClearOptions() {
        renderer.setClearOptions(
            Renderer.ClearOptions().apply {
                clearColor = floatArrayOf(0.10f, 0.20f, 0.35f, 1f)
                clear = true
            }
        )
    }

    private fun describeProbe(buffer: ByteBuffer): String {
        val pixels = PROBE_SIZE * PROBE_SIZE
        var r = 0L
        var g = 0L
        var b = 0L
        var a = 0L
        var samples = 0L
        var pixel = 0
        while (pixel < pixels) {
            val index = pixel * 4
            r += (buffer.get(index).toInt() and 0xFF).toLong()
            g += (buffer.get(index + 1).toInt() and 0xFF).toLong()
            b += (buffer.get(index + 2).toInt() and 0xFF).toLong()
            a += (buffer.get(index + 3).toInt() and 0xFF).toLong()
            samples++
            pixel += 64
        }
        if (samples == 0L) return "no samples"
        return "r=${r / samples} g=${g / samples} b=${b / samples} a=${a / samples}"
    }

    private fun buildEnvironment() {
        val wallColor = floatArrayOf(0.20f, 0.21f, 0.24f, 1f)
        val floorColor = floatArrayOf(0.13f, 0.13f, 0.15f, 1f)
        addRenderable(boxMesh(0f, -0.05f, 0f, 6f, 0.1f, 6f), floorColor, 0.9f, 0f)
        addRenderable(boxMesh(0f, 1.5f, -3f, 6f, 3f, 0.1f), wallColor, 0.85f, 0f)
        addRenderable(boxMesh(0f, 1.5f, 3f, 6f, 3f, 0.1f), wallColor, 0.85f, 0f)
        addRenderable(boxMesh(-3f, 1.5f, 0f, 0.1f, 3f, 6f), wallColor, 0.85f, 0f)
        addRenderable(boxMesh(3f, 1.5f, 0f, 0.1f, 3f, 6f), wallColor, 0.85f, 0f)
    }

    private fun buildEntity() {
        val entityColor = floatArrayOf(0.42f, 0.40f, 0.38f, 1f)
        addRenderable(
            sphereMesh(0f, 1.05f, 0f, 0.45f, 1.05f, 0.45f, rings = 16, segments = 24),
            entityColor,
            0.55f,
            0f
        )
    }

    private fun buildLights() {
        // Post-processing is off on this software GL path, so Filament's tone mapping is
        // not applied: the directional intensity goes straight through to the pixels.
        // Lux values in the tens of thousands clip every channel to white, so the lights
        // stay in the 1.5..3.0 range and a small indirect light lifts the shadows.
        val key = entityManager.create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(0.62f, 0.72f, 0.95f)
            .intensity(2.6f)
            .direction(-0.35f, -0.85f, -0.4f)
            .castShadows(false)
            .build(engine, key)
        scene.addEntity(key)
        lights += key
        Log.i(TAG, "stage: key light built")

        val fill = entityManager.create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(0.55f, 0.50f, 0.45f)
            .intensity(1.5f)
            .direction(0.6f, -0.3f, 0.5f)
            .castShadows(false)
            .build(engine, fill)
        scene.addEntity(fill)
        lights += fill
        Log.i(TAG, "stage: fill light built")

        indirectLight = IndirectLight.Builder()
            .irradiance(1, floatArrayOf(0.05f, 0.06f, 0.08f))
            .intensity(1.0f)
            .build(engine)
        scene.setIndirectLight(indirectLight)
        Log.i(TAG, "stage: indirect light built")
    }

    private fun addRenderable(
        mesh: Mesh,
        color: FloatArray,
        roughness: Float,
        metallic: Float
    ): Int {
        val tag = "renderable-${renderables.size}"
        val entity = entityManager.create()
        Log.i(TAG, "stage: $tag entity created")
        val instance = material.createInstance()
        instance.setParameter("baseColor", color[0], color[1], color[2], color[3])
        instance.setParameter("roughness", roughness)
        instance.setParameter("metallic", metallic)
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
        builder.receiveShadows(false)
        builder.culling(false)
        Log.i(TAG, "stage: $tag builder ready")
        builder.build(engine, entity)
        Log.i(TAG, "stage: $tag renderable built")
        scene.addEntity(entity)
        renderables += entity
        meshes += mesh
        Log.i(TAG, "stage: $tag added to scene")
        return entity
    }

    /**
     * Push-in camera move: the only motion in the shot.
     *
     * The camera has to stay inside the room. The four walls sit at x = +-3 and
     * z = +-3, so an eye at z = 3.35 looks at the back of the front wall, and with back
     * face culling the whole frame comes out black.
     */
    private fun updateCamera(progress: Float) {
        val eyeZ = 2.6 - 0.7 * progress
        val eyeY = 1.5 + 0.05 * progress
        camera.lookAt(0.0, eyeY, eyeZ, 0.0, 1.05, 0.0, 0.0, 1.0, 0.0)
    }

    fun release() {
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
            engine.destroyView(probeViewEmpty)
            engine.destroyView(probeViewScene)
            engine.destroyCameraComponent(probeCameraEntity)
            entityManager.destroy(probeCameraEntity)
            engine.destroyRenderTarget(probeTarget)
            engine.destroyTexture(probeDepth)
            engine.destroyTexture(probeColor)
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
        var v = 0
        faceData.forEach { normal ->
            val corners = boxFaceCorners(normal, hx, hy, hz)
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
        Log.i(TAG, "stage: box mesh built at ($cx,$cy,$cz) size ($sx,$sy,$sz)")
        return createMesh(positions, normals, indices, cx, cy, cz, hx, hy, hz)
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
    ): Mesh {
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
        return createMesh(positions, normals, indices, cx, cy, cz, rx, ry, rz)
    }

    private fun createMesh(
        positions: FloatArray,
        normals: FloatArray,
        indices: ShortArray,
        centerX: Float,
        centerY: Float,
        centerZ: Float,
        halfX: Float,
        halfY: Float,
        halfZ: Float
    ): Mesh {
        val vertexCount = positions.size / 3
        val vertexData = ByteBuffer.allocateDirect(vertexCount * 28).order(ByteOrder.nativeOrder())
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
        }
        vertexData.flip()
        val vertexBuffer = VertexBuffer.Builder()
            .vertexCount(vertexCount)
            .bufferCount(1)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 28)
            .attribute(VertexBuffer.VertexAttribute.TANGENTS, 0, VertexBuffer.AttributeType.FLOAT4, 12, 28)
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
        return Mesh(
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
        const val TAG = "WolfFilamentShot"
        const val PROBE_SIZE = 256
    }
}
