package com.wolfcodes.offline

import android.graphics.PixelFormat
import android.media.ImageReader
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.View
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
            view.setPostProcessingEnabled(false)
            view.setShadowingEnabled(false)
            renderer.setClearOptions(
                Renderer.ClearOptions().apply {
                    clearColor = floatArrayOf(1f, 0f, 1f, 1f)
                    clear = true
                }
            )
            val swapChain = engine.createSwapChain(reader.surface)
            Log.i(TAG, "probe: swap chain created on the ImageReader surface")
            var presented = 0
            for (frame in 0 until 5) {
                val started = renderer.beginFrame(swapChain, frame * 33_000_000L)
                renderer.render(view)
                renderer.endFrame()
                engine.flushAndWait()
                if (frame == 0) Log.i(TAG, "probe: beginFrame returned $started")
                presented++
            }
            Log.i(TAG, "probe: $presented frames presented")
            val image = reader.acquireLatestImage()
            if (image == null) {
                Log.i(TAG, "probe: no image was produced by the surface")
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
                        Log.i(TAG, "probe: image had no readable pixels")
                    } else {
                        Log.i(
                            TAG,
                            "probe: image r=${red / samples} g=${green / samples} " +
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
            Log.i(TAG, "probe: finished")
        }
    }

    private companion object {
        const val TAG = "WolfFilamentProbe"
    }
}
