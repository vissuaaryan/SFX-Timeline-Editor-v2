package com.vishal.sfxeditor

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.vishal.sfxeditor.data.AudioLibraryRoute
import com.vishal.sfxeditor.data.AutoAssetResolver
import com.vishal.sfxeditor.data.LibraryDatabase
import com.vishal.sfxeditor.data.LibraryManifestBuilder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import com.vishal.sfxeditor.ui.Glossy3DButton
import com.vishal.sfxeditor.ui.Glossy3DCard
import com.vishal.sfxeditor.ui.StatusPill
import com.vishal.sfxeditor.ui.StudioColors
import com.vishal.sfxeditor.ui.StudioTheme
import com.vishal.sfxeditor.ui.AiApiSettingsDialog
import com.vishal.sfxeditor.ui.TimelineScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

fun displayName(ctx: Context, u: Uri): String {
    return try {
        ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else u.lastPathSegment ?: "file"
        } ?: (u.lastPathSegment ?: "file")
    } catch (_: Exception) {
        u.lastPathSegment ?: "file"
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SfxApp()
        }
    }
}

@OptIn(UnstableApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SfxApp() {
    val ctx = LocalContext.current
    val appScope = rememberCoroutineScope()

    var page by remember { mutableStateOf("home") }
    var logicutCode by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var promptPreview by remember { mutableStateOf("") }
    var promptAssetCount by remember { mutableIntStateOf(0) }
    var promptTokensEst by remember { mutableIntStateOf(0) }
    var generatingPrompt by remember { mutableStateOf(false) }
    var savingPrompt by remember { mutableStateOf(false) }

    // v3.0 Pro Prompt Controls (Strict Device-Library-Only ON by default!)
    var strictLibraryOnly by remember { mutableStateOf(true) }
    var compactTsvManifest by remember { mutableStateOf(true) }
    var promptFavoritesOnly by remember { mutableStateOf(false) }
    var promptStyle by remember { mutableStateOf("premium_cinematic") }
    var promptLanguage by remember { mutableStateOf("Hinglish") }

    var raw by remember { mutableStateOf("") }
    var keepExistingLinksOnReimport by remember { mutableStateOf(true) }
    var savedProjects by remember { mutableStateOf<List<SavedProject>>(emptyList()) }

    var activeSavedId by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<SavedProject?>(null) }
    var renameValue by remember { mutableStateOf("") }
    var video by remember { mutableStateOf<Uri?>(null) }
    var videoName by remember { mutableStateOf("No video selected") }

    var project by remember { mutableStateOf<SfxProject?>(null) }
    var assets by remember { mutableStateOf<List<AssetSlot>>(emptyList()) }
    var events by remember { mutableStateOf<List<AudioEvent>>(emptyList()) }

    // 30-Step Undo/Redo Manager (active for every project!)
    val undoRedo = remember { UndoRedoManager(maxSteps = 30) }
    var undoVersion by remember { mutableIntStateOf(0) }

    val recoveryManager = remember(ctx) { ProjectRecoveryManager(ctx) }
    var recoveryCandidate by remember { mutableStateOf<SavedProject?>(null) }

    var pendingAssetId by remember { mutableStateOf<String?>(null) }
    var replaceTargetAssetId by remember { mutableStateOf<String?>(null) }
    var addingManualCueAtMs by remember { mutableStateOf<Long?>(null) }
    var status by remember { mutableStateOf("Studio Pro Ready") }

    val exporter = remember(ctx) { TimelineExporter(ctx) }
    var exporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var exportStage by remember { mutableStateOf("Preparing...") }
    var lastExportedUri by remember { mutableStateOf<Uri?>(null) }
    var pendingStemMode by remember { mutableStateOf(OfflineAudioMixer.StemMode.ALL) }
    var pendingExportProjectFile by remember { mutableStateOf<SavedProject?>(null) }
    var aiApiConfig by remember(ctx) { mutableStateOf(AiApiStore.load(ctx)) }
    var showAiSettings by remember { mutableStateOf(false) }
    var aiCoachAdvice by remember { mutableStateOf<String?>(null) }
    var aiCoachLoading by remember { mutableStateOf(false) }
    var aiRepairingJson by remember { mutableStateOf(false) }

    fun pushUndoState() {
        val p = project ?: return
        undoRedo.recordBeforeChange(EditorSnapshot(p, assets, events))
        undoVersion++
    }

    fun performUndo() {
        val p = project ?: return
        val prev = undoRedo.undo(EditorSnapshot(p, assets, events)) ?: return
        project = prev.project
        assets = prev.assets
        events = prev.events
        undoVersion++
        status = "Undone (${undoRedo.undoCount} left)"
    }

    fun performRedo() {
        val p = project ?: return
        val next = undoRedo.redo(EditorSnapshot(p, assets, events)) ?: return
        project = next.project
        assets = next.assets
        events = next.events
        undoVersion++
        status = "Redone"
    }

    LaunchedEffect(ctx) {
        val (loaded, checkpoint) = withContext(Dispatchers.IO) {
            ProjectLibrary.load(ctx) to recoveryManager.getCheckpoint()
        }
        savedProjects = loaded
        recoveryCandidate = checkpoint
    }

    fun persist(uri: Uri) {
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun saveCurrentProject() {
        val p = project ?: run {
            status = "Import and validate a project first"
            return
        }
        appScope.launch {
            val id = activeSavedId ?: java.util.UUID.randomUUID().toString()
            val item = SavedProject(
                id = id,
                name = p.name,
                savedAt = System.currentTimeMillis(),
                videoUri = video?.toString() ?: "",
                videoName = videoName,
                project = p.copy(assets = assets, events = events),
                assets = assets,
                events = events
            )
            val refreshed = withContext(Dispatchers.IO) {
                ProjectLibrary.upsert(ctx, item)
                recoveryManager.saveCheckpoint(item)
                ProjectLibrary.load(ctx)
            }
            activeSavedId = id
            savedProjects = refreshed
            status = "Project saved"
        }
    }

    fun openSavedProject(item: SavedProject) {
        undoRedo.clear()
        undoVersion++
        project = item.project
        assets = item.assets
        events = item.events
        video = item.videoUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
        videoName = item.videoName
        activeSavedId = item.id
        page = "timeline"
        status = "Project loaded · Undo/Redo & Live Preview ready"
    }

    // Async IO Autosave (never blocks UI)
    LaunchedEffect(project, assets, events, video, videoName, activeSavedId) {
        val currentProject = project ?: return@LaunchedEffect
        delay(1_500L)
        val id = activeSavedId ?: java.util.UUID.randomUUID().toString()
        val snapshot = SavedProject(
            id = id,
            name = currentProject.name,
            savedAt = System.currentTimeMillis(),
            videoUri = video?.toString() ?: "",
            videoName = videoName,
            project = currentProject.copy(assets = assets, events = events),
            assets = assets,
            events = events
        )
        val refreshed = withContext(Dispatchers.IO) {
            ProjectLibrary.upsert(ctx, snapshot)
            recoveryManager.saveCheckpoint(snapshot)
            ProjectLibrary.load(ctx)
        }
        if (activeSavedId == null) activeSavedId = id
        savedProjects = refreshed
    }

    val videoPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            video = u
            persist(u)
            appScope.launch {
                videoName = withContext(Dispatchers.IO) { displayName(ctx, u) }
                status = "Video selected: $videoName"
            }
        }
    }

    val jsonPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            appScope.launch {
                try {
                    val text = withContext(Dispatchers.IO) {
                        ctx.contentResolver.openInputStream(u)?.bufferedReader()?.use { it.readText() } ?: ""
                    }
                    raw = text
                    persist(u)
                    status = "JSON loaded (${text.length} chars)"
                } catch (e: Exception) {
                    status = "JSON read failed: ${e.message}"
                }
            }
        }
    }

    val audioPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        val targetId = pendingAssetId
        if (u != null && targetId != null) {
            persist(u)
            appScope.launch {
                pushUndoState()
                val pickedName = withContext(Dispatchers.IO) { displayName(ctx, u) }
                val updated = assets.map { if (it.id == targetId) it.copy(uri = u, filename = pickedName) else it }
                assets = updated
                project = project?.copy(assets = updated)
                pendingAssetId = null
                status = "Linked $pickedName"
            }
        }
    }

    val bulkPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list ->
        if (list.isNotEmpty()) {
            appScope.launch {
                pushUndoState()
                status = "Matching ${list.size} audio files..."
                val updated = withContext(Dispatchers.IO) {
                    list.forEach { persist(it) }
                    val pool = list.map { uri -> uri to displayName(ctx, uri) }.toMutableList()
                    assets.map { a ->
                        if (a.uri != null) a else {
                            val idx = pool.indexOfFirst { (_, n) -> n.equals(a.filename, true) }
                                .takeIf { it >= 0 } ?: pool.indexOfFirst { (_, n) -> n.startsWith(a.id, true) }
                            if (idx >= 0) a.copy(uri = pool.removeAt(idx).first) else a
                        }
                    }
                }
                assets = updated
                project = project?.copy(assets = updated)
                status = "Bulk match: ${updated.count { it.uri != null }}/${updated.size} linked"
            }
        }
    }

    val promptSavePick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { dest ->
        val textToSave = prompt
        if (dest != null && textToSave.isNotBlank()) {
            appScope.launch {
                savingPrompt = true
                try {
                    withContext(Dispatchers.IO) {
                        ctx.contentResolver.openOutputStream(dest, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(textToSave) }
                            ?: error("Could not open destination")
                    }
                    status = "Prompt saved as TXT"
                } catch (e: Exception) {
                    status = "Save failed: ${e.message}"
                } finally {
                    savingPrompt = false
                }
            }
        }
    }

    val exportCustomMp4Pick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { dest ->
        val p = project; val v = video
        if (dest != null && p != null && v != null) {
            exporting = true; exportProgress = 0.02f; exportStage = "Mixing DSP..."; lastExportedUri = null
            exporter.exportMp4(p.copy(assets = assets, events = events), v, dest, object : TimelineExporter.Callback {
                override fun onProgress(percent: Int, stageLabel: String) {
                    exportProgress = (percent / 100f).coerceIn(0f, 1f); exportStage = stageLabel
                }
                override fun onComplete(report: String, savedUri: Uri?) {
                    exporting = false; exportProgress = 1f; lastExportedUri = savedUri; status = report
                }
                override fun onError(message: String) {
                    exporting = false; exportProgress = 0f; status = "Export stopped: $message"
                }
            })
        }
    }

    val exportWavPick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { dest ->
        val p = project
        if (dest != null && p != null) {
            exporting = true; exportProgress = 0.05f; exportStage = "Mixing WAV..."
            exporter.exportAudioWavToUri(p.copy(assets = assets, events = events), video, dest, pendingStemMode, object : TimelineExporter.Callback {
                override fun onProgress(percent: Int, stageLabel: String) {
                    exportProgress = (percent / 100f).coerceIn(0f, 1f); exportStage = stageLabel
                }
                override fun onComplete(report: String, savedUri: Uri?) {
                    exporting = false; exportProgress = 1f; status = report
                }
                override fun onError(message: String) {
                    exporting = false; exportProgress = 0f; status = "WAV Error: $message"
                }
            })
        }
    }

    val sfxProjExportPick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { dest ->
        val item = pendingExportProjectFile
        if (dest != null && item != null) {
            appScope.launch {
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openOutputStream(dest, "wt")?.bufferedWriter()?.use {
                        it.write(ProjectLibrary.exportToJsonString(item))
                    }
                }
                pendingExportProjectFile = null
                status = "Exported ${item.name}.sfxproj"
            }
        }
    }

    val sfxProjImportPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            appScope.launch {
                try {
                    val imported = withContext(Dispatchers.IO) {
                        val txt = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                        val proj = ProjectLibrary.importFromJsonString(txt)
                        ProjectLibrary.upsert(ctx, proj)
                        proj
                    }
                    savedProjects = withContext(Dispatchers.IO) { ProjectLibrary.load(ctx) }
                    openSavedProject(imported)
                } catch (e: Exception) {
                    status = "Import .sfxproj failed: ${e.message}"
                }
            }
        }
    }

    val csvExportPick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { dest ->
        val p = project
        if (dest != null && p != null) {
            appScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val csv = QualityControlEngine.exportCsvCueSheet(p, assets, events)
                        ctx.contentResolver.openOutputStream(dest, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(csv) }
                    }
                    status = "CSV Cue-Sheet exported!"
                } catch (e: Exception) {
                    status = "CSV export failed: ${e.message}"
                }
            }
        }
    }

    fun startGalleryExport() {
        val p = project ?: return
        val v = video ?: return
        exporting = true; exportProgress = 0.02f; exportStage = "Running Pro DSP..."; lastExportedUri = null
        exporter.exportMp4(p.copy(assets = assets, events = events), v, null, object : TimelineExporter.Callback {
            override fun onProgress(percent: Int, stageLabel: String) {
                exportProgress = (percent / 100f).coerceIn(0f, 1f); exportStage = stageLabel
            }
            override fun onComplete(report: String, savedUri: Uri?) {
                exporting = false; exportProgress = 1f; lastExportedUri = savedUri; status = report
            }
            override fun onError(message: String) {
                exporting = false; exportProgress = 0f; status = "Export stopped: $message"
            }
        })
    }

    fun runValidateAndOpen() {
        appScope.launch {
            try {
                status = "Auto-repairing JSON & auto-linking device SFX..."
                val (resolvedProject, resolution) = withContext(Dispatchers.IO) {
                    val parsed = ProjectParser.parse(raw)
                    val preLinkedSlots = if (keepExistingLinksOnReimport && assets.isNotEmpty()) {
                        val existingByName = assets.filter { it.uri != null }.associateBy { it.filename.lowercase() }
                        parsed.assets.map { slot ->
                            val prev = existingByName[slot.filename.lowercase()]
                            if (prev != null) slot.copy(uri = prev.uri, libraryAssetId = prev.libraryAssetId, libraryCategoryId = prev.libraryCategoryId) else slot
                        }
                    } else parsed.assets
                    val dao = LibraryDatabase.getDatabase(ctx).libraryDao()
                    val res = AutoAssetResolver.resolve(ctx, preLinkedSlots, dao, allowFuzzy = true)
                    parsed.copy(assets = res.assets) to res
                }
                undoRedo.clear(); undoVersion++
                project = resolvedProject
                assets = resolution.assets
                events = resolvedProject.events
                activeSavedId = null
                page = "timeline"
                status = "Auto-linked ${resolution.matched}/${resolution.assets.size} from device · ${resolvedProject.events.size} cues ready"
            } catch (e: Exception) {
                status = "JSON Error: ${e.message}"
            }
        }
    }

    fun runAutoMatch() {
        val p = project ?: return
        appScope.launch {
            pushUndoState()
            val res = withContext(Dispatchers.IO) {
                AutoAssetResolver.resolve(ctx, assets, LibraryDatabase.getDatabase(ctx).libraryDao(), allowFuzzy = true)
            }
            assets = res.assets
            project = p.copy(assets = res.assets)
            status = "Auto-matched: ${res.matched} linked · ${res.missing} missing"
        }
    }

    fun runSmartFillMissing() {
        val p = project ?: return
        appScope.launch {
            pushUndoState()
            val res = withContext(Dispatchers.IO) {
                AutoAssetResolver.smartFillMissing(ctx, assets, LibraryDatabase.getDatabase(ctx).libraryDao())
            }
            assets = res.assets
            project = p.copy(assets = res.assets)
            status = "Smart-Filled: ${res.matched}/${res.assets.size} now linked!"
        }
    }

    StudioTheme {
        Scaffold(
            containerColor = StudioColors.BgObsidian,
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_vishu_logo),
                                contentDescription = "VISHU Logo",
                                modifier = Modifier
                                    .size(36.dp)
                                    .shadow(8.dp, RoundedCornerShape(10.dp), spotColor = StudioColors.NeonPink)
                                    .clip(RoundedCornerShape(10.dp))
                            )
                            Column {
                                Text("VISHU", fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, letterSpacing = 1.sp, color = StudioColors.TextPrimary)
                                Text(
                                    if (aiApiConfig.isReady) "3D Liquid Studio · AI API Active" else "3D Liquid Studio · 10K Offline",
                                    fontSize = 10.sp,
                                    color = if (aiApiConfig.isReady) StudioColors.SuccessGreen else StudioColors.ElectricCyan
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { showAiSettings = true }) {
                            Icon(
                                Icons.Default.SmartToy,
                                contentDescription = "AI API Settings",
                                tint = if (aiApiConfig.isReady) StudioColors.SuccessGreen else StudioColors.TextSecondary
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xEE0C1324))
                )
            },
            bottomBar = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .shadow(16.dp, RoundedCornerShape(26.dp), spotColor = StudioColors.NeonPink.copy(alpha = 0.35f))
                        .clip(RoundedCornerShape(26.dp))
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xF0212D48), Color(0xF5111828))
                            )
                        )
                        .border(
                            1.dp,
                            Brush.verticalGradient(listOf(StudioColors.GlassRimBright, StudioColors.GlassRimFaint)),
                            RoundedCornerShape(26.dp)
                        )
                ) {
                NavigationBar(containerColor = Color.Transparent, tonalElevation = 0.dp) {
                    listOf(
                        Triple("home", "Home", Icons.Default.Home),
                        Triple("get", "Prompt", Icons.Default.AutoAwesome),
                        Triple("import", "Code", Icons.Default.Code),
                        Triple("timeline", "Studio", Icons.Default.Tune),
                        Triple("library", "Library", Icons.Default.LibraryMusic),
                        Triple("projects", "Saved", Icons.Default.Folder)
                    ).forEach { (key, label, icon) ->
                        NavigationBarItem(
                            selected = page == key,
                            onClick = {
                                if (key == "projects") {
                                    appScope.launch { savedProjects = withContext(Dispatchers.IO) { ProjectLibrary.load(ctx) } }
                                }
                                page = key
                            },
                            icon = { Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp)) },
                            label = { Text(label, fontSize = 10.sp, fontWeight = if (page == key) FontWeight.Bold else FontWeight.Normal, maxLines = 1) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.White,
                                selectedTextColor = StudioColors.ElectricCyan,
                                indicatorColor = StudioColors.NeonPink,
                                unselectedIconColor = StudioColors.TextDim,
                                unselectedTextColor = StudioColors.TextDim
                            )
                        )
                    }
                }
                }
            }
        ) { paddingValues ->
            when (page) {
                "home" -> {
                    LazyColumn(
                        modifier = Modifier.padding(paddingValues).fillMaxSize().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Glossy3DCard(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 24.dp,
                                accentBorder = StudioColors.ElectricCyan.copy(alpha = 0.6f),
                                elevated = true
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                        Image(
                                            painter = painterResource(id = R.drawable.ic_vishu_logo),
                                            contentDescription = "VISHU 3D Logo",
                                            modifier = Modifier
                                                .size(64.dp)
                                                .shadow(14.dp, RoundedCornerShape(18.dp), spotColor = StudioColors.ElectricCyan)
                                                .clip(RoundedCornerShape(18.dp))
                                        )
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            StatusPill("VISHU v5.0 · 3D LIQUID GLASS", StudioColors.ElectricCyan)
                                            Text("VISHU Audio Studio", fontSize = 21.sp, fontWeight = FontWeight.ExtraBold, color = StudioColors.TextPrimary)
                                        }
                                    }
                                    Text(
                                        "Device-Only AI Prompt → Auto-Link → Live CapCut Preview → Pro Cinema Export",
                                        color = StudioColors.TextSecondary,
                                        fontSize = 12.sp
                                    )
                                    if (project != null) {
                                        HorizontalDivider(color = StudioColors.BorderSubtle, modifier = Modifier.padding(vertical = 4.dp))
                                        Text(
                                            "Active: ${project!!.name} (${events.size} cues · ${assets.count { it.uri != null }}/${assets.size} linked)",
                                            color = StudioColors.NeonPinkSoft,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }

                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                StudioQuickTile("Device Prompt", "Strict offline-only AI prompt", Icons.Default.AutoAwesome, StudioColors.NeonPink, Modifier.weight(1f)) { page = "get" }
                                StudioQuickTile("I Have Code", "1-screen paste & auto-link", Icons.Default.Code, StudioColors.ElectricCyan, Modifier.weight(1f)) { page = "import" }
                            }
                        }

                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                StudioQuickTile("Live Studio", "CapCut preview, DSP & Export", Icons.Default.Tune, StudioColors.Lavender, Modifier.weight(1f)) { page = "timeline" }
                                StudioQuickTile("10K Library", "SQLite paginated + ZIP packs", Icons.Default.LibraryMusic, StudioColors.SuccessGreen, Modifier.weight(1f)) { page = "library" }
                            }
                        }

                        item {
                            StudioQuickTile("Saved Projects (${savedProjects.size})", "Open, share .sfxproj, rename or duplicate", Icons.Default.Folder, StudioColors.AmberWarn, Modifier.fillMaxWidth()) {
                                appScope.launch { savedProjects = withContext(Dispatchers.IO) { ProjectLibrary.load(ctx) } }
                                page = "projects"
                            }
                        }
                    }
                }

                "get" -> {
                    LazyColumn(
                        modifier = Modifier.padding(paddingValues).fillMaxSize().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column {
                                    Text("Master Prompt", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextPrimary)
                                    Text(if (strictLibraryOnly) "STRICT: Only Your Device SFX (Zero Downloads)" else "Flexible Mode", fontSize = 11.sp, color = StudioColors.ElectricCyan)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            val clip = readClipboard(ctx)
                                            if (clip.isNotBlank()) { logicutCode = clip; status = "Pasted" }
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) { Text("Paste", fontSize = 12.sp) }
                                    if (logicutCode.isNotEmpty()) {
                                        IconButton(onClick = { logicutCode = "" }) { Icon(Icons.Default.Clear, null, tint = StudioColors.TextDim) }
                                    }
                                }
                            }
                        }

                        item {
                            OutlinedTextField(
                                value = logicutCode,
                                onValueChange = { logicutCode = it },
                                modifier = Modifier.fillMaxWidth().height(130.dp),
                                shape = RoundedCornerShape(12.dp),
                                label = { Text("Paste LogiCut [ASSETS] + [RECIPE]") }
                            )
                        }

                        // Strict Device-Only + Compact TSV + Style/Language Chips
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    FilterChip(selected = strictLibraryOnly, onClick = { strictLibraryOnly = !strictLibraryOnly }, label = { Text("Device SFX Only", fontSize = 11.sp) })
                                    FilterChip(selected = compactTsvManifest, onClick = { compactTsvManifest = !compactTsvManifest }, label = { Text("Compact TSV (10K)", fontSize = 11.sp) })
                                    FilterChip(selected = promptFavoritesOnly, onClick = { promptFavoritesOnly = !promptFavoritesOnly }, label = { Text("Favorites Only", fontSize = 11.sp) })
                                }
                                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(
                                        "premium_cinematic" to "Cinematic",
                                        "documentary_clean" to "Documentary",
                                        "high_energy_viral" to "Viral Fast",
                                        "dark_suspense" to "Suspense",
                                        "tech_explainer" to "Tech"
                                    ).forEach { (k, lbl) ->
                                        FilterChip(selected = promptStyle == k, onClick = { promptStyle = k }, label = { Text(lbl, fontSize = 11.sp) })
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf("Hinglish", "Hindi", "English").forEach { lang ->
                                        FilterChip(selected = promptLanguage == lang, onClick = { promptLanguage = lang }, label = { Text(lang, fontSize = 11.sp) })
                                    }
                                }
                            }
                        }

                        item {
                            Button(
                                onClick = {
                                    appScope.launch {
                                        if (generatingPrompt) return@launch
                                        generatingPrompt = true; prompt = ""; promptPreview = ""
                                        try {
                                            val result = withContext(Dispatchers.IO) {
                                                val dao = LibraryDatabase.getDatabase(ctx).libraryDao()
                                                val allAssets = dao.getAllAssetsSnapshot()
                                                val allCats = dao.getAllCategoriesSnapshot()
                                                val manifestOut = if (compactTsvManifest) {
                                                    LibraryManifestBuilder.buildCompactTsv(allAssets, allCats, onlyFavorites = promptFavoritesOnly)
                                                } else {
                                                    val filtered = if (promptFavoritesOnly) allAssets.filter { it.isFavorite } else allAssets
                                                    val json = LibraryManifestBuilder.build(filtered, allCats).toString()
                                                    LibraryManifestBuilder.ManifestOutput(json, filtered.size, allCats.size, json.length / 4)
                                                }
                                                val full = MasterPrompt.build(
                                                    logicutCode = logicutCode,
                                                    libraryManifest = manifestOut.content,
                                                    strictLibraryOnly = strictLibraryOnly,
                                                    soundStyle = promptStyle,
                                                    language = promptLanguage
                                                )
                                                Triple(full, manifestOut.assetCount, full.length / 4)
                                            }
                                            prompt = result.first
                                            promptPreview = result.first.take(1000)
                                            promptAssetCount = result.second
                                            promptTokensEst = result.third
                                            status = "Prompt ready: ${result.second} device files (~${result.third} tokens)"
                                        } catch (e: Exception) {
                                            status = "Prompt error: ${e.message}"
                                        } finally {
                                            generatingPrompt = false
                                        }
                                    }
                                },
                                enabled = !generatingPrompt && logicutCode.contains("[RECIPE]") && logicutCode.contains("[ASSETS]"),
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Default.AutoAwesome, null)
                                Spacer(Modifier.width(6.dp))
                                Text(if (generatingPrompt) "Building Prompt..." else "Generate Strict Prompt")
                            }
                        }

                        if (prompt.isNotBlank()) {
                            item {
                                Card(
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
                                    border = BorderStroke(1.dp, StudioColors.ElectricCyan.copy(alpha = 0.4f))
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        StatusPill("$promptAssetCount FILES · ~${promptTokensEst / 1000}K TOKENS · ${prompt.length / 1024} KB", StudioColors.ElectricCyan)
                                        OutlinedTextField(value = promptPreview, onValueChange = {}, readOnly = true, modifier = Modifier.fillMaxWidth().height(95.dp), shape = RoundedCornerShape(10.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Button(onClick = { promptSavePick.launch("SFX_Prompt_${promptAssetCount}.txt") }, enabled = !savingPrompt, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                                                Text("Save TXT", fontSize = 11.sp)
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    if (prompt.length <= 200_000) {
                                                        copyText(ctx, prompt); status = "Copied!"
                                                    } else status = "Too large for clipboard — tap Save TXT"
                                                },
                                                enabled = prompt.length <= 200_000,
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(10.dp)
                                            ) { Text("Copy", fontSize = 11.sp) }
                                            OutlinedButton(
                                                onClick = {
                                                    val share = Intent(Intent.ACTION_SEND).apply {
                                                        type = "text/plain"
                                                        putExtra(Intent.EXTRA_TEXT, prompt.take(180_000))
                                                    }
                                                    runCatching { ctx.startActivity(Intent.createChooser(share, "Send Prompt to AI")) }
                                                },
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(10.dp)
                                            ) { Text("Share", fontSize = 11.sp) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 1-Screen Fixed-Height "I Have Code"
                "import" -> {
                    Column(
                        modifier = Modifier.padding(paddingValues).fillMaxSize().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("I Have Code", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextPrimary)

                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
                            border = BorderStroke(1.dp, if (video != null) StudioColors.ElectricCyan.copy(alpha = 0.5f) else StudioColors.BorderSubtle)
                        ) {
                            Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(Icons.Default.VideoFile, null, tint = if (video != null) StudioColors.ElectricCyan else StudioColors.NeonPink)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("1. Source Video", fontSize = 11.sp, color = StudioColors.TextSecondary)
                                    Text(videoName, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = StudioColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Button(onClick = { videoPick.launch(arrayOf("video/*")) }, shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                                    Text(if (video == null) "Select" else "Change", fontSize = 12.sp)
                                }
                            }
                        }

                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
                            border = BorderStroke(1.dp, StudioColors.BorderSubtle)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("2. AI JSON (Auto-Links Device SFX)", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextPrimary)
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(
                                            onClick = {
                                                val clip = readClipboard(ctx)
                                                if (clip.isNotBlank()) { raw = clip; status = "Pasted (${clip.length} chars)" }
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) { Text("Paste", fontSize = 11.sp) }
                                        TextButton(
                                            onClick = { jsonPick.launch(arrayOf("application/json", "text/*", "*/*")) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) { Text("File", fontSize = 11.sp) }
                                        if (raw.isNotEmpty()) {
                                            TextButton(onClick = { raw = "" }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                                                Text("Clear", fontSize = 11.sp, color = StudioColors.DangerRed)
                                            }
                                        }
                                    }
                                }

                                // Fixed 130dp height — ZERO long scrolling!
                                OutlinedTextField(
                                    value = raw,
                                    onValueChange = { raw = it },
                                    modifier = Modifier.fillMaxWidth().height(130.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    placeholder = { Text("Tap Paste above — auto-repairs JSON & links device SFX...", fontSize = 12.sp) }
                                )

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = keepExistingLinksOnReimport, onCheckedChange = { keepExistingLinksOnReimport = it })
                                    Text("Preserve existing manual links on re-import", fontSize = 11.sp, color = StudioColors.TextSecondary)
                                }
                            }
                        }

                        Glossy3DButton(
                            text = "Validate, Auto-Link & Open VISHU Studio",
                            onClick = { runValidateAndOpen() },
                            enabled = raw.isNotBlank(),
                            modifier = Modifier.fillMaxWidth().height(52.dp)
                        )

                        if (aiApiConfig.isReady && raw.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    appScope.launch {
                                        aiRepairingJson = true
                                        status = "AI fixing JSON syntax..."
                                        when (val res = AiApiClient.repairBrokenJson(aiApiConfig, raw)) {
                                            is AiApiResult.Success -> {
                                                raw = res.text
                                                status = "AI repaired JSON! Tap Validate above."
                                            }
                                            is AiApiResult.Error -> status = "AI Repair skipped: ${res.message}"
                                        }
                                        aiRepairingJson = false
                                    }
                                },
                                enabled = !aiRepairingJson,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Default.SmartToy, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (aiRepairingJson) "AI Fixing JSON..." else "AI Fix Broken JSON Syntax (Light)", fontSize = 12.sp)
                            }
                        }

                        Text(status, color = StudioColors.ElectricCyan, fontSize = 12.sp)
                    }
                }

                "projects" -> {
                    LazyColumn(
                        modifier = Modifier.padding(paddingValues).fillMaxSize().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Saved Projects", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextPrimary)
                                Row {
                                    TextButton(onClick = { sfxProjImportPick.launch(arrayOf("application/json", "*/*")) }) {
                                        Text("Import .sfxproj", fontSize = 11.sp, color = StudioColors.ElectricCyan)
                                    }
                                    IconButton(onClick = { appScope.launch { savedProjects = withContext(Dispatchers.IO) { ProjectLibrary.load(ctx) } } }) {
                                        Icon(Icons.Default.Refresh, null, tint = StudioColors.TextSecondary)
                                    }
                                }
                            }
                        }
                        if (savedProjects.isEmpty()) {
                            item { Text("No saved projects yet.", color = StudioColors.TextDim, fontSize = 13.sp) }
                        }
                        items(savedProjects, key = { it.id }) { saved ->
                            Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass), border = BorderStroke(1.dp, StudioColors.BorderSubtle)) {
                                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(saved.name, color = StudioColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    Text("${saved.events.size} cues · ${saved.assets.count { it.uri != null }}/${saved.assets.size} linked · ${saved.videoName}", color = StudioColors.TextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Button(onClick = { openSavedProject(saved) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("Open", fontSize = 12.sp) }
                                        OutlinedButton(onClick = { renameTarget = saved; renameValue = saved.name }, shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { Icon(Icons.Default.Edit, null, modifier = Modifier.size(16.dp)) }
                                        OutlinedButton(onClick = { pendingExportProjectFile = saved; sfxProjExportPick.launch("${saved.name}.sfxproj") }, shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { Icon(Icons.Default.Share, null, modifier = Modifier.size(16.dp)) }
                                        OutlinedButton(onClick = { appScope.launch { savedProjects = withContext(Dispatchers.IO) { ProjectLibrary.duplicate(ctx, saved.id); ProjectLibrary.load(ctx) } } }, shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp)) }
                                        OutlinedButton(onClick = { appScope.launch { savedProjects = withContext(Dispatchers.IO) { ProjectLibrary.delete(ctx, saved.id); ProjectLibrary.load(ctx) }; if (activeSavedId == saved.id) activeSavedId = null } }, shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { Icon(Icons.Default.Delete, null, tint = StudioColors.DangerRed, modifier = Modifier.size(16.dp)) }
                                    }
                                }
                            }
                        }
                    }
                }

                "library" -> {
                    val replaceTarget = assets.firstOrNull { it.id == replaceTargetAssetId }
                    val isSelecting = replaceTarget != null || addingManualCueAtMs != null
                    AudioLibraryRoute(
                        modifier = Modifier.padding(paddingValues),
                        selectionMode = isSelecting,
                        initialCategoryId = replaceTarget?.libraryCategoryId,
                        onCancelSelection = {
                            replaceTargetAssetId = null
                            addingManualCueAtMs = null
                            page = "timeline"
                        },
                        onSelectAsset = { chosen ->
                            val addAt = addingManualCueAtMs
                            if (addAt != null && project != null) {
                                pushUndoState()
                                val p = project!!
                                val newAssetId = "MANUAL_${System.currentTimeMillis() % 100000}"
                                val newSlot = AssetSlot(
                                    id = newAssetId,
                                    filename = chosen.fileName,
                                    type = chosen.assetType.lowercase(),
                                    description = "Manual cue",
                                    required = false,
                                    uri = Uri.fromFile(File(ctx.filesDir, chosen.relativePath)),
                                    libraryAssetId = chosen.id,
                                    libraryCategoryId = chosen.categoryId
                                )
                                val cueDur = chosen.durationMs.coerceIn(150L, (p.durationMs - addAt).coerceAtLeast(150L))
                                val endMs = (addAt + cueDur).coerceAtMost(p.durationMs)
                                val newEv = AudioEvent(
                                    id = "CUE_${events.size + 1}_${System.currentTimeMillis() % 1000}",
                                    assetId = newAssetId,
                                    startMs = addAt.coerceAtMost((p.durationMs - 100L).coerceAtLeast(0L)),
                                    endMs = endMs,
                                    durationMs = (endMs - addAt).coerceAtLeast(100L),
                                    layer = if (chosen.assetType.equals("MUSIC", true)) 0 else 1,
                                    volume = if (chosen.assetType.equals("MUSIC", true)) 0.35f else 0.9f,
                                    fadeInMs = 20L,
                                    fadeOutMs = 120L,
                                    pan = 0f,
                                    visualAction = "Added at ${addAt}ms",
                                    reason = "Manual cue"
                                )
                                assets = assets + newSlot
                                events = (events + newEv).sortedBy { it.startMs }
                                project = p.copy(assets = assets, events = events)
                                addingManualCueAtMs = null
                                page = "timeline"
                                status = "Added ${chosen.fileName} at ${addAt}ms"
                            } else if (replaceTarget != null) {
                                pushUndoState()
                                val updatedAssets = assets.map { slot ->
                                    if (slot.id == replaceTarget.id) {
                                        slot.copy(
                                            filename = chosen.fileName,
                                            uri = Uri.fromFile(File(ctx.filesDir, chosen.relativePath)),
                                            libraryAssetId = chosen.id,
                                            libraryCategoryId = chosen.categoryId
                                        )
                                    } else slot
                                }
                                assets = updatedAssets
                                project = project?.copy(assets = updatedAssets)
                                replaceTargetAssetId = null
                                page = "timeline"
                                status = "Swapped with ${chosen.fileName}"
                            }
                        }
                    )
                }

                else -> {
                    val canUndoNow = remember(undoVersion) { undoRedo.canUndo }
                    val canRedoNow = remember(undoVersion) { undoRedo.canRedo }
                    TimelineScreen(
                        modifier = Modifier.padding(paddingValues),
                        ctx = ctx,
                        project = project,
                        video = video,
                        videoName = videoName,
                        assets = assets,
                        events = events,
                        canUndo = canUndoNow,
                        canRedo = canRedoNow,
                        onUndo = { performUndo() },
                        onRedo = { performRedo() },
                        onUpdateProject = { updated ->
                            pushUndoState()
                            project = updated
                        },
                        onEventsChanged = { updatedEvents ->
                            pushUndoState()
                            events = updatedEvents
                        },
                        onAddManualCue = { playhead ->
                            addingManualCueAtMs = playhead
                            page = "library"
                        },
                        onReplaceFromLibrary = { assetId ->
                            replaceTargetAssetId = assetId
                            page = "library"
                        },
                        onPickVideo = { videoPick.launch(arrayOf("video/*")) },
                        onAutoMatchLibrary = { runAutoMatch() },
                        onSmartFillMissing = { runSmartFillMissing() },
                        onBulkPickAudio = { bulkPick.launch(arrayOf("audio/*")) },
                        onPickSingleAudio = { assetId ->
                            pendingAssetId = assetId
                            audioPick.launch(arrayOf("audio/*"))
                        },
                        exporting = exporting,
                        exportProgress = exportProgress,
                        exportStage = exportStage,
                        lastExportedUri = lastExportedUri,
                        onExportGalleryMp4 = { startGalleryExport() },
                        onExportCustomMp4 = {
                            val safe = (project?.name ?: "SFX_Mix").replace(Regex("[^a-zA-Z0-9_-]"), "_").take(28)
                            exportCustomMp4Pick.launch("${safe}_Pro.mp4")
                        },
                        onExportMasterWav = { stem ->
                            pendingStemMode = stem
                            val safe = (project?.name ?: "SFX_Mix").replace(Regex("[^a-zA-Z0-9_-]"), "_").take(24)
                            exportWavPick.launch("${safe}_${stem.name.lowercase()}.wav")
                        },
                        onExportCsvCueSheet = {
                            val safe = (project?.name ?: "SFX_Cues").replace(Regex("[^a-zA-Z0-9_-]"), "_").take(24)
                            csvExportPick.launch("${safe}_CueSheet.csv")
                        },
                        aiApiEnabled = aiApiConfig.isReady,
                        aiCoachAdvice = aiCoachAdvice,
                        aiCoachLoading = aiCoachLoading,
                        onAskAiMixCoach = { qcSummary ->
                            val p = project ?: return@TimelineScreen
                            appScope.launch {
                                aiCoachLoading = true
                                when (val res = AiApiClient.quickMixCoach(aiApiConfig, p, assets, events, qcSummary)) {
                                    is AiApiResult.Success -> aiCoachAdvice = res.text
                                    is AiApiResult.Error -> aiCoachAdvice = "AI Coach: ${res.message}"
                                }
                                aiCoachLoading = false
                            }
                        },
                        onAutoFixQc = {
                            val p = project ?: return@TimelineScreen
                            pushUndoState()
                            val (fixedP, fixedEv) = QualityControlEngine.autoFix(p, assets, events)
                            project = fixedP
                            events = fixedEv
                            status = "QC Auto-Fix applied! Anti-click fades, ducking & limiter enabled."
                        },
                        onCancelExport = {
                            exporter.cancel(); exporting = false; exportProgress = 0f; status = "Export cancelled"
                        },
                        activeSavedId = activeSavedId,
                        onSaveProject = { saveCurrentProject() },
                        status = status
                    )
                }
            }
        }
    }

    if (showAiSettings) {
        AiApiSettingsDialog(
            currentConfig = aiApiConfig,
            onSave = { updated ->
                aiApiConfig = updated
                AiApiStore.save(ctx, updated)
                status = if (updated.isReady) "AI API saved (${updated.model})" else "Local-Only mode active"
            },
            onClearKey = {
                AiApiStore.clearKey(ctx)
                aiApiConfig = AiApiStore.load(ctx)
            },
            onDismiss = { showAiSettings = false }
        )
    }

    val recovery = recoveryCandidate
    if (recovery != null) {
        AlertDialog(
            onDismissRequest = { recoveryCandidate = null },
            title = { Text("Recover previous session?") },
            text = { Text("Autosaved session found: ${recovery.name} (${recovery.events.size} cues). Restore it?") },
            confirmButton = {
                TextButton(onClick = {
                    appScope.launch {
                        val restored = withContext(Dispatchers.IO) {
                            val r = recoveryManager.restoreAsProject("${recovery.project.name} (Recovered)")
                            if (r != null) recoveryManager.clearCheckpoint()
                            r
                        }
                        if (restored != null) {
                            openSavedProject(restored)
                            savedProjects = withContext(Dispatchers.IO) { ProjectLibrary.load(ctx) }
                        }
                        recoveryCandidate = null
                    }
                }) { Text("Recover") }
            },
            dismissButton = { TextButton(onClick = { recoveryCandidate = null }) { Text("Later") } }
        )
    }

    val target = renameTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename project") },
            text = { OutlinedTextField(value = renameValue, onValueChange = { renameValue = it }, singleLine = true, label = { Text("Project name") }) },
            confirmButton = {
                TextButton(onClick = {
                    appScope.launch {
                        savedProjects = withContext(Dispatchers.IO) { ProjectLibrary.rename(ctx, target.id, renameValue); ProjectLibrary.load(ctx) }
                        renameTarget = null
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun StudioQuickTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Glossy3DCard(
        modifier = modifier,
        cornerRadius = 20.dp,
        accentBorder = accent.copy(alpha = 0.55f),
        onClick = onClick
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(icon, null, tint = accent, modifier = Modifier.size(26.dp))
            Text(title, color = StudioColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(subtitle, color = StudioColors.TextSecondary, fontSize = 11.sp, maxLines = 2)
        }
    }
}

fun copyText(ctx: Context, s: String) {
    val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("SFX Master Prompt", s))
}

fun readClipboard(ctx: Context): String {
    val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    return clipboard.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
}

object MasterPrompt {

    fun build(
        logicutCode: String,
        libraryManifest: String = "{}",
        strictLibraryOnly: Boolean = true,
        soundStyle: String = "premium_cinematic",
        language: String = "Hinglish"
    ): String {
        val strictRuleBlock = if (strictLibraryOnly) {
            """
# HARD RULE — DEVICE LIBRARY ONLY (ZERO EXTERNAL DOWNLOADS!)
1. You MUST ONLY pick audio files that ALREADY EXIST inside the User's Offline Audio Library manifest below.
2. NEVER invent a new SFX or music filename that is not in the manifest.
3. NEVER tell the user to download any SFX/music from YouTube, Pixabay, Freesound, or any website. Leave `source_url` as `""` and `source_name` as `"Device Library"`.
4. For EVERY asset you use, copy its EXACT `asset_id` into `"library_asset_id"` and its EXACT `filename` into `"filename"`, and set `"library_match": true`.
5. If an exact niche sound is not in the manifest, pick the CLOSEST matching sound from the manifest and creatively shape it using `pitch` (0.75..1.5), `reverse` (true/false), `fade_in_ms`, `fade_out_ms`, `eq_low_db`, `eq_high_db`, and `volume` (or layer 2 existing device assets).
            """.trimIndent()
        } else {
            """
# USER'S OFFLINE AUDIO LIBRARY — PRIORITY MATCHING RULES
1. Strongly prefer existing assets from the manifest below. Reuse exact `asset_id` in `library_asset_id` and exact `filename` with `"library_match": true`.
2. Only invent a new asset when nothing suitable exists, setting `"library_match": false`.
            """.trimIndent()
        }

        return """
# ROLE
You are a senior cinematic motion-graphics sound designer for **SFX Timeline Editor v3.0 PRO (Android)**. Create a high-impact, clean, non-cluttered sound design JSON for the supplied LogiCut project.

# INPUT: LOGICUT CODE ([ASSETS] + [RECIPE])
${logicutCode.trim()}

$strictRuleBlock

# USER'S OFFLINE AUDIO LIBRARY MANIFEST (AUTHORITATIVE)
${libraryManifest.trim()}

# USER SETTINGS
- Sound direction: $soundStyle
- Output language: $language
- Target app: SFX Timeline Editor v3.0 PRO (supports pitch, reverse, 3-band EQ, HPF, fade_curve, pan, voice-aware ducking, -14 LUFS).

# REQUIRED VIDEO INPUT
Inspect the attached exported video as final visual truth; cross-check against the LogiCut RECIPE for exact millisecond timing.

# SOUND DESIGN & MIXING RULES
- Place sounds on every meaningful visual entrance, reveal, impact, text pop, transition, camera move, and emphasis beat — without clutter.
- Include background music from the user's offline library (if available in manifest) with `music_ducking: true`.
- Use integer milliseconds; `duration_ms = end_ms - start_ms`; every event must stay within `project.video_duration_ms`.
- You may use v3.0 Pro DSP fields per event: `pitch` (0.75..1.5), `reverse` (true/false), `fade_curve` ("linear"|"exp"|"scurve"), `eq_low_db` (-12..12), `eq_high_db` (-12..12), `hpf_enabled` (true/false).

# STRICT OUTPUT
Return ONLY one valid JSON object (no markdown fences, no commentary):
{
  "schema_version": "1.1",
  "project": {
    "project_name": "Motion Graphics Sound Design",
    "video_duration_ms": 0,
    "fps": 30,
    "language": "$language",
    "sound_style": "$soundStyle"
  },
  "audio_settings": {
    "preserve_original_audio": true,
    "sample_rate": 48000,
    "master_volume": 1.0,
    "target_lufs": -14,
    "true_peak_db": -1
  },
  "assets": [
    {
      "id": "SFX_001",
      "filename": "<EXACT filename from manifest>",
      "type": "sfx",
      "description": "...",
      "required": true,
      "source_name": "Device Library",
      "source_url": "",
      "library_match": true,
      "library_asset_id": "<EXACT asset_id from manifest>"
    }
  ],
  "timeline": [
    {
      "event_id": "EVENT_001",
      "asset_id": "SFX_001",
      "start_ms": 500,
      "end_ms": 1400,
      "duration_ms": 900,
      "layer": 1,
      "volume": 0.85,
      "fade_in_ms": 20,
      "fade_out_ms": 200,
      "fade_curve": "scurve",
      "pan": 0.0,
      "pitch": 1.0,
      "reverse": false,
      "priority": "high",
      "ducking_enabled": true,
      "visual_action": "Hero title slams in",
      "reason": "..."
    }
  ],
  "mixing": {
    "music_ducking": true,
    "prevent_clipping": true,
    "master_fade_out_ms": 1200
  }
}
        """.trimIndent()
    }
}
