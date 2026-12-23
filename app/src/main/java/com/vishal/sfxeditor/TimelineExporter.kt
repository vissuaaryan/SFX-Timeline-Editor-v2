package com.vishal.sfxeditor

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.DefaultGainProvider
import androidx.media3.common.audio.GainProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.concurrent.Executors

/**
 * v3.0 PRO Rock-Solid Exporter:
 * - Exports Final MP4 to Gallery (Movies/SFX Studio) OR any user-chosen URI
 * - Exports Separate Master Audio (.wav) or Stems (SFX Only / Music Only) in ~2 seconds
 * - Never blocks or crashes when SFX are missing
 * - Applies Original Voiceover volume gain on the video track
 * - Auto-retry fallback if hardware encoder rejects a format
 * - Returns detailed Post-Export Audio Report (Peak dB, mixed/skipped cues, render time)
 */
@OptIn(UnstableApi::class)
class TimelineExporter(private val context: Context) {

    interface Callback {
        fun onProgress(percent: Int, stageLabel: String)
        fun onComplete(report: String, savedUri: Uri?)
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    @Volatile private var cancelled = false
    @Volatile private var activeMixer: OfflineAudioMixer? = null

    private var transformer: Transformer? = null
    private var tempWavFile: File? = null
    private var tempOutputMp4: File? = null
    private var progressRunnable: Runnable? = null

    /**
     * Export Master Audio Only (.wav) or Stems (SFX Only / Music Only) in ~2 seconds!
     */
    fun exportAudioWavToUri(
        project: SfxProject,
        videoUri: Uri?,
        destinationUri: Uri,
        stemMode: OfflineAudioMixer.StemMode = OfflineAudioMixer.StemMode.ALL,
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
                emitProgress(callback, 5, "Mixing master audio WAV...")
                val mixer = OfflineAudioMixer(appContext)
                activeMixer = mixer
                val mixResult = mixer.mixProjectToWav(
                    project = project,
                    videoUri = videoUri,
                    stemMode = stemMode,
                    outputPrefix = "sfx_stem_${stemMode.name.lowercase()}"
                ) { pct ->
                    emitProgress(callback, (5 + pct * 85 / 100).coerceIn(5, 90), "Mixing WAV (${pct}%)...")
                }
                activeMixer = null
                val wav = mixResult.wavFile
                tempWavFile = wav

                if (cancelled) {
                    cleanupFiles()
                    emitError(callback, "Export cancelled")
                    return@execute
                }
                if (wav == null || !wav.exists()) {
                    cleanupFiles()
                    emitError(callback, "No linked audio cues to export in this stem")
                    return@execute
                }

                emitProgress(callback, 94, "Saving WAV file...")
                appContext.contentResolver.openOutputStream(destinationUri)?.use { out ->
                    FileInputStream(wav).use { input -> input.copyTo(out, 64 * 1024) }
                } ?: error("Could not open save destination")

                cleanupFiles()
                val report = buildReport("WAV Exported", mixResult)
                mainHandler.post {
                    callback.onProgress(100, "Complete")
                    callback.onComplete(report, destinationUri)
                }
            } catch (e: InterruptedException) {
                activeMixer = null
                cleanupFiles()
                emitError(callback, "Export cancelled")
            } catch (e: Throwable) {
                activeMixer = null
                cleanupFiles()
                emitError(callback, e.message ?: "WAV export failed")
            }
        }
    }

    /**
     * Export Final MP4 either directly to Gallery (destinationUri == null) or to a chosen URI.
     */
    fun exportMp4(
        project: SfxProject,
        videoUri: Uri,
        destinationUri: Uri?, // null = Save directly to Gallery (Movies/SFX Studio)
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
                val startTime = System.currentTimeMillis()
                emitProgress(callback, 2, "Running Pro DSP Audio Mix...")

                val mixer = OfflineAudioMixer(appContext)
                activeMixer = mixer
                val mixResult = mixer.mixProjectToWav(
                    project = project,
                    videoUri = videoUri,
                    stemMode = OfflineAudioMixer.StemMode.ALL
                ) { mixPct ->
                    val scaled = 2 + (mixPct * 48) / 100
                    emitProgress(callback, scaled.coerceIn(2, 50), "DSP Mixing (${mixPct}%)...")
                }
                activeMixer = null
                tempWavFile = mixResult.wavFile

                if (cancelled) {
                    cleanupFiles()
                    emitError(callback, "Export cancelled")
                    return@execute
                }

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
                        totalStartMs = startTime,
                        isRetryFallback = false,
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
        destinationUri: Uri?,
        totalStartMs: Long,
        isRetryFallback: Boolean,
        callback: Callback
    ) {
        try {
            val videoBuilder = EditedMediaItem.Builder(MediaItem.fromUri(videoUri))
                .setRemoveAudio(!project.preserveOriginalAudio)

            if (project.preserveOriginalAudio && kotlin.math.abs(project.originalAudioVolume - 1.0f) > 0.02f) {
                val gainProc = GainProcessor(
                    DefaultGainProvider.Builder(project.originalAudioVolume.coerceIn(0f, 2f)).build()
                )
                videoBuilder.setEffects(Effects(listOf(gainProc), emptyList()))
            }

            val sequences = mutableListOf(
                EditedMediaItemSequence.withAudioAndVideoFrom(listOf(videoBuilder.build()))
            )

            if (mixedWav != null && mixedWav.exists() && mixedWav.length() > 44L) {
                val audioItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(mixedWav))).build()
                sequences += EditedMediaItemSequence.withAudioFrom(listOf(audioItem))
            }

            val composition = Composition.Builder(sequences).build()
            val output = File(appContext.cacheDir, "SFX_Final_${System.currentTimeMillis()}.mp4")
            tempOutputMp4 = output

            val progressHolder = ProgressHolder()
            val builder = Transformer.Builder(appContext)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)

            if (!isRetryFallback) {
                builder.setVideoMimeType(MimeTypes.VIDEO_H264)
            }

            val builtTransformer = builder
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        stopProgressPolling()
                        transformer = null
                        val completedFile = tempOutputMp4
                        if (completedFile == null || !completedFile.exists() || completedFile.length() <= 0L) {
                            cleanupFiles()
                            callback.onError("Render finished but output file is empty")
                            return
                        }

                        ioExecutor.execute {
                            try {
                                emitProgress(callback, 97, "Saving MP4...")
                                val savedUri = if (destinationUri != null) {
                                    appContext.contentResolver.openOutputStream(destinationUri)?.use { out ->
                                        FileInputStream(completedFile).use { input -> input.copyTo(out, 64 * 1024) }
                                    } ?: error("Could not open save destination")
                                    destinationUri
                                } else {
                                    saveMp4ToGallery(completedFile, project.name)
                                }

                                cleanupFiles()
                                val totalSec = (System.currentTimeMillis() - totalStartMs) / 1000.0
                                val loc = if (destinationUri == null) "Saved to Gallery (Movies/SFX Studio)" else "MP4 Saved"
                                val report = buildReport(loc, mixResult, totalSec)
                                mainHandler.post {
                                    callback.onProgress(100, "Complete")
                                    callback.onComplete(report, savedUri)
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
                        tempOutputMp4?.delete()
                        tempOutputMp4 = null

                        // Auto-Retry Fallback if hardware H264 preset failed on first attempt!
                        if (!isRetryFallback && !cancelled) {
                            callback.onProgress(52, "Retrying with safe codec...")
                            startMedia3Render(
                                project = project,
                                videoUri = videoUri,
                                mixedWav = mixedWav,
                                mixResult = mixResult,
                                destinationUri = destinationUri,
                                totalStartMs = totalStartMs,
                                isRetryFallback = true,
                                callback = callback
                            )
                            return
                        }

                        cleanupFiles()
                        callback.onError(
                            exportException.message ?: "Video render failed (code ${exportException.errorCode})"
                        )
                    }
                })
                .build()

            transformer = builtTransformer
            builtTransformer.start(composition, output.absolutePath)
            callback.onProgress(52, "Rendering MP4...")

            val poller = object : Runnable {
                override fun run() {
                    val active = transformer ?: return
                    val state = active.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        val renderPct = progressHolder.progress.coerceIn(0, 100)
                        val totalPct = 50 + (renderPct * 46) / 100
                        callback.onProgress(totalPct.coerceIn(50, 96), "Rendering MP4 (${renderPct}%)...")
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

    private fun saveMp4ToGallery(sourceFile: File, projectName: String): Uri {
        val safeName = projectName.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(28).ifBlank { "SFX_Mix" }
        val fileName = "${safeName}_${System.currentTimeMillis()}.mp4"
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/SFX Studio")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create Gallery entry")
        resolver.openOutputStream(uri)?.use { out ->
            FileInputStream(sourceFile).use { input -> input.copyTo(out, 64 * 1024) }
        } ?: error("Could not write to Gallery")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        return uri
    }

    private fun buildReport(
        prefix: String,
        mix: OfflineAudioMixer.MixResult,
        totalSec: Double? = null
    ): String {
        val peakStr = String.format(Locale.US, "%.1f dB", mix.peakDb)
        val timeStr = totalSec?.let { String.format(Locale.US, " · %.1fs", it) } ?: ""
        val skipStr = if (mix.skippedEvents > 0) " · ${mix.skippedEvents} missing skipped" else ""
        return "$prefix · ${mix.mixedEvents} cues · Peak $peakStr$skipStr$timeStr"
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
