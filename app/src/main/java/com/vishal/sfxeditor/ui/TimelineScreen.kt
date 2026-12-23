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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.vishal.sfxeditor.AssetSlot
import com.vishal.sfxeditor.AudioEvent
import com.vishal.sfxeditor.SfxProject
import com.vishal.sfxeditor.data.AudioPreviewController
import java.util.Locale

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
    onUpdateProject: (SfxProject) -> Unit,
    onEventsChanged: (List<AudioEvent>) -> Unit,
    onReplaceFromLibrary: (String) -> Unit,
    onPickVideo: () -> Unit,
    onAutoMatchLibrary: () -> Unit,
    onBulkPickAudio: () -> Unit,
    onPickSingleAudio: (String) -> Unit,
    exporting: Boolean,
    exportProgress: Float,
    exportStage: String,
    onExport: () -> Unit,
    onCancelExport: () -> Unit,
    activeSavedId: String?,
    onSaveProject: () -> Unit,
    status: String
) {
    val videoPlayer = remember(video) {
        if (video == null) null
        else ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(video))
            prepare()
        }
    }

    val sfxPreview = remember(ctx) { AudioPreviewController(ctx) }
    var playingEventId by remember { mutableStateOf<String?>(null) }
    var isSfxPlaying by remember { mutableStateOf(false) }

    DisposableEffect(videoPlayer) {
        onDispose { videoPlayer?.release() }
    }

    DisposableEffect(sfxPreview) {
        sfxPreview.onPlaybackStateChanged = { playing ->
            isSfxPlaying = playing
            if (!playing) playingEventId = null
        }
        onDispose { sfxPreview.release() }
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
    var filterMode by remember { mutableStateOf("all") } // all, linked, missing

    val visibleEvents = remember(events, assetById, filterMode) {
        when (filterMode) {
            "linked" -> events.filter { assetById[it.assetId]?.uri != null }
            "missing" -> events.filter { assetById[it.assetId]?.uri == null }
            else -> events
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            contentPadding = PaddingValues(top = 10.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. Video Preview Card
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
                        if (videoPlayer != null) {
                            AndroidView(
                                factory = {
                                    PlayerView(it).apply {
                                        player = videoPlayer
                                        useController = true
                                    }
                                },
                                update = { it.player = videoPlayer },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(190.dp)
                                    .clip(RoundedCornerShape(12.dp))
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(120.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(StudioColors.SurfaceElevated)
                                    .clickable { onPickVideo() },
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        Icons.Default.VideoCall,
                                        contentDescription = null,
                                        tint = StudioColors.NeonPink,
                                        modifier = Modifier.size(34.dp)
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "Tap to Select Source Video",
                                        color = StudioColors.TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                videoName,
                                color = StudioColors.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onPickVideo,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    if (video == null) "Pick Video" else "Change Video",
                                    fontSize = 11.sp,
                                    color = StudioColors.ElectricCyan
                                )
                            }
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = StudioColors.AmberWarn)
                            Text(
                                "Go to 'I Have Code' to paste your AI JSON timeline first.",
                                color = StudioColors.TextPrimary,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            } else {
                // 2. Interactive Visual Mini-Timeline Strip
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
                        border = BorderStroke(1.dp, StudioColors.BorderSubtle)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        project.name,
                                        color = StudioColors.TextPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${formatTimeSec(project.durationMs)} · ${project.fps.toInt()} FPS · ${events.size} cues",
                                        color = StudioColors.TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                                StatusPill(
                                    text = "$linkedEventCount Linked",
                                    color = StudioColors.ElectricCyan
                                )
                                if (missingEventCount > 0) {
                                    Spacer(Modifier.width(6.dp))
                                    StatusPill(
                                        text = "$missingEventCount Missing",
                                        color = StudioColors.AmberWarn
                                    )
                                }
                            }

                            // Visual Timeline Map
                            VisualTimelineMap(
                                durationMs = project.durationMs,
                                events = events,
                                assetById = assetById
                            )

                            // Compact Action Buttons
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onAutoMatchLibrary,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Auto-Match", fontSize = 11.sp)
                                }
                                OutlinedButton(
                                    onClick = onBulkPickAudio,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Default.AudioFile, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Bulk Pick", fontSize = 11.sp)
                                }
                                OutlinedButton(
                                    onClick = { showMasterSettings = !showMasterSettings },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Default.Tune, contentDescription = "Master Mix", modifier = Modifier.size(15.dp))
                                }
                            }

                            // Expandable Master Mix Settings (Original Audio, Music Ducking, Limiter, Master Vol/Fade)
                            AnimatedVisibility(visible = showMasterSettings) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(StudioColors.SurfaceElevated)
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        "MASTER MIX ENGINE",
                                        color = StudioColors.NeonPinkSoft,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        FilterChip(
                                            selected = project.preserveOriginalAudio,
                                            onClick = {
                                                onUpdateProject(
                                                    project.copy(preserveOriginalAudio = !project.preserveOriginalAudio)
                                                )
                                            },
                                            label = { Text("Orig Audio", fontSize = 10.sp) }
                                        )
                                        FilterChip(
                                            selected = project.musicDucking,
                                            onClick = {
                                                onUpdateProject(
                                                    project.copy(musicDucking = !project.musicDucking)
                                                )
                                            },
                                            label = { Text("Music Duck", fontSize = 10.sp) }
                                        )
                                        FilterChip(
                                            selected = project.preventClipping,
                                            onClick = {
                                                onUpdateProject(
                                                    project.copy(preventClipping = !project.preventClipping)
                                                )
                                            },
                                            label = { Text("Limiter", fontSize = 10.sp) }
                                        )
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Master Vol", color = StudioColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.width(72.dp))
                                        Slider(
                                            value = project.masterVolume,
                                            onValueChange = { v -> onUpdateProject(project.copy(masterVolume = v)) },
                                            valueRange = 0f..1.5f,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text("${(project.masterVolume * 100).toInt()}%", color = StudioColors.TextPrimary, fontSize = 11.sp)
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("End Fade", color = StudioColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.width(72.dp))
                                        Slider(
                                            value = project.masterFadeOutMs.toFloat(),
                                            onValueChange = { v -> onUpdateProject(project.copy(masterFadeOutMs = v.toLong())) },
                                            valueRange = 0f..minOf(4000f, project.durationMs.toFloat()),
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text("${project.masterFadeOutMs}ms", color = StudioColors.TextPrimary, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Filter Pills for Unified SFX Cards
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "SFX TIMELINE",
                            color = StudioColors.NeonPink,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                        Spacer(Modifier.weight(1f))
                        FilterChip(
                            selected = filterMode == "all",
                            onClick = { filterMode = "all" },
                            label = { Text("All (${events.size})", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = filterMode == "linked",
                            onClick = { filterMode = "linked" },
                            label = { Text("Linked", fontSize = 11.sp) }
                        )
                        if (missingEventCount > 0) {
                            FilterChip(
                                selected = filterMode == "missing",
                                onClick = { filterMode = "missing" },
                                label = { Text("Missing ($missingEventCount)", fontSize = 11.sp) }
                            )
                        }
                    }
                }

                // 4. UNIFIED SFX + VOLUME CARDS (Name + Actions + Volume Slider right underneath on the SAME card!)
                items(visibleEvents, key = { it.id }) { event ->
                    val slot = assetById[event.assetId]
                    val isLinked = slot?.uri != null
                    val isMusic = slot?.type?.contains("music", true) == true
                    val isExpanded = expandedEventId == event.id
                    val isThisPlaying = playingEventId == event.id && isSfxPlaying

                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = when {
                                event.muted -> StudioColors.SurfaceElevated
                                isThisPlaying -> StudioColors.CardHighlight
                                else -> StudioColors.CardGlass
                            }
                        ),
                        border = BorderStroke(
                            1.dp,
                            when {
                                isThisPlaying -> StudioColors.NeonPink
                                !isLinked -> StudioColors.AmberWarn.copy(alpha = 0.45f)
                                else -> StudioColors.BorderSubtle
                            }
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            // Top Row: SFX Name + Status Pill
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
                                            if (event.visualAction.isNotBlank()) " · ${event.visualAction}" else "",
                                        color = StudioColors.TextSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                StatusPill(
                                    text = when {
                                        event.muted -> "MUTED"
                                        isLinked -> "LINKED"
                                        else -> "MISSING"
                                    },
                                    color = when {
                                        event.muted -> StudioColors.TextDim
                                        isLinked -> StudioColors.ElectricCyan
                                        else -> StudioColors.AmberWarn
                                    }
                                )
                            }

                            // DIRECTLY UNDERNEATH: Volume Slider on the SAME Card!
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
                                            onEventsChanged(
                                                events.map {
                                                    if (it.id == event.id) it.copy(muted = !it.muted) else it
                                                }
                                            )
                                        }
                                )
                                Slider(
                                    value = event.volume,
                                    onValueChange = { v ->
                                        onEventsChanged(
                                            events.map {
                                                if (it.id == event.id) it.copy(volume = v, muted = false) else it
                                            }
                                        )
                                    },
                                    valueRange = 0f..1.5f,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 6.dp)
                                )
                                Text(
                                    "${(event.volume * 100).toInt()}%",
                                    color = StudioColors.TextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.width(38.dp)
                                )
                            }

                            // Compact Action Row (Audition, Jump Video, Replace/Link, Fine-Tune)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isLinked && slot?.uri != null) {
                                    TextButton(
                                        onClick = {
                                            if (isThisPlaying) {
                                                sfxPreview.pause()
                                            } else {
                                                playingEventId = event.id
                                                sfxPreview.playUri(event.id, slot.uri)
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Icon(
                                            if (isThisPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = StudioColors.ElectricCyan
                                        )
                                        Spacer(Modifier.width(2.dp))
                                        Text(
                                            if (isThisPlaying) "Stop" else "Hear",
                                            fontSize = 11.sp,
                                            color = StudioColors.ElectricCyan
                                        )
                                    }
                                }

                                if (videoPlayer != null) {
                                    TextButton(
                                        onClick = {
                                            videoPlayer.seekTo(event.startMs)
                                            videoPlayer.play()
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.MyLocation,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                            tint = StudioColors.Lavender
                                        )
                                        Spacer(Modifier.width(3.dp))
                                        Text("Jump", fontSize = 11.sp, color = StudioColors.Lavender)
                                    }
                                }

                                TextButton(
                                    onClick = { onReplaceFromLibrary(event.assetId) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Icon(
                                        Icons.Default.LibraryMusic,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = if (isLinked) StudioColors.TextSecondary else StudioColors.AmberWarn
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text(
                                        if (isLinked) "Swap" else "Library",
                                        fontSize = 11.sp,
                                        color = if (isLinked) StudioColors.TextSecondary else StudioColors.AmberWarn
                                    )
                                }

                                TextButton(
                                    onClick = { onPickSingleAudio(event.assetId) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("File", fontSize = 11.sp, color = StudioColors.TextSecondary)
                                }

                                Spacer(Modifier.weight(1f))

                                IconButton(
                                    onClick = {
                                        expandedEventId = if (isExpanded) null else event.id
                                    },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(
                                        if (isExpanded) Icons.Default.ExpandLess else Icons.Default.Tune,
                                        contentDescription = "Fine Tune",
                                        tint = StudioColors.NeonPinkSoft,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            // Expandable Fine-Tune Controls (Timing Nudge, Fade In/Out, Pan, Source Link, Delete)
                            AnimatedVisibility(visible = isExpanded) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(StudioColors.SurfaceElevated)
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    // Timing Nudge Row
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text("Shift:", color = StudioColors.TextSecondary, fontSize = 11.sp)
                                        listOf(-100L to "-100ms", -25L to "-25ms", 25L to "+25ms", 100L to "+100ms")
                                            .forEach { (delta, label) ->
                                                OutlinedButton(
                                                    onClick = {
                                                        val newStart = (event.startMs + delta)
                                                            .coerceIn(0L, (project.durationMs - event.durationMs).coerceAtLeast(0L))
                                                        val newEnd = (newStart + event.durationMs).coerceAtMost(project.durationMs)
                                                        onEventsChanged(
                                                            events.map {
                                                                if (it.id == event.id) {
                                                                    it.copy(
                                                                        startMs = newStart,
                                                                        endMs = newEnd,
                                                                        durationMs = (newEnd - newStart).coerceAtLeast(1L)
                                                                    )
                                                                } else it
                                                            }
                                                        )
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                                    modifier = Modifier.height(28.dp)
                                                ) {
                                                    Text(label, fontSize = 10.sp)
                                                }
                                            }
                                    }

                                    // Fade In & Fade Out
                                    val maxFade = (event.durationMs / 2L).coerceAtLeast(1L).toFloat()
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Fade In", color = StudioColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.width(60.dp))
                                        Slider(
                                            value = event.fadeInMs.toFloat().coerceIn(0f, maxFade),
                                            onValueChange = { v ->
                                                onEventsChanged(
                                                    events.map {
                                                        if (it.id == event.id) it.copy(fadeInMs = v.toLong()) else it
                                                    }
                                                )
                                            },
                                            valueRange = 0f..maxFade,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text("${event.fadeInMs}ms", color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(44.dp))
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Fade Out", color = StudioColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.width(60.dp))
                                        Slider(
                                            value = event.fadeOutMs.toFloat().coerceIn(0f, maxFade),
                                            onValueChange = { v ->
                                                onEventsChanged(
                                                    events.map {
                                                        if (it.id == event.id) it.copy(fadeOutMs = v.toLong()) else it
                                                    }
                                                )
                                            },
                                            valueRange = 0f..maxFade,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text("${event.fadeOutMs}ms", color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(44.dp))
                                    }

                                    // Stereo Pan
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Pan", color = StudioColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.width(60.dp))
                                        Slider(
                                            value = event.pan,
                                            onValueChange = { v ->
                                                onEventsChanged(
                                                    events.map {
                                                        if (it.id == event.id) it.copy(pan = v) else it
                                                    }
                                                )
                                            },
                                            valueRange = -1f..1f,
                                            modifier = Modifier.weight(1f)
                                        )
                                        val panLabel = when {
                                            event.pan < -0.05f -> String.format(Locale.US, "L%.0f", -event.pan * 100)
                                            event.pan > 0.05f -> String.format(Locale.US, "R%.0f", event.pan * 100)
                                            else -> "C"
                                        }
                                        Text(panLabel, color = StudioColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.width(44.dp))
                                    }

                                    // Bottom row: Source URL (if any) + Delete cue
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (slot != null && (slot.sourceUrl.startsWith("http://") || slot.sourceUrl.startsWith("https://"))) {
                                            TextButton(
                                                onClick = {
                                                    runCatching {
                                                        ctx.startActivity(
                                                            Intent(Intent.ACTION_VIEW, Uri.parse(slot.sourceUrl))
                                                        )
                                                    }
                                                }
                                            ) {
                                                Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Find SFX Online", fontSize = 11.sp)
                                            }
                                        } else {
                                            Spacer(Modifier.width(1.dp))
                                        }

                                        TextButton(
                                            onClick = {
                                                onEventsChanged(events.filterNot { it.id == event.id })
                                                expandedEventId = null
                                            }
                                        ) {
                                            Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = StudioColors.DangerRed, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(3.dp))
                                            Text("Remove Cue", fontSize = 11.sp, color = StudioColors.DangerRed)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Sticky Bottom Export Bar (ALWAYS enabled if video is selected — even with missing SFX!)
        if (project != null) {
            Surface(
                color = StudioColors.SurfaceElevated,
                tonalElevation = 6.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (exporting) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                exportStage,
                                color = StudioColors.ElectricCyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onCancelExport) {
                                Text("Cancel", color = StudioColors.DangerRed, fontSize = 12.sp)
                            }
                        }
                        LinearProgressIndicator(
                            progress = { exportProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(50)),
                            color = StudioColors.NeonPink
                        )
                    } else {
                        if (missingEventCount > 0) {
                            Text(
                                "$missingEventCount missing SFX will be skipped automatically during export.",
                                color = StudioColors.AmberWarn,
                                fontSize = 11.sp
                            )
                        } else if (status.isNotBlank()) {
                            Text(
                                status,
                                color = StudioColors.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onSaveProject,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp)
                            ) {
                                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (activeSavedId == null) "Save" else "Update", fontSize = 12.sp)
                            }

                            Button(
                                onClick = onExport,
                                enabled = video != null,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(vertical = 12.dp)
                            ) {
                                Icon(Icons.Default.MovieCreation, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (video == null) "Pick Video to Export" else "Export Final MP4",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VisualTimelineMap(
    durationMs: Long,
    events: List<AudioEvent>,
    assetById: Map<String, AssetSlot>
) {
    val safeDuration = durationMs.coerceAtLeast(1L).toFloat()
    val maxLayers = remember(events) {
        (events.maxOfOrNull { it.layer } ?: 1).coerceIn(1, 5)
    }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height((maxLayers * 10 + 16).dp)
            .clip(RoundedCornerShape(8.dp))
            .background(StudioColors.BgObsidian)
            .padding(horizontal = 6.dp, vertical = 6.dp)
    ) {
        val laneH = (size.height / maxLayers.toFloat()).coerceAtLeast(6f)
        events.forEach { ev ->
            val slot = assetById[ev.assetId]
            val linked = slot?.uri != null
            val isMusic = slot?.type?.contains("music", true) == true
            val xStart = (ev.startMs / safeDuration) * size.width
            val w = ((ev.durationMs / safeDuration) * size.width).coerceAtLeast(6f)
            val lane = (ev.layer % maxLayers).coerceIn(0, maxLayers - 1)
            val yTop = lane * laneH + 2f
            val color = when {
                ev.muted -> StudioColors.TextDim.copy(alpha = 0.35f)
                !linked -> StudioColors.AmberWarn.copy(alpha = 0.55f)
                isMusic -> StudioColors.ElectricCyan.copy(alpha = 0.85f)
                else -> StudioColors.NeonPink.copy(alpha = 0.9f)
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(xStart, yTop),
                size = Size(w.coerceAtMost(size.width - xStart), (laneH - 4f).coerceAtLeast(4f)),
                cornerRadius = CornerRadius(4f, 4f)
            )
        }
    }
}
