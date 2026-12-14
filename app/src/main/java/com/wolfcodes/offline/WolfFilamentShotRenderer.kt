package com.wolfcodes.offline

import android.util.Log
import android.view.Surface
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.Filament
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.LightManager
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.TransformManager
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
 * One procedural environment (floor + four walls) and one entity are rendered directly
 * into the MediaCodec input Surface that the MP4 exporter owns, so the preview path and
 * the export path share the same scene builder and camera rig (R-2.4).
 *
 * The shot is deterministic: frame i is rendered at i / 24 s and the camera path is a
 * pure function of the frame progress (R-2.6, R-2.7). Nothing here reads the wall clock.
 *
 * Filament encodes the tangent frame as a quaternion in the TANGENTS attribute, and the
 * material requires tangents, so every vertex carries position + tangent quaternion.
 */
internal class WolfFilamentShotRenderer(
    surface: Surface,
    private val width: Int,
    private val height: Int,
    materialPayload: ByteArray
) {
    private class Mesh(val vertexBuffer: VertexBuffer, val indexBuffer: IndexBuffer, val indexCount: Int)

    private companion object {
        const val TAG = "WolfFilamentShot"
    }

    /**
     * Filament.init() is the official entry point: it loads filament-jni and runs the
     * one-time engine setup. Without it the first native call (Engine.create) throws
     * UnsatisfiedLinkError, because Filament's Java classes are thin JNI bindings.
     */
    private val filamentRuntimeReady: Boolean = run {
        Filament.init()
        true
    }

    private val engine: Engine = Engine.create()
    private val renderer: Renderer = engine.createRenderer()
    private val scene: Scene = engine.createScene()
    private val view: View = engine.createView()
    private val entityManager: EntityManager = EntityManager.get()
    private val transformManager: TransformManager = engine.transformManager
    private val renderableManager: RenderableManager = engine.renderableManager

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
    private val cube: Mesh = buildCube()
    private val sphere: Mesh = buildSphere(rings = 16, segments = 24)
    private val renderables = mutableListOf<Int>()
    private val instances = mutableListOf<MaterialInstance>()

    private val cameraEntity: Int = entityManager.create()
    private val camera: Camera = engine.createCamera(cameraEntity)
    private val swapChain: SwapChain = engine.createSwapChain(surface)

    init {
        view.setScene(scene)
        view.setCamera(camera)
        view.setViewport(Viewport(0, 0, width, height))
        camera.setProjection(
            45.0,
            width.toDouble() / height.toDouble(),
            0.1,
            100.0,
            Camera.Fov.VERTICAL
        )
        Log.i(TAG, "stage: engine ready")
        buildEnvironment()
        Log.i(TAG, "stage: environment built")
        buildEntity()
        buildLights()
        engine.flushAndWait()
        Log.i(TAG, "stage: scene ready")
    }

    /** Renders frame [frameIndex] of [frameCount] into the encoder Surface. */
    fun renderFrame(frameIndex: Int, frameCount: Int, fps: Int) {
        val progress = if (frameCount <= 1) 1.0f else frameIndex.toFloat() / (frameCount - 1).toFloat()
        updateCamera(progress)
        val frameTimeNanos = frameIndex.toLong() * 1_000_000_000L / fps.toLong()
        // Frame timing is fixed at i / fps by the exporter's timestamp pass
        // (R-11.9). Renderer.setPresentationTime() is deliberately not used: on the
        // emulator's software EGL it dereferences a null surface inside
        // eglPresentationTimeANDROID and kills the engine thread.
        renderer.beginFrame(swapChain, frameTimeNanos)
        renderer.render(view)
        renderer.endFrame()
        // The encoder Surface is consumed by MediaCodec, not by a display: wait for the
        // driver thread so the presented buffer is queued before the next frame starts.
        engine.flushAndWait()
        if (frameIndex == 0 || frameIndex == frameCount - 1) {
            Log.i(TAG, "stage: frame $frameIndex/$frameCount rendered")
        }
    }

    private fun buildEnvironment() {
        val wallColor = floatArrayOf(0.20f, 0.21f, 0.24f, 1f)
        val floorColor = floatArrayOf(0.13f, 0.13f, 0.15f, 1f)
        addRenderable(cube, floorColor, roughness = 0.9f, metallic = 0f, transform(0f, -0.05f, 0f, 6f, 0.1f, 6f))
        addRenderable(cube, wallColor, roughness = 0.85f, metallic = 0f, transform(0f, 1.5f, -3f, 6f, 3f, 0.1f))
        addRenderable(cube, wallColor, roughness = 0.85f, metallic = 0f, transform(0f, 1.5f, 3f, 6f, 3f, 0.1f))
        addRenderable(cube, wallColor, roughness = 0.85f, metallic = 0f, transform(-3f, 1.5f, 0f, 0.1f, 3f, 6f))
        addRenderable(cube, wallColor, roughness = 0.85f, metallic = 0f, transform(3f, 1.5f, 0f, 0.1f, 3f, 6f))
    }

    private fun buildEntity() {
        val entityColor = floatArrayOf(0.42f, 0.40f, 0.38f, 1f)
        addRenderable(sphere, entityColor, roughness = 0.55f, metallic = 0f, transform(0f, 1.05f, 0f, 0.9f, 2.1f, 0.9f))
    }

    private fun buildLights() {
        val key = entityManager.create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(0.62f, 0.72f, 0.95f)
            .intensity(90_000f)
            .direction(-0.35f, -0.85f, -0.4f)
            .castShadows(false)
            .build(engine, key)
        scene.addEntity(key)

        val fill = entityManager.create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(0.55f, 0.50f, 0.45f)
            .intensity(25_000f)
            .direction(0.6f, -0.3f, 0.5f)
            .castShadows(false)
            .build(engine, fill)
        scene.addEntity(fill)
    }

    private fun addRenderable(
        mesh: Mesh,
        color: FloatArray,
        roughness: Float,
        metallic: Float,
        transform: FloatArray
    ): Int {
        val tag = "renderable-${renderables.size}"
        val entity = entityManager.create()
        Log.i(TAG, "stage: $tag entity created")
        val instance = material.createInstance()
        Log.i(TAG, "stage: $tag material instance created")
        instance.setParameter("baseColor", color[0], color[1], color[2], color[3])
        instance.setParameter("roughness", roughness)
        instance.setParameter("metallic", metallic)
        Log.i(TAG, "stage: $tag parameters set")
        instances += instance
        val builder = RenderableManager.Builder(1)
        builder.boundingBox(Box(0f, 0f, 0f, 1f, 1f, 1f))
        Log.i(TAG, "stage: $tag bounding box set")
        builder.geometry(
            0,
            RenderableManager.PrimitiveType.TRIANGLES,
            mesh.vertexBuffer,
            mesh.indexBuffer
        )
        Log.i(TAG, "stage: $tag geometry set")
        builder.material(0, instance)
        builder.castShadows(false)
        builder.receiveShadows(false)
        builder.culling(false)
        Log.i(TAG, "stage: $tag material set")
        builder.build(engine, entity)
        Log.i(TAG, "stage: $tag renderable built")
        transformManager.create(entity)
        transformManager.setTransform(entity, transform)
        Log.i(TAG, "stage: $tag transform set")
        scene.addEntity(entity)
        Log.i(TAG, "stage: $tag added to scene")
        renderables += entity
        return entity
    }

    /** Push-in camera move: the only motion in the shot. */
    private fun updateCamera(progress: Float) {
        val eyeZ = 3.35 - 0.85 * progress
        val eyeY = 1.55 + 0.05 * progress
        camera.lookAt(0.0, eyeY, eyeZ, 0.0, 1.05, 0.0, 0.0, 1.0, 0.0)
    }

    fun release() {
        try {
            engine.flushAndWait()
        } catch (_: Exception) {
        }
        renderables.forEach { entity ->
            try {
                scene.removeEntity(entity)
                engine.destroyEntity(entity)
            } catch (_: Exception) {
            }
        }
        instances.forEach { instance ->
            try {
                engine.destroyMaterialInstance(instance)
            } catch (_: Exception) {
            }
        }
        listOf(cube, sphere).forEach { mesh ->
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
            engine.destroyView(view)
            engine.destroyScene(scene)
            engine.destroyRenderer(renderer)
            engine.destroySwapChain(swapChain)
            engine.flushAndWait()
        } catch (_: Exception) {
        }
        try {
            engine.destroy()
        } catch (_: Exception) {
        }
    }

    // ---- geometry -------------------------------------------------------

    private fun buildCube(): Mesh {
        val half = 0.5f
        val positions = floatArrayOf(
            -half, -half, half, half, -half, half, half, half, half, -half, half, half,
            half, -half, -half, -half, -half, -half, -half, half, -half, half, half, -half,
            -half, half, half, half, half, half, half, half, -half, -half, half, -half,
            -half, -half, -half, half, -half, -half, half, -half, half, -half, -half, half,
            half, -half, half, half, -half, -half, half, half, -half, half, half, half,
            -half, -half, -half, -half, -half, half, -half, half, half, -half, half, -half
        )
        val normals = floatArrayOf(
            0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f,
            0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f,
            0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f,
            0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f,
            1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f,
            -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f, -1f, 0f, 0f
        )
        val indices = shortArrayOf(
            0, 1, 2, 0, 2, 3,
            4, 5, 6, 4, 6, 7,
            8, 9, 10, 8, 10, 11,
            12, 13, 14, 12, 14, 15,
            16, 17, 18, 16, 18, 19,
            20, 21, 22, 20, 22, 23
        )
        Log.i(TAG, "stage: cube mesh built (${positions.size / 3} vertices, ${indices.size} indices)")
        return createMesh(positions, normals, indices)
    }

    private fun buildSphere(rings: Int, segments: Int): Mesh {
        val vertexCount = (rings + 1) * (segments + 1)
        val positions = FloatArray(vertexCount * 3)
        val normals = FloatArray(vertexCount * 3)
        var v = 0
        for (ring in 0..rings) {
            val phi = Math.PI * ring / rings
            val y = cos(phi) * 0.5
            val radius = sin(phi) * 0.5
            for (segment in 0..segments) {
                val theta = 2.0 * Math.PI * segment / segments
                val x = radius * cos(theta)
                val z = radius * sin(theta)
                positions[v] = x.toFloat()
                positions[v + 1] = y.toFloat()
                positions[v + 2] = z.toFloat()
                val length = sqrt((x * x + y * y + z * z).toFloat())
                val scale = if (length > 0f) 1f / length else 0f
                normals[v] = positions[v] * scale
                normals[v + 1] = positions[v + 1] * scale
                normals[v + 2] = positions[v + 2] * scale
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
        Log.i(TAG, "stage: sphere mesh built ($vertexCount vertices, ${indices.size} indices)")
        return createMesh(positions, normals, indices)
    }

    private fun createMesh(positions: FloatArray, normals: FloatArray, indices: ShortArray): Mesh {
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
        return Mesh(vertexBuffer, indexBuffer, indices.size)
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

    /** Column-major TRS with a rotation around Y, matching Filament's mat4 layout. */
    private fun transform(
        tx: Float,
        ty: Float,
        tz: Float,
        sx: Float,
        sy: Float,
        sz: Float,
        rotationY: Float = 0f
    ): FloatArray {
        val c = cos(rotationY)
        val s = sin(rotationY)
        return floatArrayOf(
            c * sx, 0f, -s * sx, 0f,
            0f, sy, 0f, 0f,
            s * sz, 0f, c * sz, 0f,
            tx, ty, tz, 1f
        )
    }
}
