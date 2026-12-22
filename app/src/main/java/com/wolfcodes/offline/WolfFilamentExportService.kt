package com.wolfcodes.offline

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Renders one Filament shot to MP4 in the background, as a foreground service.
 *
 * R-11.10: the export runs in the background without blocking the interface, with a
 * foreground service and a progress notification. Until this existed the Filament render path
 * lived only in the instrumentation tests, so the app itself could not render a shot with the
 * engine it is built on (Mostafa, 17/12, phase 1).
 *
 * R-11.11 and R-11.15: the notification and the checkpoint file both carry the frame the
 * export has reached, so a failed run resumes from the last safe frame instead of starting
 * over, and cancelling deletes the partial file rather than leaving it behind.
 */
class WolfFilamentExportService : Service() {

    private val cancelled = AtomicBoolean(false)
    @Volatile
    private var worker: Thread? = null
    @Volatile
    private var outputFile: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "WOLF OFFLINE VIDEO",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "تصدير فيلم WOLF OFFLINE VIDEO"
            manager.createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelled.set(true)
            worker?.interrupt()
            return START_NOT_STICKY
        }
        val spec = intent?.let { readSpec(it) } ?: return START_NOT_STICKY
        val plannedFrames = if (spec.frames > 0) spec.frames else spec.durationMs * FPS / 1000
        startForeground(NOTIFICATION_ID, buildNotification(0, plannedFrames, spec.aspectRatio))
        if (worker?.isAlive == true) {
            Log.w(TAG, "an export is already running; this request is ignored")
            return START_NOT_STICKY
        }
        val thread = Thread({ runExport(spec) }, "wolf-filament-export-service")
        worker = thread
        thread.start()
        return START_NOT_STICKY
    }

    private fun runExport(spec: ExportSpec) {
        val checkpoint = File(cacheDir, "filament-export-$CHANNEL_ID.json")
        val outputDir = File(getExternalFilesDir(null) ?: filesDir, "")
        outputDir.mkdirs()
        // The checkpoint is the run's own progress record; the frames it names are really
        // inside the partial file, and the exporter counts that file before it renders
        // anything, so a stale checkpoint can never make a run skip frames it never made.
        val previousFrame = readCheckpointFrame(checkpoint, spec)
        if (previousFrame > 0) {
            Log.i(TAG, "استئناف من الإطار $previousFrame للسقطة ${spec.shotId}")
            updateNotification(previousFrame, plannedFramesFor(spec), spec.aspectRatio)
        }
        try {
            val result = WolfFilamentShotExporter.export(
                context = this,
                outputDir = outputDir,
                spec = spec.toShotSpec(),
                fps = FPS,
                onProgress = { frame, total ->
                    if (cancelled.get()) throw CancellationException()
                    writeCheckpoint(checkpoint, spec, frame, total, result = null)
                    updateNotification(frame, total, spec.aspectRatio)
                }
            )
            outputFile = result.file
            writeCheckpoint(checkpoint, spec, result.frameCount, result.frameCount, result.file)
            notifyFinished(
                "خلص تصدير اللقطة",
                "${result.frameCount} إطار · ${result.width}×${result.height} · ${result.file.name}"
            )
        } catch (cancelledExport: CancellationException) {
            outputFile?.delete()
            // The resumable prefix goes with it: a cancelled shot leaves nothing behind,
            // not even the frames it had rendered (R-11.11).
            WolfFilamentShotExporter.partialFile(this, spec.shotId, spec.aspectRatio).delete()
            File(outputDir, "").listFiles()?.forEach { file ->
                if (file.name.startsWith("WOLF_${spec.seriesNumber}_") && file.length() == 0L) file.delete()
            }
            checkpoint.delete()
            notifyFinished("اتلغى التصدير", "الملف الناقص اتمسح")
        } catch (failure: Throwable) {
            // The checkpoint survives on purpose: the next run resumes from the last frame it
            // recorded instead of rendering the shot from the beginning (R-11.15).
            notifyFinished("التصدير وقف", failure.message ?: failure.javaClass.simpleName)
            Log.e(TAG, "export failed", failure)
        } finally {
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    private fun plannedFramesFor(spec: ExportSpec): Int =
        if (spec.frames > 0) spec.frames else spec.durationMs * FPS / 1000

    /** The frame the last run of this same shot recorded, or 0 when there is no such record. */
    private fun readCheckpointFrame(file: File, spec: ExportSpec): Int {
        if (!file.exists()) return 0
        return runCatching {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            if (json.optString("shotId") != spec.shotId) return 0
            json.optInt("frameReached", 0)
        }.getOrDefault(0)
    }

    private fun writeCheckpoint(
        file: File,
        spec: ExportSpec,
        frame: Int,
        total: Int,
        result: File?
    ) {
        val json = JSONObject()
            .put("shotId", spec.shotId)
            .put("clipId", spec.clipId)
            .put("entityId", spec.entityId)
            .put("seriesNumber", spec.seriesNumber)
            .put("aspectRatio", spec.aspectRatio)
            .put("frames", total)
            .put("frameReached", frame)
            .put("fps", FPS)
            .put("updatedAtMs", System.currentTimeMillis())
            .put("output", result?.absolutePath ?: "")
        file.writeText(json.toString(), Charsets.UTF_8)
    }

    private fun buildNotification(frame: Int, total: Int, aspectRatio: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("WOLF OFFLINE VIDEO")
            .setContentText("رندر اللقطة $aspectRatio · إطار $frame من $total")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setProgress(total.coerceAtLeast(1), frame, false)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(frame: Int, total: Int, aspectRatio: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(frame, total, aspectRatio))
    }

    private fun notifyFinished(title: String, text: String) {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        getSystemService(NotificationManager::class.java).notify(
            NOTIFICATION_ID,
            builder
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setAutoCancel(true)
                .build()
        )
    }

    private class CancellationException : RuntimeException("cancelled")

    /** Everything the service needs to render one shot, carried in the intent. */
    private data class ExportSpec(
        val shotId: String,
        val clipId: String,
        val entityId: String,
        val seriesNumber: Int,
        val aspectRatio: String,
        val frames: Int,
        val durationMs: Int,
        val seed: Long,
        val locationId: String,
        val entityAsset: String,
        val entityScale: Float
    ) {
        fun toShotSpec() = WolfFilamentShotExporter.ShotSpec(
            shotId = shotId,
            clipId = clipId,
            entityId = entityId,
            seriesNumber = seriesNumber,
            shotRevealLevel = 1,
            cameraMovement = "push-in",
            durationMs = durationMs,
            seed = seed,
            aspectRatio = aspectRatio,
            frames = frames,
            locationId = locationId,
            entityAsset = entityAsset,
            entityScale = entityScale
        )
    }

    companion object {
        private const val TAG = "WolfFilamentExport"
        private const val CHANNEL_ID = "wolf-filament-export"
        private const val NOTIFICATION_ID = 0x5701
        const val ACTION_START = "com.wolfcodes.offline.action.FILAMENT_EXPORT"
        const val ACTION_CANCEL = "com.wolfcodes.offline.action.FILAMENT_EXPORT_CANCEL"
        const val FPS = 24

        /** Starts one shot's export. The caller owns nothing after this returns. */
        fun start(
            context: Context,
            shotId: String,
            clipId: String,
            entityId: String,
            seriesNumber: Int,
            aspectRatio: String,
            frames: Int,
            durationMs: Int,
            seed: Long,
            locationId: String,
            entityAsset: String,
            entityScale: Float
        ) {
            val intent = Intent(context, WolfFilamentExportService::class.java).apply {
                action = ACTION_START
                putExtra("shotId", shotId)
                putExtra("clipId", clipId)
                putExtra("entityId", entityId)
                putExtra("seriesNumber", seriesNumber)
                putExtra("aspectRatio", aspectRatio)
                putExtra("frames", frames)
                putExtra("durationMs", durationMs)
                putExtra("seed", seed)
                putExtra("locationId", locationId)
                putExtra("entityAsset", entityAsset)
                putExtra("entityScale", entityScale.toDouble())
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** Cancels a running export; the partial file is deleted (R-11.11). */
        fun cancel(context: Context) {
            context.startService(
                Intent(context, WolfFilamentExportService::class.java).apply {
                    action = ACTION_CANCEL
                }
            )
        }

        private fun readSpec(intent: Intent): ExportSpec? {
            val shotId = intent.getStringExtra("shotId") ?: return null
            return ExportSpec(
                shotId = shotId,
                clipId = intent.getStringExtra("clipId") ?: "walk",
                entityId = intent.getStringExtra("entityId") ?: "entity-01",
                seriesNumber = intent.getIntExtra("seriesNumber", 1),
                aspectRatio = intent.getStringExtra("aspectRatio") ?: "16:9",
                frames = intent.getIntExtra("frames", 0),
                durationMs = intent.getIntExtra("durationMs", 2000),
                seed = intent.getLongExtra("seed", 0L),
                locationId = intent.getStringExtra("locationId")
                    ?: WolfFilamentShotExporter.DEFAULT_LOCATION_ID,
                entityAsset = intent.getStringExtra("entityAsset") ?: "",
                entityScale = intent.getDoubleExtra("entityScale", 0.35).toFloat()
            )
        }
    }
}
