package com.vishal.sfxeditor

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.Executors

/**
 * Rock-solid, crash-free MP4 Exporter:
 * Stage 1 (0-50%, background thread): OfflineAudioMixer pre-mixes all linked, unmuted SFX/Music
 *         into ONE single 48kHz Stereo WAV track (gracefully skipping any missing SFX!).
 * Stage 2 (50-98%, Media3 Transformer): Combines the original Video + at most 1 pre-mixed WAV track.
 *         Never spawns 40+ decoders, never runs out of memory, never crashes on missing assets!
 * Stage 3 (98-100%, background thread): Copies final MP4 to user's chosen URI and deletes all temp files.
 */
@OptIn(UnstableApi::class)
class TimelineExporter(private val context: Context) {

    interface Callback {
        fun onProgress(percent: Int, stageLabel: String)
        fun onComplete(summary: String)
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var cancelled = false

    @Volatile
    private var activeMixer: OfflineAudioMixer? = null

    private var transformer: Transformer? = null
    private var tempWavFile: File? = null
    private var tempOutputMp4: File? = null
    private var progressRunnable: Runnable? = null

    fun exportToUri(
        project: SfxProject,
        videoUri: Uri,
        destinationUri: Uri,
        callback: Callback
    ) {
        if (transformer != null || activeMixer != null) {
            callback.onError("An export is already running")
            return
        }

        cancelled = false
        cleanupFiles()

        ioExecutor.execute {
            try {
                emitProgress(callback, 2, "Preparing audio mix...")

                val mixer = OfflineAudioMixer(appContext)
                activeMixer = mixer

                val mixResult = mixer.mixProjectToWav(project) { mixPct ->
                    val scaled = 2 + (mixPct * 48) / 100
                    emitProgress(
                        callback,
                        scaled.coerceIn(2, 50),
                        "Mixing SFX & music (${mixPct}%)..."
                    )
                }
                activeMixer = null
                tempWavFile = mixResult.wavFile

                if (cancelled) {
                    cleanupFiles()
                    emitError(callback, "Export cancelled")
                    return@execute
                }

                // Start Media3 Transformer on Main Thread (Media3 requirement)
                mainHandler.post {
                    if (cancelled) {
                        cleanupFiles()
                        callback.onError("Export cancelled")
                        return@post
                    }
                    startMedia3Render(
                        project = project,
                        videoUri = videoUri,
                        mixedWav = mixResult.wavFile,
                        mixResult = mixResult,
                        destinationUri = destinationUri,
                        callback = callback
                    )
                }
            } catch (e: InterruptedException) {
                activeMixer = null
                cleanupFiles()
                emitError(callback, "Export cancelled")
            } catch (e: Throwable) {
                activeMixer = null
                cleanupFiles()
                emitError(callback, e.message ?: "Audio mixing failed")
            }
        }
    }

    private fun startMedia3Render(
        project: SfxProject,
        videoUri: Uri,
        mixedWav: File?,
        mixResult: OfflineAudioMixer.MixResult,
        destinationUri: Uri,
        callback: Callback
    ) {
        try {
            val videoItem = EditedMediaItem.Builder(MediaItem.fromUri(videoUri))
                .setRemoveAudio(!project.preserveOriginalAudio)
                .build()

            val sequences = mutableListOf(
                EditedMediaItemSequence.withAudioAndVideoFrom(listOf(videoItem))
            )

            if (mixedWav != null && mixedWav.exists() && mixedWav.length() > 44L) {
                val audioItem = EditedMediaItem.Builder(
                    MediaItem.fromUri(Uri.fromFile(mixedWav))
                ).build()
                sequences += EditedMediaItemSequence.withAudioFrom(listOf(audioItem))
            }

            val composition = Composition.Builder(sequences).build()
            val output = File(
                appContext.cacheDir,
                "SFX_Final_${System.currentTimeMillis()}.mp4"
            )
            tempOutputMp4 = output

            val progressHolder = ProgressHolder()
            val builtTransformer = Transformer.Builder(appContext)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(
                        composition: Composition,
                        exportResult: ExportResult
                    ) {
                        stopProgressPolling()
                        transformer = null
                        val completedFile = tempOutputMp4
                        if (completedFile == null || !completedFile.exists() || completedFile.length() <= 0L) {
                            cleanupFiles()
                            callback.onError("Render finished but output file is empty")
                            return
                        }

                        // Copy to user's chosen document URI on IO thread and clean up cache
                        ioExecutor.execute {
                            try {
                                emitProgress(callback, 98, "Saving final MP4...")
                                appContext.contentResolver.openOutputStream(destinationUri)?.use { out ->
                                    FileInputStream(completedFile).use { input ->
                                        input.copyTo(out, 64 * 1024)
                                    }
                                } ?: error("Could not open save destination")

                                cleanupFiles()
                                val summary = buildString {
                                    append("Export complete! ")
                                    append("${mixResult.mixedEvents} SFX/music mixed")
                                    if (mixResult.skippedEvents > 0) {
                                        append(" · ${mixResult.skippedEvents} missing skipped")
                                    }
                                }
                                mainHandler.post {
                                    callback.onProgress(100, "Complete")
                                    callback.onComplete(summary)
                                }
                            } catch (e: Exception) {
                                cleanupFiles()
                                emitError(callback, "Save failed: ${e.message}")
                            }
                        }
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        stopProgressPolling()
                        transformer = null
                        cleanupFiles()
                        callback.onError(
                            exportException.message ?: "Video render failed (code ${exportException.errorCode})"
                        )
                    }
                })
                .build()

            transformer = builtTransformer
            builtTransformer.start(composition, output.absolutePath)
            callback.onProgress(52, "Rendering MP4 video...")

            val poller = object : Runnable {
                override fun run() {
                    val active = transformer ?: return
                    val state = active.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        val renderPct = progressHolder.progress.coerceIn(0, 100)
                        val totalPct = 50 + (renderPct * 47) / 100
                        callback.onProgress(totalPct.coerceIn(50, 97), "Rendering MP4 (${renderPct}%)...")
                    }
                    mainHandler.postDelayed(this, 150L)
                }
            }
            progressRunnable = poller
            mainHandler.postDelayed(poller, 150L)
        } catch (e: Exception) {
            stopProgressPolling()
            transformer = null
            cleanupFiles()
            callback.onError(e.message ?: "Could not start MP4 render")
        }
    }

    fun cancel() {
        cancelled = true
        activeMixer?.cancel()
        activeMixer = null
        mainHandler.post {
            stopProgressPolling()
            runCatching { transformer?.cancel() }
            transformer = null
            cleanupFiles()
        }
    }

    private fun stopProgressPolling() {
        progressRunnable?.let { mainHandler.removeCallbacks(it) }
        progressRunnable = null
    }

    private fun cleanupFiles() {
        runCatching { tempWavFile?.delete() }
        tempWavFile = null
        runCatching { tempOutputMp4?.delete() }
        tempOutputMp4 = null
    }

    private fun emitProgress(callback: Callback, percent: Int, label: String) {
        mainHandler.post { callback.onProgress(percent, label) }
    }

    private fun emitError(callback: Callback, message: String) {
        mainHandler.post { callback.onError(message) }
    }
}
