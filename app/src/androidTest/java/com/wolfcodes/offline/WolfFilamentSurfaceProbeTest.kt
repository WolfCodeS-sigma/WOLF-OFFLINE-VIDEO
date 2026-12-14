package com.wolfcodes.offline

import android.graphics.PixelFormat
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.View
import com.google.android.filament.Viewport
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Isolated probe: can Filament put its clear colour on a plain display surface at all?
 *
 * This test does not touch the project renderer, the offscreen render target, the
 * read-back or the encoder. It creates the smallest possible Filament setup - engine,
 * renderer, empty scene, camera, view - and renders into a Surface owned by an
 * ImageReader, which is the same kind of surface a SurfaceView gives Filament. The
 * magenta clear colour either shows up in the pulled image or it does not, and that
 * single fact separates "our scene and render target setup is wrong" from "Filament's
 * colour pass does not execute on this emulator".
 */
@RunWith(AndroidJUnit4::class)
class WolfFilamentSurfaceProbeTest {

    @Test
    fun filamentClearColourReachesADisplaySurface() {
        runFilamentProbe("worker-thread")
    }

    /**
     * Same probe, but the engine, the renderer and the whole frame loop run on the main
     * thread, which has a Looper. Filament's Android platform schedules frame callbacks and
     * SurfaceTexture work through the thread it was created on, so a thread without a
     * Looper is a real candidate for "frames are accepted but nothing is drawn".
     */
    @Test
    fun filamentClearOnTheMainThread() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runFilamentProbe("main-thread")
        }
    }

    private fun runFilamentProbe(label: String) {
        Filament.init()
        val size = 256
        val engine = Engine.create()
        val renderer = engine.createRenderer()
        val scene = engine.createScene()
        val view = engine.createView()
        val entityManager = EntityManager.get()
        val cameraEntity = entityManager.create()
        val camera = engine.createCamera(cameraEntity)
        val reader = ImageReader.newInstance(size, size, PixelFormat.RGBA_8888, 3)
        try {
            camera.setProjection(45.0, 1.0, 0.1, 100.0, Camera.Fov.VERTICAL)
            camera.lookAt(0.0, 0.0, 3.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
            view.setScene(scene)
            view.setCamera(camera)
            // A View with an empty viewport makes Renderer.render() return immediately,
            // without even the clear pass: the default viewport is 0x0, so it must be set.
            view.setViewport(Viewport(0, 0, size, size))
            view.setPostProcessingEnabled(false)
            view.setShadowingEnabled(false)
            renderer.setClearOptions(
                Renderer.ClearOptions().apply {
                    clearColor = floatArrayOf(1f, 0f, 1f, 1f)
                    clear = true
                }
            )
            val swapChain = engine.createSwapChain(reader.surface)
            Log.i(
                TAG,
                "probe[$label]: swap chain created on the ImageReader surface, valid=" +
                    engine.isValidSwapChain(swapChain)
            )
            var presented = 0
            for (frame in 0 until 5) {
                val started = renderer.beginFrame(swapChain, frame * 33_000_000L)
                renderer.render(view)
                renderer.endFrame()
                engine.flushAndWait()
                if (frame == 0) Log.i(TAG, "probe[$label]: beginFrame returned $started")
                presented++
            }
            Log.i(TAG, "probe[$label]: $presented frames presented")
            val image = reader.acquireLatestImage()
            if (image == null) {
                Log.i(TAG, "probe[$label]: no image was produced by the surface")
            } else {
                try {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    var red = 0L
                    var green = 0L
                    var blue = 0L
                    var alpha = 0L
                    var samples = 0L
                    var row = 0
                    while (row < image.height) {
                        var column = 0
                        while (column < image.width) {
                            val index = row * rowStride + column * pixelStride
                            if (index + 3 < buffer.limit()) {
                                red += (buffer.get(index).toInt() and 0xFF).toLong()
                                green += (buffer.get(index + 1).toInt() and 0xFF).toLong()
                                blue += (buffer.get(index + 2).toInt() and 0xFF).toLong()
                                alpha += (buffer.get(index + 3).toInt() and 0xFF).toLong()
                                samples++
                            }
                            column += 16
                        }
                        row += 16
                    }
                    if (samples == 0L) {
                        Log.i(TAG, "probe[$label]: image had no readable pixels")
                    } else {
                        Log.i(
                            TAG,
                            "probe[$label]: image r=${red / samples} g=${green / samples} " +
                                "b=${blue / samples} a=${alpha / samples} samples=$samples"
                        )
                    }
                } finally {
                    image.close()
                }
            }
            engine.destroySwapChain(swapChain)
        } finally {
            reader.close()
            engine.destroyCameraComponent(cameraEntity)
            entityManager.destroy(cameraEntity)
            engine.destroyView(view)
            engine.destroyScene(scene)
            engine.destroyRenderer(renderer)
            engine.flushAndWait()
            engine.destroy()
            Log.i(TAG, "probe[$label]: finished")
        }
    }

    /**
     * Control experiment: does plain OpenGL ES work inside this app on this emulator?
     *
     * No Filament at all - a raw EGL context on a pbuffer, one glClearColor and one
     * glClear, then glReadPixels. If this reads back the clear colour, the GL stack works
     * in the app process and the problem is Filament's own rendering path. If it reads
     * zeros, the emulator's GL is not usable for this app at all.
     */
    @Test
    fun plainEglClearProducesPixels() {
        val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) {
            "eglInitialize failed"
        }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val configCount = IntArray(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, configCount, 0)) {
            "eglChooseConfig failed"
        }
        check(configCount[0] > 0) { "no EGL config for an ES2 pbuffer" }
        val contextAttributes = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        val context: EGLContext = EGL14.eglCreateContext(
            display,
            configs[0],
            EGL14.EGL_NO_CONTEXT,
            contextAttributes,
            0
        )
        check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
        val surfaceAttributes = intArrayOf(
            EGL14.EGL_WIDTH, SIZE,
            EGL14.EGL_HEIGHT, SIZE,
            EGL14.EGL_NONE
        )
        val surface: EGLSurface = EGL14.eglCreatePbufferSurface(display, configs[0], surfaceAttributes, 0)
        check(surface != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface failed" }
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) {
            "eglMakeCurrent failed"
        }
        GLES20.glViewport(0, 0, SIZE, SIZE)
        GLES20.glClearColor(1f, 0f, 1f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glFinish()
        val pixels = ByteBuffer.allocateDirect(SIZE * SIZE * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, SIZE, SIZE, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        val error = GLES20.glGetError()
        var red = 0L
        var green = 0L
        var blue = 0L
        var alpha = 0L
        var samples = 0L
        var row = 0
        while (row < SIZE) {
            var column = 0
            while (column < SIZE) {
                val index = (row * SIZE + column) * 4
                red += (pixels.get(index).toInt() and 0xFF).toLong()
                green += (pixels.get(index + 1).toInt() and 0xFF).toLong()
                blue += (pixels.get(index + 2).toInt() and 0xFF).toLong()
                alpha += (pixels.get(index + 3).toInt() and 0xFF).toLong()
                samples++
                column += 16
            }
            row += 16
        }
        Log.i(
            TAG,
            "probe: plain egl glError=$error r=${red / samples} g=${green / samples} " +
                "b=${blue / samples} a=${alpha / samples} samples=$samples"
        )
        EGL14.eglMakeCurrent(
            display,
            EGL14.EGL_NO_SURFACE,
            EGL14.EGL_NO_SURFACE,
            EGL14.EGL_NO_CONTEXT
        )
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
    }

    private companion object {
        const val TAG = "WolfFilamentProbe"
        const val SIZE = 256
    }
}
