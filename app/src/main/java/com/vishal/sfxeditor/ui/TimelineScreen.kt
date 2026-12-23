package com.vishal.sfxeditor.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.vishal.sfxeditor.AssetSlot
import com.vishal.sfxeditor.AudioEvent
import com.vishal.sfxeditor.OfflineAudioMixer
import com.vishal.sfxeditor.SfxProject
import com.vishal.sfxeditor.QualityControlEngine
import com.vishal.sfxeditor.data.AudioPreviewController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs

@OptIn(UnstableApi::class)
@Composable
fun TimelineScreen(
    modifier: Modifier,
    ctx: Context,
    project: SfxProject?,
    video: Uri?,
    videoName: String,
    assets: List<AssetSlot>,
    events: List<AudioEvent>,
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onUpdateProject: (SfxProject) -> Unit,
    onEventsChanged: (List<AudioEvent>) -> Unit,
    onAddManualCue: (Long) -> Unit,
    onReplaceFromLibrary: (String) -> Unit,
    onPickVideo: () -> Unit,
    onAutoMatchLibrary: () -> Unit,
    onSmartFillMissing: () -> Unit,
    onBulkPickAudio: () -> Unit,
    onPickSingleAudio: (String) -> Unit,
    exporting: Boolean,
    exportProgress: Float,
    exportStage: String,
    lastExportedUri: Uri?,
    onExportGalleryMp4: () -> Unit,
    onExportCustomMp4: () -> Unit,
    onExportMasterWav: (OfflineAudioMixer.StemMode) -> Unit,
    onExportCsvCueSheet: () -> Unit,
    aiApiEnabled: Boolean,
    aiCoachAdvice: String?,
    aiCoachLoading: Boolean,
    onAskAiMixCoach: (String) -> Unit,
    onAutoFixQc: () -> Unit,
    onCancelExport: () -> Unit,
    activeSavedId: String?,
    onSaveProject: () -> Unit,
    status: String
) {
    val haptic = LocalHapticFeedback.current

    // CapCut-style Dual-ExoPlayer Real-Time Sync Preview (Video + Live Mixed SFX WAV)
    val videoPlayer = remember(video) {
        if (video == null) null
        else ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(video))
            prepare()
        }
    }
    val sfxMixPlayer = remember(ctx) { ExoPlayer.Builder(ctx).build() }
    val sfxAudition = remember(ctx) { AudioPreviewController(ctx) }

    var isPreviewPlaying by remember { mutableStateOf(false) }
    var playheadMs by remember { mutableLongStateOf(0L) }
    var abSfxEnabled by remember { mutableStateOf(true) }
    var previewSpeed by remember { mutableFloatStateOf(1.0f) }
    var rippleEdit by remember { mutableStateOf(false) }
    var showQcDialog by remember { mutableStateOf(false) }
    var frameTimecode by remember { mutableStateOf(false) }
    var loopActiveCue by remember { mutableStateOf(false) }
    var markersMs by remember { mutableStateOf<List<Long>>(emptyList()) }
    var rebuildingMix by remember { mutableStateOf(false) }
    var previewMixFile by remember { mutableStateOf<File?>(null) }

    var playingEventId by remember { mutableStateOf<String?>(null) }
    var isAuditionPlaying by remember { mutableStateOf(false) }

    DisposableEffect(videoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                isPreviewPlaying = isPlaying
                if (isPlaying) {
                    val pos = videoPlayer?.currentPosition ?: 0L
                    if (previewMixFile != null) {
                        sfxMixPlayer.seekTo(pos)
                        sfxMixPlayer.play()
                    }
                } else {
                    sfxMixPlayer.pause()
                }
            }
        }
        videoPlayer?.addListener(listener)
        onDispose {
            videoPlayer?.removeListener(listener)
            videoPlayer?.release()
        }
    }

    DisposableEffect(sfxMixPlayer) {
        onDispose {
            sfxMixPlayer.release()
            previewMixFile?.delete()
        }
    }

    DisposableEffect(sfxAudition) {
        sfxAudition.onPlaybackStateChanged = { playing ->
            isAuditionPlaying = playing
            if (!playing) playingEventId = null
        }
        onDispose { sfxAudition.release() }
    }

    // Apply live A/B and original audio volume immediately (0ms latency)
    LaunchedEffect(abSfxEnabled, previewSpeed, project?.preserveOriginalAudio, project?.originalAudioVolume) {
        sfxMixPlayer.volume = if (abSfxEnabled) 1f else 0f
        sfxMixPlayer.setPlaybackSpeed(previewSpeed)
        videoPlayer?.setPlaybackSpeed(previewSpeed)
        videoPlayer?.volume = if (project?.preserveOriginalAudio == false) 0f
        else (project?.originalAudioVolume ?: 1f).coerceIn(0f, 1f)
    }

    // Real-Time Debounced Live Preview Mix Rebuilder (~150ms using cached PCM files!)
    LaunchedEffect(project, assets, events) {
        val p = project ?: return@LaunchedEffect
        val hasLinked = assets.any { it.uri != null }
        if (!hasLinked) {
            sfxMixPlayer.stop()
            previewMixFile?.delete()
            previewMixFile = null
            return@LaunchedEffect
        }
        delay(260L)
        rebuildingMix = true
        val mixRes = withContext(Dispatchers.IO) {
            runCatching {
                OfflineAudioMixer(ctx).mixProjectToWav(
                    project = p.copy(assets = assets, events = events),
                    videoUri = video,
                    outputPrefix = "sfx_live_preview",
                    fastPreviewMode = true
                )
            }.getOrNull()
        }
        rebuildingMix = false
        val newWav = mixRes?.wavFile
        if (newWav != null && newWav.exists()) {
            val oldFile = previewMixFile
            previewMixFile = newWav
            val wasPlaying = videoPlayer?.isPlaying == true
            val currentPos = videoPlayer?.currentPosition ?: playheadMs
            sfxMixPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(newWav)))
            sfxMixPlayer.prepare()
            sfxMixPlayer.seekTo(currentPos)
            sfxMixPlayer.volume = if (abSfxEnabled) 1f else 0f
            if (wasPlaying) sfxMixPlayer.play()
            oldFile?.delete()
        }
    }

    // 30fps Playhead + Drift Lock Loop (keeps Video & Mixed SFX tightly synced!)
    LaunchedEffect(videoPlayer, isPreviewPlaying) {
        while (isActive && videoPlayer != null) {
            val vPos = videoPlayer.currentPosition.coerceAtLeast(0L)
            playheadMs = vPos
            if (videoPlayer.isPlaying && loopActiveCue) {
                val activeCue = events.firstOrNull { vPos in it.startMs..it.endMs }
                if (activeCue != null && vPos >= activeCue.endMs - 40L) {
                    videoPlayer.seekTo(activeCue.startMs)
                    if (previewMixFile != null) sfxMixPlayer.seekTo(activeCue.startMs)
                }
            }
            if (videoPlayer.isPlaying && previewMixFile != null) {
                val drift = abs(sfxMixPlayer.currentPosition - vPos)
                if (drift > 45L) {
                    sfxMixPlayer.seekTo(vPos)
                }
                if (!sfxMixPlayer.isPlaying && sfxMixPlayer.playbackState == Player.STATE_READY) {
                    sfxMixPlayer.play()
                }
            }
            delay(if (isPreviewPlaying) 33L else 180L)
        }
    }

    fun seekBothTo(ms: Long) {
        val clamped = ms.coerceIn(0L, project?.durationMs ?: 60_000L)
        playheadMs = clamped
        videoPlayer?.seekTo(clamped)
        if (previewMixFile != null) sfxMixPlayer.seekTo(clamped)
    }

    val assetById = remember(assets) { assets.associateBy { it.id } }
    val linkedEventCount = remember(events, assetById) {
        events.count { !it.muted && assetById[it.assetId]?.uri != null }
    }
    val missingEventCount = remember(events, assetById) {
        events.count { !it.muted && assetById[it.assetId]?.uri == null }
    }

    var expandedEventId by remember { mutableStateOf<String?>(null) }
    var showMasterSettings by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }
    var filterMode by remember { mutableStateOf("all") }
    var timelineSearch by remember { mutableStateOf("") }

    val visibleEvents = remember(events, assetById, filterMode, timelineSearch) {
        val q = timelineSearch.trim()
        events.filter { ev ->
            val slot = assetById[ev.assetId]
            val passFilter = when (filterMode) {
                "linked" -> slot?.uri != null
                "missing" -> slot?.uri == null
                "music" -> slot?.type?.contains("music", true) == true
                else -> true
            }
            val passQuery = q.isEmpty() ||
                (slot?.filename?.contains(q, true) == true) ||
                ev.visualAction.contains(q, true) ||
                ev.id.contains(q, true)
            passFilter && passQuery
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. CapCut-Style Real-Time Sync Video Preview + Scrubbable Timeline
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
                    border = BorderStroke(1.dp, StudioColors.BorderSubtle)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Top Studio Toolbar: Undo / Redo / A-B Compare / Pick Video
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onUndo()
                                },
                                enabled = canUndo,
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    Icons.Default.Undo,
                                    contentDescription = "Undo",
                                    tint = if (canUndo) StudioColors.ElectricCyan else StudioColors.TextDim,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onRedo()
                                },
                                enabled = canRedo,
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    Icons.Default.Redo,
                                    contentDescription = "Redo",
                                    tint = if (canRedo) StudioColors.ElectricCyan else StudioColors.TextDim,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            FilterChip(
                                selected = abSfxEnabled,
                                onClick = { abSfxEnabled = !abSfxEnabled },
                                label = {
                                    Text(
                                        if (abSfxEnabled) "A/B: SFX ON" else "A/B: ORIG",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            )

                            Spacer(Modifier.weight(1f))

                            if (rebuildingMix) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = StudioColors.NeonPink
                                )
                                Spacer(Modifier.width(4.dp))
                            }

                            TextButton(
                                onClick = onPickVideo,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    if (video == null) "Pick Video" else "Video",
                                    fontSize = 11.sp,
                                    color = StudioColors.NeonPinkSoft
                                )
                            }
                        }

                        // Video Viewport
                        if (videoPlayer != null) {
                            AndroidView(
                                factory = {
                                    PlayerView(it).apply {
                                        player = videoPlayer
                                        useController = false // Custom CapCut transport bar below!
                                    }
                                },
                                update = { it.player = videoPlayer },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(185.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        if (videoPlayer.isPlaying) videoPlayer.pause() else videoPlayer.play()
                                    }
                            )

                            // CapCut-Style Transport Controls (Play/Pause + Live Timecode + Add Cue at Playhead)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = { seekBothTo(0L) },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(Icons.Default.SkipPrevious, contentDescription = "Start", tint = StudioColors.TextSecondary)
                                    }
                                    IconButton(
                                        onClick = {
                                            if (videoPlayer.isPlaying) {
                                                videoPlayer.pause()
                                            } else {
                                                if (videoPlayer.playbackState == Player.STATE_ENDED) seekBothTo(0L)
                                                videoPlayer.play()
                                            }
                                        },
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Icon(
                                            if (isPreviewPlaying) Icons.Default.PauseCircle else Icons.Default.PlayCircle,
                                            contentDescription = "Play/Pause",
                                            tint = StudioColors.NeonPink,
                                            modifier = Modifier.size(34.dp)
                                        )
                                    }
                                    Text(
                                        "${formatTimecode(playheadMs, project?.fps ?: 30.0, frameTimecode)} / ${formatTimecode(project?.durationMs ?: videoPlayer.duration.coerceAtLeast(0L), project?.fps ?: 30.0, frameTimecode)}",
                                        color = StudioColors.TextPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.clickable { frameTimecode = !frameTimecode }
                                    )
                                    IconButton(
                                        onClick = { loopActiveCue = !loopActiveCue },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Repeat,
                                            contentDescription = "Loop Cue",
                                            tint = if (loopActiveCue) StudioColors.AmberWarn else StudioColors.TextDim,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { markersMs = (markersMs + playheadMs).distinct().sorted() },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.BookmarkAdd,
                                            contentDescription = "Add Marker",
                                            tint = StudioColors.AmberWarn,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }

                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        onClick = {
                                            previewSpeed = when {
                                                previewSpeed < 0.8f -> 1.0f
                                                previewSpeed < 1.2f -> 1.5f
                                                else -> 0.5f
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text("${previewSpeed}x", fontSize = 11.sp, color = StudioColors.ElectricCyan, fontWeight = FontWeight.Bold)
                                    }
                                    if (project != null) {
                                        IconButton(
                                            onClick = {
                                                val target = events.firstOrNull { playheadMs in (it.startMs + 80L)..(it.endMs - 80L) }
                                                if (target != null) {
                                                    val left = target.copy(endMs = playheadMs, durationMs = playheadMs - target.startMs, fadeOutMs = minOf(target.fadeOutMs, (playheadMs - target.startMs) / 2))
                                                    val right = target.copy(
                                                        id = "${target.id}_R_${System.currentTimeMillis() % 1000}",
                                                        startMs = playheadMs,
                                                        durationMs = target.endMs - playheadMs,
                                                        trimStartMs = target.trimStartMs + (playheadMs - target.startMs),
                                                        fadeInMs = minOf(target.fadeInMs, (target.endMs - playheadMs) / 2)
                                                    )
                                                    onEventsChanged((events.filterNot { it.id == target.id } + left + right).sortedBy { it.startMs })
                                                }
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Default.ContentCut, contentDescription = "Split at Playhead", tint = StudioColors.Lavender, modifier = Modifier.size(17.dp))
                                        }
                                        FilledTonalButton(
                                            onClick = { onAddManualCue(playheadMs) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(2.dp))
                                            Text("Add", fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(110.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(StudioColors.SurfaceElevated)
                                    .clickable { onPickVideo() },
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.VideoCall, contentDescription = null, tint = StudioColors.NeonPink, modifier = Modifier.size(32.dp))
                                    Text("Tap to Select Source Video", color = StudioColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }

                        // CapCut-Style Interactive Scrubbable Visual Timeline with Moving Playhead!
                        if (project != null) {
                            CapCutScrubTimeline(
                                durationMs = project.durationMs,
                                playheadMs = playheadMs,
                                events = events,
                                assetById = assetById,
                                markersMs = markersMs,
                                onSeek = { seekBothTo(it) }
                            )
                        }
                    }
                }
            }

            if (project == null) {
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
                        border = BorderStroke(1.dp, StudioColors.AmberWarn.copy(alpha = 0.4f))
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = StudioColors.AmberWarn)
                            Text("Go to 'Code' tab to paste your AI JSON timeline first.", color = StudioColors.TextPrimary, fontSize = 13.sp)
                        }
                    }
                }
            } else {
                // 2. Pro Quick-Action Strip (Smart Fill, Auto-Match, Global Sync Shift, Master Mix)
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
                        border = BorderStroke(1.dp, StudioColors.BorderSubtle)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    project.name,
                                    color = StudioColors.TextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                StatusPill("$linkedEventCount Linked", StudioColors.ElectricCyan)
                                if (missingEventCount > 0) {
                                    Spacer(Modifier.width(5.dp))
                                    StatusPill("$missingEventCount Missing", StudioColors.AmberWarn)
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onAutoMatchLibrary,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Auto-Match", fontSize = 11.sp)
                                }
                                if (missingEventCount > 0) {
                                    Button(
                                        onClick = onSmartFillMissing,
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Smart Fill ($missingEventCount)", fontSize = 11.sp)
                                    }
                                }
                                OutlinedButton(
                                    onClick = onBulkPickAudio,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text("Bulk Pick", fontSize = 11.sp)
                                }
                                OutlinedButton(
                                    onClick = { showMasterSettings = !showMasterSettings },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Master DSP", fontSize = 11.sp)
                                }
                                OutlinedButton(
                                    onClick = { showQcDialog = true },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(14.dp), tint = StudioColors.SuccessGreen)
                                    Spacer(Modifier.width(4.dp))
                                    Text("QC & AI", fontSize = 11.sp)
                                }
                                FilterChip(
                                    selected = rippleEdit,
                                    onClick = { rippleEdit = !rippleEdit },
                                    label = { Text("Ripple", fontSize = 10.sp) }
                                )
                            }

                            // Expandable Pro Master DSP + Presets + Global Sync Offset
                            AnimatedVisibility(visible = showMasterSettings) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(StudioColors.SurfaceElevated)
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("1-TAP MASTER PRESETS", color = StudioColors.ElectricCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        AssistChip(
                                            onClick = {
                                                onUpdateProject(project.copy(masterVolume = 1.1f, musicDucking = true, voiceAwareDucking = true, preventClipping = true, normalizeLufs = true, targetLufs = -14f))
                                            },
                                            label = { Text("Shorts Punchy", fontSize = 10.sp) }
                                        )
                                        AssistChip(
                                            onClick = {
                                                onUpdateProject(project.copy(masterVolume = 0.95f, musicDucking = true, voiceAwareDucking = true, preventClipping = true, normalizeLufs = true, targetLufs = -16f))
                                            },
                                            label = { Text("Documentary Clean", fontSize = 10.sp) }
                                        )
                                        AssistChip(
                                            onClick = {
                                                onUpdateProject(project.copy(masterVolume = 1.2f, musicDucking = true, voiceAwareDucking = false, preventClipping = true, normalizeLufs = true, targetLufs = -13f))
                                            },
                                            label = { Text("Cinema Heavy", fontSize = 10.sp) }
                                        )
                                    }

                                    // Master Feature Toggles
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        FilterChip(selected = project.preserveOriginalAudio, onClick = { onUpdateProject(project.copy(preserveOriginalAudio = !project.preserveOriginalAudio)) }, label = { Text("Orig Voice", fontSize = 10.sp) })
                                        FilterChip(selected = project.voiceAwareDucking, onClick = { onUpdateProject(project.copy(voiceAwareDucking = !project.voiceAwareDucking)) }, label = { Text("Voice Duck", fontSize = 10.sp) })
                                        FilterChip(selected = project.musicDucking, onClick = { onUpdateProject(project.copy(musicDucking = !project.musicDucking)) }, label = { Text("SFX Duck", fontSize = 10.sp) })
                                        FilterChip(selected = project.normalizeLufs, onClick = { onUpdateProject(project.copy(normalizeLufs = !project.normalizeLufs)) }, label = { Text("-14 LUFS", fontSize = 10.sp) })
                                        FilterChip(selected = project.preventClipping, onClick = { onUpdateProject(project.copy(preventClipping = !project.preventClipping)) }, label = { Text("Limiter", fontSize = 10.sp) })
                                        FilterChip(selected = project.monoCheck, onClick = { onUpdateProject(project.copy(monoCheck = !project.monoCheck)) }, label = { Text("Mono Check", fontSize = 10.sp) })
                                    }

                                    // Global Sync Shift (shifts ALL cues together!)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text("Global Sync:", color = StudioColors.TextSecondary, fontSize = 11.sp)
                                        listOf(-100L to "-100ms", -25L to "-25ms", 25L to "+25ms", 100L to "+100ms").forEach { (d, lbl) ->
                                            OutlinedButton(
                                                onClick = {
                                                    onEventsChanged(
                                                        events.map { ev ->
                                                            val ns = (ev.startMs + d).coerceIn(0L, (project.durationMs - ev.durationMs).coerceAtLeast(0L))
                                                            val ne = (ns + ev.durationMs).coerceAtMost(project.durationMs)
                                                            ev.copy(startMs = ns, endMs = ne, durationMs = (ne - ns).coerceAtLeast(1L))
                                                        }
                                                    )
                                                },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                                modifier = Modifier.height(26.dp)
                                            ) { Text(lbl, fontSize = 10.sp) }
                                        }
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Voice Vol", color = StudioColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.width(68.dp))
                                        Slider(value = project.originalAudioVolume, onValueChange = { onUpdateProject(project.copy(originalAudioVolume = it)) }, valueRange = 0f..1.8f, modifier = Modifier.weight(1f))
                                        Text("${(project.originalAudioVolume * 100).toInt()}%", color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(36.dp))
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("SFX Master", color = StudioColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.width(68.dp))
                                        Slider(value = project.masterVolume, onValueChange = { onUpdateProject(project.copy(masterVolume = it)) }, valueRange = 0f..1.5f, modifier = Modifier.weight(1f))
                                        Text("${(project.masterVolume * 100).toInt()}%", color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(36.dp))
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("End Fade", color = StudioColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.width(68.dp))
                                        Slider(value = project.masterFadeOutMs.toFloat(), onValueChange = { onUpdateProject(project.copy(masterFadeOutMs = it.toLong())) }, valueRange = 0f..minOf(4000f, project.durationMs.toFloat()), modifier = Modifier.weight(1f))
                                        Text("${project.masterFadeOutMs}ms", color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(42.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Filter Pills + Quick Search
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(selected = filterMode == "all", onClick = { filterMode = "all" }, label = { Text("All (${events.size})", fontSize = 11.sp) })
                        FilterChip(selected = filterMode == "linked", onClick = { filterMode = "linked" }, label = { Text("Linked", fontSize = 11.sp) })
                        FilterChip(selected = filterMode == "music", onClick = { filterMode = "music" }, label = { Text("Music", fontSize = 11.sp) })
                        if (missingEventCount > 0) {
                            FilterChip(selected = filterMode == "missing", onClick = { filterMode = "missing" }, label = { Text("Missing ($missingEventCount)", fontSize = 11.sp) })
                        }
                    }
                }

                // 4. UNIFIED SFX + VOLUME + PRO DSP CARDS
                items(visibleEvents, key = { it.id }) { event ->
                    val slot = assetById[event.assetId]
                    val isLinked = slot?.uri != null
                    val isMusic = slot?.type?.contains("music", true) == true
                    val isExpanded = expandedEventId == event.id
                    val isThisAuditioning = playingEventId == event.id && isAuditionPlaying
                    val isActiveAtPlayhead = playheadMs in event.startMs..event.endMs

                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = when {
                                event.muted -> StudioColors.SurfaceElevated
                                isActiveAtPlayhead -> StudioColors.CardHighlight
                                else -> StudioColors.CardGlass
                            }
                        ),
                        border = BorderStroke(
                            if (isActiveAtPlayhead) 1.5.dp else 1.dp,
                            when {
                                isActiveAtPlayhead -> StudioColors.NeonPink
                                event.solo -> StudioColors.ElectricCyan
                                !isLinked -> StudioColors.AmberWarn.copy(alpha = 0.45f)
                                else -> StudioColors.BorderSubtle
                            }
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            // Row 1: SFX Name + Timestamp + Status Pill
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    if (isMusic) Icons.Default.MusicNote else Icons.Default.GraphicEq,
                                    contentDescription = null,
                                    tint = if (isMusic) StudioColors.ElectricCyan else StudioColors.NeonPink,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        slot?.filename ?: event.assetId,
                                        color = if (event.muted) StudioColors.TextDim else StudioColors.TextPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${formatTimeSec(event.startMs)} → ${formatTimeSec(event.endMs)} · L${event.layer}" +
                                            (if (event.reverse) " · REV" else "") +
                                            (if (abs(event.pitch - 1f) > 0.02f) String.format(Locale.US, " · %.2fx", event.pitch) else "") +
                                            (if (event.visualAction.isNotBlank()) " · ${event.visualAction}" else ""),
                                        color = StudioColors.TextSecondary,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                StatusPill(
                                    text = when {
                                        event.muted -> "MUTED"
                                        event.solo -> "SOLO"
                                        isLinked -> "LINKED"
                                        else -> "MISSING"
                                    },
                                    color = when {
                                        event.muted -> StudioColors.TextDim
                                        event.solo -> StudioColors.ElectricCyan
                                        isLinked -> StudioColors.ElectricCyan
                                        else -> StudioColors.AmberWarn
                                    }
                                )
                            }

                            // Row 2 (DIRECTLY BELOW SFX NAME): Volume Slider + Mute
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (event.muted || event.volume <= 0.01f) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                                    contentDescription = "Mute",
                                    tint = if (event.muted) StudioColors.TextDim else StudioColors.NeonPinkSoft,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clickable {
                                            onEventsChanged(events.map { if (it.id == event.id) it.copy(muted = !it.muted) else it })
                                        }
                                )
                                Slider(
                                    value = event.volume,
                                    onValueChange = { v ->
                                        onEventsChanged(events.map { if (it.id == event.id) it.copy(volume = v, muted = false) else it })
                                    },
                                    valueRange = 0f..1.5f,
                                    modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
                                )
                                Text(
                                    "${(event.volume * 100).toInt()}%",
                                    color = StudioColors.TextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.width(38.dp)
                                )
                            }

                            // Row 3: Quick Actions (Hear, Jump, Solo, Swap, Duplicate, Tune)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                if (isLinked && slot?.uri != null) {
                                    TextButton(
                                        onClick = {
                                            if (isThisAuditioning) sfxAudition.pause()
                                            else {
                                                playingEventId = event.id
                                                sfxAudition.playUri(event.id, slot.uri)
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Icon(if (isThisAuditioning) Icons.Default.Pause else Icons.Default.PlayArrow, null, modifier = Modifier.size(15.dp), tint = StudioColors.ElectricCyan)
                                        Text(if (isThisAuditioning) "Stop" else "Hear", fontSize = 11.sp, color = StudioColors.ElectricCyan)
                                    }
                                }

                                TextButton(
                                    onClick = {
                                        seekBothTo(event.startMs)
                                        videoPlayer?.play()
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Icon(Icons.Default.MyLocation, null, modifier = Modifier.size(14.dp), tint = StudioColors.Lavender)
                                    Spacer(Modifier.width(2.dp))
                                    Text("Jump", fontSize = 11.sp, color = StudioColors.Lavender)
                                }

                                TextButton(
                                    onClick = {
                                        onEventsChanged(events.map { if (it.id == event.id) it.copy(solo = !it.solo) else it })
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("S", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = if (event.solo) StudioColors.ElectricCyan else StudioColors.TextDim)
                                }

                                TextButton(
                                    onClick = { onReplaceFromLibrary(event.assetId) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(if (isLinked) "Swap" else "Library", fontSize = 11.sp, color = if (isLinked) StudioColors.TextSecondary else StudioColors.AmberWarn)
                                }

                                TextButton(
                                    onClick = { onPickSingleAudio(event.assetId) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) { Text("File", fontSize = 11.sp, color = StudioColors.TextSecondary) }

                                TextButton(
                                    onClick = {
                                        val dupStart = (event.endMs + 100L).coerceAtMost((project.durationMs - event.durationMs).coerceAtLeast(0L))
                                        val dupEnd = (dupStart + event.durationMs).coerceAtMost(project.durationMs)
                                        val copy = event.copy(
                                            id = "${event.id}_CP_${System.currentTimeMillis() % 1000}",
                                            startMs = dupStart,
                                            endMs = dupEnd,
                                            durationMs = (dupEnd - dupStart).coerceAtLeast(1L)
                                        )
                                        onEventsChanged((events + copy).sortedBy { it.startMs })
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) { Text("Dup", fontSize = 11.sp, color = StudioColors.TextSecondary) }

                                IconButton(
                                    onClick = { expandedEventId = if (isExpanded) null else event.id },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(
                                        if (isExpanded) Icons.Default.ExpandLess else Icons.Default.Tune,
                                        contentDescription = "Pro DSP",
                                        tint = StudioColors.NeonPinkSoft,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            // Row 4: Expandable Pro DSP Fine-Tune Panel
                            AnimatedVisibility(visible = isExpanded) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(StudioColors.SurfaceElevated)
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    // Timing Shift
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("Shift:", color = StudioColors.TextSecondary, fontSize = 10.sp, modifier = Modifier.width(42.dp))
                                        val frameMs = (1000.0 / project.fps.coerceAtLeast(1.0)).toLong().coerceAtLeast(16L)
                                        listOf(-100L to "-100", -frameMs to "-1f", frameMs to "+1f", 100L to "+100").forEach { (d, lbl) ->
                                            OutlinedButton(
                                                onClick = {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    val ns = (event.startMs + d).coerceIn(0L, (project.durationMs - event.durationMs).coerceAtLeast(0L))
                                                    val actualDelta = ns - event.startMs
                                                    val ne = (ns + event.durationMs).coerceAtMost(project.durationMs)
                                                    onEventsChanged(events.map {
                                                        when {
                                                            it.id == event.id -> it.copy(startMs = ns, endMs = ne, durationMs = (ne - ns).coerceAtLeast(1L))
                                                            rippleEdit && it.startMs > event.startMs -> {
                                                                val rs = (it.startMs + actualDelta).coerceIn(0L, (project.durationMs - it.durationMs).coerceAtLeast(0L))
                                                                val re = (rs + it.durationMs).coerceAtMost(project.durationMs)
                                                                it.copy(startMs = rs, endMs = re, durationMs = (re - rs).coerceAtLeast(1L))
                                                            }
                                                            else -> it
                                                        }
                                                    })
                                                },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 1.dp),
                                                modifier = Modifier.height(26.dp)
                                            ) { Text(lbl, fontSize = 10.sp) }
                                        }
                                    }

                                    // Duration Stretch / Trim
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("Len:", color = StudioColors.TextSecondary, fontSize = 10.sp, modifier = Modifier.width(42.dp))
                                        listOf(-200L to "-200", -50L to "-50", 50L to "+50", 200L to "+200").forEach { (d, lbl) ->
                                            OutlinedButton(
                                                onClick = {
                                                    val ne = (event.endMs + d).coerceIn(event.startMs + 80L, project.durationMs)
                                                    onEventsChanged(events.map {
                                                        if (it.id == event.id) it.copy(endMs = ne, durationMs = (ne - it.startMs).coerceAtLeast(80L)) else it
                                                    })
                                                },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 1.dp),
                                                modifier = Modifier.height(26.dp)
                                            ) { Text(lbl, fontSize = 10.sp) }
                                        }
                                    }

                                    // Reverse + HPF + Fade Curve Chips
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        FilterChip(
                                            selected = event.reverse,
                                            onClick = { onEventsChanged(events.map { if (it.id == event.id) it.copy(reverse = !it.reverse) else it }) },
                                            label = { Text("Reverse", fontSize = 10.sp) }
                                        )
                                        FilterChip(
                                            selected = event.hpfEnabled,
                                            onClick = { onEventsChanged(events.map { if (it.id == event.id) it.copy(hpfEnabled = !it.hpfEnabled) else it }) },
                                            label = { Text("100Hz HPF", fontSize = 10.sp) }
                                        )
                                        FilterChip(
                                            selected = event.lpfEnabled,
                                            onClick = { onEventsChanged(events.map { if (it.id == event.id) it.copy(lpfEnabled = !it.lpfEnabled) else it }) },
                                            label = { Text("Muffle LPF", fontSize = 10.sp) }
                                        )
                                        FilterChip(
                                            selected = event.compressorEnabled,
                                            onClick = { onEventsChanged(events.map { if (it.id == event.id) it.copy(compressorEnabled = !it.compressorEnabled) else it }) },
                                            label = { Text("Punch Comp", fontSize = 10.sp) }
                                        )
                                        listOf("linear" to "Lin", "exp" to "Exp", "scurve" to "S-Curve").forEach { (c, lbl) ->
                                            FilterChip(
                                                selected = event.fadeCurve == c,
                                                onClick = { onEventsChanged(events.map { if (it.id == event.id) it.copy(fadeCurve = c) else it }) },
                                                label = { Text(lbl, fontSize = 10.sp) }
                                            )
                                        }
                                    }

                                    // Pitch Slider
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Pitch", color = StudioColors.TextSecondary, fontSize = 10.sp, modifier = Modifier.width(54.dp))
                                        Slider(
                                            value = event.pitch,
                                            onValueChange = { v -> onEventsChanged(events.map { if (it.id == event.id) it.copy(pitch = v) else it }) },
                                            valueRange = 0.75f..1.50f,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(String.format(Locale.US, "%.2fx", event.pitch), color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(40.dp))
                                    }

                                    // Fade In & Out
                                    val maxFade = (event.durationMs / 2L).coerceAtLeast(1L).toFloat()
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Fade In", color = StudioColors.TextSecondary, fontSize = 10.sp, modifier = Modifier.width(54.dp))
                                        Slider(value = event.fadeInMs.toFloat().coerceIn(0f, maxFade), onValueChange = { v -> onEventsChanged(events.map { if (it.id == event.id) it.copy(fadeInMs = v.toLong()) else it }) }, valueRange = 0f..maxFade, modifier = Modifier.weight(1f))
                                        Text("${event.fadeInMs}ms", color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(42.dp))
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Fade Out", color = StudioColors.TextSecondary, fontSize = 10.sp, modifier = Modifier.width(54.dp))
                                        Slider(value = event.fadeOutMs.toFloat().coerceIn(0f, maxFade), onValueChange = { v -> onEventsChanged(events.map { if (it.id == event.id) it.copy(fadeOutMs = v.toLong()) else it }) }, valueRange = 0f..maxFade, modifier = Modifier.weight(1f))
                                        Text("${event.fadeOutMs}ms", color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(42.dp))
                                    }

                                    // Stereo Pan
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Pan", color = StudioColors.TextSecondary, fontSize = 10.sp, modifier = Modifier.width(54.dp))
                                        Slider(value = event.pan, onValueChange = { v -> onEventsChanged(events.map { if (it.id == event.id) it.copy(pan = v) else it }) }, valueRange = -1f..1f, modifier = Modifier.weight(1f))
                                        val panLbl = when {
                                            event.pan < -0.05f -> String.format(Locale.US, "L%.0f", -event.pan * 100)
                                            event.pan > 0.05f -> String.format(Locale.US, "R%.0f", event.pan * 100)
                                            else -> "C"
                                        }
                                        Text(panLbl, color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(40.dp))
                                    }

                                    // 3-Band EQ (Low / Mid / High)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Bass", color = StudioColors.TextSecondary, fontSize = 10.sp, modifier = Modifier.width(54.dp))
                                        Slider(value = event.eqLowDb, onValueChange = { v -> onEventsChanged(events.map { if (it.id == event.id) it.copy(eqLowDb = v) else it }) }, valueRange = -12f..12f, modifier = Modifier.weight(1f))
                                        Text(String.format(Locale.US, "%+.0fdB", event.eqLowDb), color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(40.dp))
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Treble", color = StudioColors.TextSecondary, fontSize = 10.sp, modifier = Modifier.width(54.dp))
                                        Slider(value = event.eqHighDb, onValueChange = { v -> onEventsChanged(events.map { if (it.id == event.id) it.copy(eqHighDb = v) else it }) }, valueRange = -12f..12f, modifier = Modifier.weight(1f))
                                        Text(String.format(Locale.US, "%+.0fdB", event.eqHighDb), color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(40.dp))
                                    }

                                    // Apply Volume to Same Asset + Remove Cue
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        TextButton(
                                            onClick = {
                                                onEventsChanged(events.map {
                                                    if (it.assetId == event.assetId) it.copy(volume = event.volume, pitch = event.pitch, eqLowDb = event.eqLowDb, eqHighDb = event.eqHighDb) else it
                                                })
                                            }
                                        ) { Text("Apply to All Same SFX", fontSize = 10.sp, color = StudioColors.ElectricCyan) }

                                        TextButton(
                                            onClick = {
                                                onEventsChanged(events.filterNot { it.id == event.id })
                                                expandedEventId = null
                                            }
                                        ) {
                                            Icon(Icons.Default.DeleteOutline, null, tint = StudioColors.DangerRed, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(2.dp))
                                            Text("Remove", fontSize = 10.sp, color = StudioColors.DangerRed)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Sticky Bottom Pro Export Bar (Gallery 1-Tap + Stems + Share + ALWAYS enabled even with missing SFX!)
        if (project != null) {
            Surface(color = StudioColors.SurfaceElevated, tonalElevation = 6.dp, modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (exporting) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(exportStage, color = StudioColors.ElectricCyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            TextButton(onClick = onCancelExport) { Text("Cancel", color = StudioColors.DangerRed, fontSize = 12.sp) }
                        }
                        LinearProgressIndicator(
                            progress = { exportProgress },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
                            color = StudioColors.NeonPink
                        )
                    } else {
                        if (status.isNotBlank()) {
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    status,
                                    color = if (missingEventCount > 0) StudioColors.AmberWarn else StudioColors.TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (lastExportedUri != null) {
                                    TextButton(
                                        onClick = {
                                            val share = Intent(Intent.ACTION_SEND).apply {
                                                type = "video/mp4"
                                                putExtra(Intent.EXTRA_STREAM, lastExportedUri)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            runCatching { ctx.startActivity(Intent.createChooser(share, "Share Exported Video")) }
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                    ) {
                                        Icon(Icons.Default.Share, null, modifier = Modifier.size(14.dp), tint = StudioColors.ElectricCyan)
                                        Spacer(Modifier.width(3.dp))
                                        Text("Share", fontSize = 11.sp, color = StudioColors.ElectricCyan)
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = onSaveProject,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                            ) {
                                Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                            }

                            Glossy3DButton(
                                text = if (video == null) "Pick Video First" else "Export MP4 (Gallery)",
                                onClick = onExportGalleryMp4,
                                enabled = video != null,
                                modifier = Modifier.weight(1f)
                            )

                            Box {
                                OutlinedButton(
                                    onClick = { showExportMenu = true },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                                ) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "More Export", modifier = Modifier.size(16.dp))
                                }
                                DropdownMenu(expanded = showExportMenu, onDismissRequest = { showExportMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Save MP4 to Custom Folder...") },
                                        enabled = video != null,
                                        onClick = { showExportMenu = false; onExportCustomMp4() }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Export Master Audio Only (.wav)") },
                                        onClick = { showExportMenu = false; onExportMasterWav(OfflineAudioMixer.StemMode.ALL) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Export SFX Stem Only (.wav)") },
                                        onClick = { showExportMenu = false; onExportMasterWav(OfflineAudioMixer.StemMode.SFX_ONLY) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Export Music Stem Only (.wav)") },
                                        onClick = { showExportMenu = false; onExportMasterWav(OfflineAudioMixer.StemMode.MUSIC_ONLY) }
                                    )
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text("Export CSV Cue-Sheet (.csv)") },
                                        onClick = { showExportMenu = false; onExportCsvCueSheet() }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showQcDialog && project != null) {
        val qcReport = remember(project, assets, events) {
            QualityControlEngine.scan(project, assets, events)
        }
        AlertDialog(
            onDismissRequest = { showQcDialog = false },
            containerColor = StudioColors.SurfaceElevated,
            title = { Text("Preflight QC & AI Mix Coach", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(
                        if (qcReport.isClean) "CLEAN MIX · 0 ISSUES" else "${qcReport.issues.size} QC ITEMS FOUND",
                        if (qcReport.isClean) StudioColors.SuccessGreen else StudioColors.AmberWarn
                    )
                    qcReport.issues.forEach { issue ->
                        Text("• ${issue.title}: ${issue.detail}", fontSize = 12.sp, color = StudioColors.TextSecondary)
                    }
                    if (!qcReport.isClean) {
                        Button(
                            onClick = { onAutoFixQc() },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) { Text("1-Tap Auto-Fix All QC Issues", fontSize = 12.sp) }
                    }
                    HorizontalDivider(color = StudioColors.BorderSubtle)
                    if (aiApiEnabled) {
                        OutlinedButton(
                            onClick = { onAskAiMixCoach(qcReport.shortSummary()) },
                            enabled = !aiCoachLoading,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Default.SmartToy, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (aiCoachLoading) "Asking AI Coach..." else "Ask AI Mix Coach (Light)", fontSize = 12.sp)
                        }
                        if (!aiCoachAdvice.isNullOrBlank()) {
                            Text(aiCoachAdvice, fontSize = 12.sp, color = StudioColors.ElectricCyan)
                        }
                    } else {
                        Text("Tip: Configure any AI API key in Top Bar → AI Icon for instant Mix Coach tips.", fontSize = 11.sp, color = StudioColors.TextDim)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showQcDialog = false }) { Text("Done") } }
        )
    }
}

@Composable
private fun CapCutScrubTimeline(
    durationMs: Long,
    playheadMs: Long,
    events: List<AudioEvent>,
    assetById: Map<String, AssetSlot>,
    markersMs: List<Long>,
    onSeek: (Long) -> Unit
) {
    val safeDuration = durationMs.coerceAtLeast(1L).toFloat()
    val maxLayers = remember(events) { (events.maxOfOrNull { it.layer } ?: 1).coerceIn(1, 5) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height((maxLayers * 11 + 22).dp)
            .clip(RoundedCornerShape(10.dp))
            .background(StudioColors.BgObsidian)
            .pointerInput(safeDuration) {
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeek((frac * safeDuration).toLong())
                }
            }
            .pointerInput(safeDuration) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val frac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeek((frac * safeDuration).toLong())
                }
            }
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 6.dp)
        ) {
            val laneH = (size.height / maxLayers.toFloat()).coerceAtLeast(7f)
            events.forEach { ev ->
                val slot = assetById[ev.assetId]
                val linked = slot?.uri != null
                val isMusic = slot?.type?.contains("music", true) == true
                val xStart = (ev.startMs / safeDuration) * size.width
                val w = ((ev.durationMs / safeDuration) * size.width).coerceAtLeast(7f)
                val lane = (ev.layer % maxLayers).coerceIn(0, maxLayers - 1)
                val yTop = lane * laneH + 2f
                val isActive = playheadMs in ev.startMs..ev.endMs
                val color = when {
                    ev.muted -> StudioColors.TextDim.copy(alpha = 0.25f)
                    !linked -> StudioColors.AmberWarn.copy(alpha = 0.5f)
                    isMusic -> StudioColors.ElectricCyan.copy(alpha = if (isActive) 1f else 0.72f)
                    else -> StudioColors.NeonPink.copy(alpha = if (isActive) 1f else 0.78f)
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(xStart, yTop),
                    size = Size(w.coerceAtMost(size.width - xStart), (laneH - 4f).coerceAtLeast(4f)),
                    cornerRadius = CornerRadius(4f, 4f)
                )
            }

            // Golden Bookmark Marker Pins
            markersMs.forEach { mMs ->
                val mx = ((mMs / safeDuration).coerceIn(0f, 1f)) * size.width
                drawLine(color = StudioColors.AmberWarn, start = Offset(mx, 0f), end = Offset(mx, size.height), strokeWidth = 2f)
                drawCircle(color = StudioColors.AmberWarn, radius = 4f, center = Offset(mx, size.height - 4f))
            }

            // CapCut-Style Crisp White Vertical Playhead Line
            val playX = ((playheadMs / safeDuration).coerceIn(0f, 1f)) * size.width
            drawLine(
                color = Color.White,
                start = Offset(playX, 0f),
                end = Offset(playX, size.height),
                strokeWidth = 3f
            )
            drawCircle(
                color = Color.White,
                radius = 5f,
                center = Offset(playX, 4f)
            )
        }
    }
}
