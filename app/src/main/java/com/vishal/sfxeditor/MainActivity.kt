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
import com.vishal.sfxeditor.ui.StatusPill
import com.vishal.sfxeditor.ui.StudioColors
import com.vishal.sfxeditor.ui.StudioTheme
import com.vishal.sfxeditor.ui.TimelineScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

fun displayName(ctx: Context, u: Uri): String {
    return try {
        ctx.contentResolver.query(
            u,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use {
            if (it.moveToFirst()) it.getString(0)
            else u.lastPathSegment ?: "file"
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
    var generatingPrompt by remember { mutableStateOf(false) }
    var savingPrompt by remember { mutableStateOf(false) }

    var raw by remember { mutableStateOf("") }
    var savedProjects by remember { mutableStateOf<List<SavedProject>>(emptyList()) }

    var activeSavedId by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<SavedProject?>(null) }
    var renameValue by remember { mutableStateOf("") }
    var video by remember { mutableStateOf<Uri?>(null) }
    var videoName by remember { mutableStateOf("No video selected") }

    var project by remember { mutableStateOf<SfxProject?>(null) }
    var assets by remember { mutableStateOf<List<AssetSlot>>(emptyList()) }
    var events by remember { mutableStateOf<List<AudioEvent>>(emptyList()) }
    val recoveryManager = remember(ctx) { ProjectRecoveryManager(ctx) }
    var recoveryCandidate by remember { mutableStateOf<SavedProject?>(null) }

    var pendingAssetId by remember { mutableStateOf<String?>(null) }
    var replaceTargetAssetId by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("Ready") }

    val exporter = remember(ctx) { TimelineExporter(ctx) }
    var exporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var exportStage by remember { mutableStateOf("Preparing...") }

    // Load saved projects & recovery checkpoint off the Main Thread
    LaunchedEffect(ctx) {
        val (loaded, checkpoint) = withContext(Dispatchers.IO) {
            ProjectLibrary.load(ctx) to recoveryManager.getCheckpoint()
        }
        savedProjects = loaded
        recoveryCandidate = checkpoint
    }

    fun persist(uri: Uri) {
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    fun saveCurrentProject() {
        val p = project
        if (p == null) {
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
        project = item.project
        assets = item.assets
        events = item.events
        video = item.videoUri.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
        videoName = item.videoName
        activeSavedId = item.id
        page = "timeline"
        status = "Project loaded · autosave active"
    }

    // Debounced async autosave (runs on Dispatchers.IO so UI never stutters!)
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

    val videoPick = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { u ->
        if (u != null) {
            video = u
            persist(u)
            appScope.launch {
                videoName = withContext(Dispatchers.IO) { displayName(ctx, u) }
                status = "Video selected: $videoName"
            }
        }
    }

    val jsonPick = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { u ->
        if (u != null) {
            appScope.launch {
                try {
                    val text = withContext(Dispatchers.IO) {
                        ctx.contentResolver.openInputStream(u)
                            ?.bufferedReader()
                            ?.use { it.readText() } ?: ""
                    }
                    raw = text
                    persist(u)
                    status = "JSON file loaded (${text.length} chars)"
                } catch (e: Exception) {
                    status = "JSON read failed: ${e.message}"
                }
            }
        }
    }

    val audioPick = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { u ->
        val targetId = pendingAssetId
        if (u != null && targetId != null) {
            persist(u)
            appScope.launch {
                val pickedName = withContext(Dispatchers.IO) { displayName(ctx, u) }
                val updated = assets.map {
                    if (it.id == targetId) it.copy(uri = u, filename = pickedName) else it
                }
                assets = updated
                project = project?.copy(assets = updated)
                pendingAssetId = null
                status = "Linked $pickedName"
            }
        }
    }

    val bulkPick = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { list ->
        if (list.isNotEmpty()) {
            appScope.launch {
                status = "Matching ${list.size} audio files..."
                val updated = withContext(Dispatchers.IO) {
                    list.forEach { persist(it) }
                    val pool = list.map { uri -> uri to displayName(ctx, uri) }.toMutableList()
                    assets.map { a ->
                        if (a.uri != null) {
                            a
                        } else {
                            val exactIdx = pool.indexOfFirst { (_, name) ->
                                name.equals(a.filename, true)
                            }
                            val matchIdx = if (exactIdx >= 0) exactIdx else pool.indexOfFirst { (_, name) ->
                                name.startsWith(a.id, true)
                            }
                            if (matchIdx >= 0) {
                                val (matchedUri, _) = pool.removeAt(matchIdx)
                                a.copy(uri = matchedUri)
                            } else a
                        }
                    }
                }
                assets = updated
                project = project?.copy(assets = updated)
                val linkedCount = updated.count { it.uri != null }
                status = "Bulk match done: $linkedCount/${updated.size} linked"
            }
        }
    }

    val promptSavePick = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { dest ->
        val textToSave = prompt
        if (dest != null && textToSave.isNotBlank()) {
            appScope.launch {
                savingPrompt = true
                try {
                    withContext(Dispatchers.IO) {
                        ctx.contentResolver.openOutputStream(dest, "wt")
                            ?.bufferedWriter(Charsets.UTF_8)
                            ?.use { it.write(textToSave) }
                            ?: error("Could not open destination")
                    }
                    status = "Prompt saved as TXT. Attach it to your AI chat."
                } catch (e: Exception) {
                    status = "Save failed: ${e.message}"
                } finally {
                    savingPrompt = false
                }
            }
        }
    }

    val exportPick = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("video/mp4")
    ) { dest ->
        val p = project
        val v = video
        if (dest != null && p != null && v != null) {
            exporting = true
            exportProgress = 0.02f
            exportStage = "Preparing audio mix..."
            val exportProject = p.copy(assets = assets, events = events)

            exporter.exportToUri(
                project = exportProject,
                videoUri = v,
                destinationUri = dest,
                callback = object : TimelineExporter.Callback {
                    override fun onProgress(percent: Int, stageLabel: String) {
                        exportProgress = (percent / 100f).coerceIn(0f, 1f)
                        exportStage = stageLabel
                    }

                    override fun onComplete(summary: String) {
                        exporting = false
                        exportProgress = 1f
                        exportStage = "Complete"
                        status = summary
                    }

                    override fun onError(message: String) {
                        exporting = false
                        exportProgress = 0f
                        exportStage = ""
                        status = "Export stopped: $message"
                    }
                }
            )
        }
    }

    fun runValidateAndOpen() {
        appScope.launch {
            try {
                status = "Validating JSON & auto-matching offline library..."
                val (resolvedProject, resolution) = withContext(Dispatchers.IO) {
                    val parsed = ProjectParser.parse(raw)
                    val dao = LibraryDatabase.getDatabase(ctx).libraryDao()
                    val res = AutoAssetResolver.resolve(ctx, parsed.assets, dao)
                    parsed.copy(assets = res.assets) to res
                }
                project = resolvedProject
                assets = resolution.assets
                events = resolvedProject.events
                activeSavedId = null
                page = "timeline"
                status = "Loaded ${resolvedProject.events.size} cues · ${resolution.matched} linked, ${resolution.missing} missing"
            } catch (e: Exception) {
                status = "JSON Error: ${e.message}"
            }
        }
    }

    fun runAutoMatch() {
        val p = project ?: return
        appScope.launch {
            status = "Matching offline library..."
            val res = withContext(Dispatchers.IO) {
                val dao = LibraryDatabase.getDatabase(ctx).libraryDao()
                AutoAssetResolver.resolve(ctx, assets, dao)
            }
            assets = res.assets
            project = p.copy(assets = res.assets)
            status = "Library match: ${res.matched} linked · ${res.missing} missing"
        }
    }

    StudioTheme {
        Scaffold(
            containerColor = StudioColors.BgObsidian,
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.GraphicEq,
                                contentDescription = null,
                                tint = StudioColors.NeonPink
                            )
                            Column {
                                Text(
                                    "SFX STUDIO",
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 17.sp,
                                    color = StudioColors.TextPrimary
                                )
                                Text(
                                    "v2.0 · Offline Cinema Sound Engine",
                                    fontSize = 10.sp,
                                    color = StudioColors.ElectricCyan
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = StudioColors.SurfaceElevated
                    )
                )
            },
            bottomBar = {
                NavigationBar(
                    containerColor = StudioColors.SurfaceElevated,
                    tonalElevation = 0.dp
                ) {
                    listOf(
                        Triple("home", "Home", Icons.Default.Home),
                        Triple("get", "Prompt", Icons.Default.AutoAwesome),
                        Triple("import", "Code", Icons.Default.Code),
                        Triple("timeline", "Timeline", Icons.Default.Tune),
                        Triple("library", "Library", Icons.Default.LibraryMusic),
                        Triple("projects", "Saved", Icons.Default.Folder)
                    ).forEach { (key, label, icon) ->
                        NavigationBarItem(
                            selected = page == key,
                            onClick = {
                                if (key == "projects") {
                                    appScope.launch {
                                        savedProjects = withContext(Dispatchers.IO) { ProjectLibrary.load(ctx) }
                                    }
                                }
                                page = key
                            },
                            icon = { Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp)) },
                            label = {
                                Text(
                                    label,
                                    fontSize = 10.sp,
                                    fontWeight = if (page == key) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color(0xFF1D0713),
                                selectedTextColor = StudioColors.NeonPink,
                                indicatorColor = StudioColors.NeonPink,
                                unselectedIconColor = StudioColors.TextDim,
                                unselectedTextColor = StudioColors.TextDim
                            )
                        )
                    }
                }
            }
        ) { paddingValues ->
            when (page) {
                "home" -> {
                    LazyColumn(
                        modifier = Modifier
                            .padding(paddingValues)
                            .fillMaxSize()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Card(
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = StudioColors.CardHighlight),
                                border = BorderStroke(1.dp, StudioColors.NeonPink.copy(alpha = 0.35f))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    StatusPill("V2 STUDIO ENGINE", StudioColors.ElectricCyan)
                                    Text(
                                        "Cinema SFX Workflow",
                                        fontSize = 22.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = StudioColors.TextPrimary
                                    )
                                    Text(
                                        "LogiCut Recipe → Master Prompt → AI JSON → Unified Timeline → Crash-Free MP4",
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
                                StudioQuickTile(
                                    title = "Get Prompt",
                                    subtitle = "Build AI prompt + library list",
                                    icon = Icons.Default.AutoAwesome,
                                    accent = StudioColors.NeonPink,
                                    modifier = Modifier.weight(1f)
                                ) { page = "get" }

                                StudioQuickTile(
                                    title = "I Have Code",
                                    subtitle = "Paste JSON & pick video",
                                    icon = Icons.Default.Code,
                                    accent = StudioColors.ElectricCyan,
                                    modifier = Modifier.weight(1f)
                                ) { page = "import" }
                            }
                        }

                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                StudioQuickTile(
                                    title = "Timeline",
                                    subtitle = "Volume, tune & MP4 export",
                                    icon = Icons.Default.Tune,
                                    accent = StudioColors.Lavender,
                                    modifier = Modifier.weight(1f)
                                ) { page = "timeline" }

                                StudioQuickTile(
                                    title = "SFX Library",
                                    subtitle = "Fast offline audio manager",
                                    icon = Icons.Default.LibraryMusic,
                                    accent = StudioColors.SuccessGreen,
                                    modifier = Modifier.weight(1f)
                                ) { page = "library" }
                            }
                        }

                        item {
                            StudioQuickTile(
                                title = "Saved Projects (${savedProjects.size})",
                                subtitle = "Reopen, rename, duplicate or delete local projects",
                                icon = Icons.Default.Folder,
                                accent = StudioColors.AmberWarn,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                appScope.launch {
                                    savedProjects = withContext(Dispatchers.IO) { ProjectLibrary.load(ctx) }
                                }
                                page = "projects"
                            }
                        }
                    }
                }

                "get" -> {
                    LazyColumn(
                        modifier = Modifier
                            .padding(paddingValues)
                            .fillMaxSize()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text("Master Prompt", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextPrimary)
                                    Text("Premium Cinematic · Hinglish", fontSize = 11.sp, color = StudioColors.NeonPinkSoft)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            val clip = readClipboard(ctx)
                                            if (clip.isNotBlank()) {
                                                logicutCode = clip
                                                status = "Pasted from clipboard"
                                            }
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Paste", fontSize = 12.sp)
                                    }
                                    if (logicutCode.isNotEmpty()) {
                                        IconButton(onClick = { logicutCode = "" }) {
                                            Icon(Icons.Default.Clear, contentDescription = "Clear", tint = StudioColors.TextDim)
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            // Fixed compact height so pasting long LogiCut recipes NEVER forces infinite scroll!
                            OutlinedTextField(
                                value = logicutCode,
                                onValueChange = { logicutCode = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(150.dp),
                                shape = RoundedCornerShape(14.dp),
                                label = { Text("Paste LogiCut [ASSETS] + [RECIPE]") }
                            )
                        }

                        item {
                            Button(
                                onClick = {
                                    appScope.launch {
                                        if (generatingPrompt) return@launch
                                        generatingPrompt = true
                                        prompt = ""
                                        promptPreview = ""
                                        status = "Building offline library manifest..."
                                        try {
                                            val (generated, count, folderCount) = withContext(Dispatchers.IO) {
                                                val dao = LibraryDatabase.getDatabase(ctx).libraryDao()
                                                val libraryAssets = dao.getAllAssets().first()
                                                val libraryCategories = dao.getAllCategories().first()
                                                val manifest = LibraryManifestBuilder.build(
                                                    assets = libraryAssets,
                                                    categories = libraryCategories
                                                ).toString()
                                                Triple(
                                                    MasterPrompt.build(logicutCode, manifest),
                                                    libraryAssets.size,
                                                    libraryCategories.size
                                                )
                                            }
                                            prompt = generated
                                            promptPreview = generated.take(1200)
                                            promptAssetCount = count
                                            status = "Prompt ready ($count assets, $folderCount folders)"
                                        } catch (e: Exception) {
                                            status = "Error: ${e.message}"
                                        } finally {
                                            generatingPrompt = false
                                        }
                                    }
                                },
                                enabled = !generatingPrompt &&
                                    logicutCode.contains("[RECIPE]") &&
                                    logicutCode.contains("[ASSETS]"),
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(if (generatingPrompt) "Building Prompt..." else "Generate Master Prompt")
                            }
                        }

                        if (generatingPrompt) {
                            item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
                        }

                        if (prompt.isNotBlank()) {
                            item {
                                Card(
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
                                    border = BorderStroke(1.dp, StudioColors.ElectricCyan.copy(alpha = 0.4f))
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        StatusPill("READY · $promptAssetCount LIBRARY ASSETS", StudioColors.ElectricCyan)
                                        OutlinedTextField(
                                            value = promptPreview,
                                            onValueChange = {},
                                            readOnly = true,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(110.dp),
                                            shape = RoundedCornerShape(10.dp)
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(
                                                onClick = {
                                                    promptSavePick.launch("SFX_Prompt_${promptAssetCount}_assets.txt")
                                                },
                                                enabled = !savingPrompt,
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Save TXT", fontSize = 12.sp)
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    if (prompt.length <= 200_000) {
                                                        copyText(ctx, prompt)
                                                        status = "Full prompt copied"
                                                    } else {
                                                        status = "Prompt is large — use Save TXT instead"
                                                    }
                                                },
                                                enabled = prompt.length <= 200_000,
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Copy", fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // REDESIGNED "I HAVE CODE" — Compact 1-Screen Layout (NO endless scrolling!)
                "import" -> {
                    Column(
                        modifier = Modifier
                            .padding(paddingValues)
                            .fillMaxSize()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            "I Have Code",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = StudioColors.TextPrimary
                        )

                        // Step 1: Compact Video Selector Card
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
                            border = BorderStroke(
                                1.dp,
                                if (video != null) StudioColors.ElectricCyan.copy(alpha = 0.5f) else StudioColors.BorderSubtle
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    Icons.Default.VideoFile,
                                    contentDescription = null,
                                    tint = if (video != null) StudioColors.ElectricCyan else StudioColors.NeonPink
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "1. Source Video",
                                        fontSize = 11.sp,
                                        color = StudioColors.TextSecondary
                                    )
                                    Text(
                                        videoName,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = StudioColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Button(
                                    onClick = { videoPick.launch(arrayOf("video/*")) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(if (video == null) "Select" else "Change", fontSize = 12.sp)
                                }
                            }
                        }

                        // Step 2: Fixed-Height JSON Box + Instant Paste & File Import (Zero Long Scroll!)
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
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        "2. AI Timeline JSON",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = StudioColors.TextPrimary
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TextButton(
                                            onClick = {
                                                val clip = readClipboard(ctx)
                                                if (clip.isNotBlank()) {
                                                    raw = clip
                                                    status = "Pasted JSON (${clip.length} chars)"
                                                } else {
                                                    status = "Clipboard is empty"
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(3.dp))
                                            Text("Paste", fontSize = 11.sp)
                                        }
                                        TextButton(
                                            onClick = {
                                                jsonPick.launch(arrayOf("application/json", "text/*", "*/*"))
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(3.dp))
                                            Text("File", fontSize = 11.sp)
                                        }
                                        if (raw.isNotEmpty()) {
                                            TextButton(
                                                onClick = { raw = "" },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                Text("Clear", fontSize = 11.sp, color = StudioColors.DangerRed)
                                            }
                                        }
                                    }
                                }

                                // LOCKED COMPACT HEIGHT (130dp) — scrolls internally, NEVER pushes button off-screen!
                                OutlinedTextField(
                                    value = raw,
                                    onValueChange = { raw = it },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(130.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    placeholder = {
                                        Text("Tap 'Paste' above or drop your AI JSON here...", fontSize = 12.sp)
                                    }
                                )

                                if (raw.isNotBlank()) {
                                    Text(
                                        "${raw.length} characters ready",
                                        fontSize = 11.sp,
                                        color = StudioColors.ElectricCyan
                                    )
                                }
                            }
                        }

                        // Step 3: Validate & Open Timeline — ALWAYS visible without scrolling!
                        Button(
                            onClick = { runValidateAndOpen() },
                            enabled = raw.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Verified, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Validate & Open Timeline", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }

                        Text(
                            status,
                            color = StudioColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }

                "projects" -> {
                    LazyColumn(
                        modifier = Modifier
                            .padding(paddingValues)
                            .fillMaxSize()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Saved Projects", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextPrimary)
                                IconButton(
                                    onClick = {
                                        appScope.launch {
                                            savedProjects = withContext(Dispatchers.IO) { ProjectLibrary.load(ctx) }
                                        }
                                    }
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = StudioColors.ElectricCyan)
                                }
                            }
                        }

                        if (savedProjects.isEmpty()) {
                            item {
                                Text(
                                    "No saved projects yet. Projects autosave once opened.",
                                    color = StudioColors.TextDim,
                                    fontSize = 13.sp
                                )
                            }
                        }

                        items(savedProjects, key = { it.id }) { saved ->
                            Card(
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
                                border = BorderStroke(1.dp, StudioColors.BorderSubtle)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(saved.name, color = StudioColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    Text(
                                        "${saved.events.size} cues · ${saved.assets.count { it.uri != null }}/${saved.assets.size} linked · ${saved.videoName}",
                                        color = StudioColors.TextSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Button(
                                            onClick = { openSavedProject(saved) },
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Text("Open", fontSize = 12.sp)
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                renameTarget = saved
                                                renameValue = saved.name
                                            },
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Icon(Icons.Default.Edit, contentDescription = "Rename", modifier = Modifier.size(16.dp))
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                appScope.launch {
                                                    savedProjects = withContext(Dispatchers.IO) {
                                                        ProjectLibrary.duplicate(ctx, saved.id)
                                                        ProjectLibrary.load(ctx)
                                                    }
                                                }
                                            },
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate", modifier = Modifier.size(16.dp))
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                appScope.launch {
                                                    savedProjects = withContext(Dispatchers.IO) {
                                                        ProjectLibrary.delete(ctx, saved.id)
                                                        ProjectLibrary.load(ctx)
                                                    }
                                                    if (activeSavedId == saved.id) activeSavedId = null
                                                }
                                            },
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = StudioColors.DangerRed, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                "library" -> {
                    val replaceTarget = assets.firstOrNull { it.id == replaceTargetAssetId }
                    AudioLibraryRoute(
                        modifier = Modifier.padding(paddingValues),
                        selectionMode = replaceTarget != null,
                        initialCategoryId = replaceTarget?.libraryCategoryId,
                        onCancelSelection = {
                            replaceTargetAssetId = null
                            page = "timeline"
                        },
                        onSelectAsset = { chosen ->
                            val target = replaceTarget ?: return@AudioLibraryRoute
                            val updatedAssets = assets.map { slot ->
                                if (slot.id == target.id) {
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
                            status = "Linked ${chosen.fileName}"
                        }
                    )
                }

                else -> {
                    TimelineScreen(
                        modifier = Modifier.padding(paddingValues),
                        ctx = ctx,
                        project = project,
                        video = video,
                        videoName = videoName,
                        assets = assets,
                        events = events,
                        onUpdateProject = { updated -> project = updated },
                        onEventsChanged = { updatedEvents -> events = updatedEvents },
                        onReplaceFromLibrary = { assetId ->
                            replaceTargetAssetId = assetId
                            page = "library"
                        },
                        onPickVideo = { videoPick.launch(arrayOf("video/*")) },
                        onAutoMatchLibrary = { runAutoMatch() },
                        onBulkPickAudio = { bulkPick.launch(arrayOf("audio/*")) },
                        onPickSingleAudio = { assetId ->
                            pendingAssetId = assetId
                            audioPick.launch(arrayOf("audio/*"))
                        },
                        exporting = exporting,
                        exportProgress = exportProgress,
                        exportStage = exportStage,
                        onExport = {
                            val safeName = (project?.name ?: "SFX_Mix")
                                .replace(Regex("[^a-zA-Z0-9_-]"), "_")
                                .take(32)
                            exportPick.launch("${safeName}_Final.mp4")
                        },
                        onCancelExport = {
                            exporter.cancel()
                            exporting = false
                            exportProgress = 0f
                            status = "Export cancelled"
                        },
                        activeSavedId = activeSavedId,
                        onSaveProject = { saveCurrentProject() },
                        status = status
                    )
                }
            }
        }
    }

    // Recovery Dialog
    val recovery = recoveryCandidate
    if (recovery != null) {
        AlertDialog(
            onDismissRequest = { recoveryCandidate = null },
            title = { Text("Recover previous session?") },
            text = {
                Text("Autosaved session found: ${recovery.name} (${recovery.events.size} cues). Restore it?")
            },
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
            dismissButton = {
                TextButton(onClick = { recoveryCandidate = null }) { Text("Later") }
            }
        )
    }

    // Rename Dialog
    val target = renameTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename project") },
            text = {
                OutlinedTextField(
                    value = renameValue,
                    onValueChange = { renameValue = it },
                    singleLine = true,
                    label = { Text("Project name") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    appScope.launch {
                        savedProjects = withContext(Dispatchers.IO) {
                            ProjectLibrary.rename(ctx, target.id, renameValue)
                            ProjectLibrary.load(ctx)
                        }
                        renameTarget = null
                    }
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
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
    Card(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(26.dp))
            Text(title, color = StudioColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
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
        libraryManifest: String = "{}"
    ): String = """

# ROLE

You are a senior cinematic motion-graphics sound designer, sound editor and audio asset researcher. Create a premium, high-impact sound design plan for the supplied LogiCut motion-graphics project.

# INPUT: LOGICUT CODE

The user is supplying the original LogiCut output below. It contains [ASSETS] and [RECIPE]. Parse both sections carefully. [ASSETS] describes visual source objects; [RECIPE] is the visual animation timeline. This is NOT an audio recipe.

${logicutCode.trim()}

# USER'S OFFLINE AUDIO LIBRARY — EXACT MATCHING RULES

The following manifest is the user's actual offline SFX and Music Library. It is authoritative for assets that already exist on the device:

${libraryManifest.trim()}

When designing the sound plan:
1. Inspect the manifest before inventing any new audio asset.
2. If an existing library asset is suitable, reuse its exact asset_id and exact filename. Do not rename it, change its extension, or create a near-duplicate filename.
3. Use the manifest's exact type (sfx or music), folder_path, and category when referring to an existing asset.
4. If no existing asset is suitable, create a new unique asset ID and a descriptive filename. Mark it as not present in the offline library by adding `"library_match": false` and do not pretend it is available locally.
5. For reused assets, add `"library_match": true` and `"library_asset_id": "<exact asset_id>"` to that asset object.
6. Keep the output's `assets` and `timeline` references internally consistent. Every timeline asset_id must match an asset object.
7. Do not claim that the app can download or fetch source_url. The app only performs offline matching against this manifest.

# USER SETTINGS

Sound direction: premium_cinematic
Output language: Hinglish
Target application: SFX Timeline Editor v2.0 for Android.

# REQUIRED VIDEO INPUT

The user must also attach the final exported motion-graphics video. Use the LogiCut RECIPE to understand intended events and approximate timing, then inspect the rendered video to verify what actually appears and when. The rendered video is the final visual source of truth. Do not assume every recipe line is visible exactly as authored. If no video is attached or frame inspection is unavailable, state this clearly and lower timing confidence. Never pretend to have inspected frames.

# SOUND DESIGN — EVERY MEANINGFUL MOTION

Design sound for meaningful visual events, not merely scene changes. Inspect every object/image entrance, exit, pop, scale, slide, drop, slam, rotation and transformation; text character reveals, typing, counters, labels and title impacts; cards, panels, grids, icons, shapes, rings, lines and particles; camera push-ins, zooms, shakes, pans and scene transitions; visible real-world actions; reveals, pauses, emphasis beats and ending. Match sound character, direction, weight and duration to the movement. Use tasteful combinations such as tight transient + low impact + short tail when appropriate. Give major hero movements strong cinematic accents; give minor movements controlled micro-sounds. Do not put a loud impact on every element. Avoid cheap/cartoon sounds, generic repeated whooshes, harsh clicks, excessive bass and clutter. Preserve narration intelligibility and use intentional silence where stronger.

# BACKGROUND MUSIC — REQUIRED

Always include a suitable background music bed unless the user explicitly disables it. Select music based on topic, emotion, pacing and visual style. Recommend a real, currently discoverable track or a specific usable music search result. Include intro, transitions, loop/continuity plan and end fade. Keep music beneath narration and duck it during speech and important SFX. Do not invent track titles or URLs.

# REAL, FINDABLE AUDIO ASSETS — CRITICAL

Recommend assets that actually exist and can be found online. Search the web when available; prioritize established libraries and actual YouTube videos/pages. For each asset provide exact filename for the app slot, unique ID, type (sfx or music), category and concise description; a precise search_phrase; source_name and direct source_url to the actual asset page/video or search results page; suggested duration and a reason linking it to the visual event. Never fabricate a track, asset, page, URL, availability or download. If you cannot verify an exact asset, provide a clearly labelled search URL/query rather than pretending it is a direct download. Prefer downloadable results. License details are not needed in the output. Do not instruct the user to bypass access controls or download restrictions.

# TIMING AND JSON

Use milliseconds. Derive timestamps from actual video frames where possible, cross-check against LogiCut recipe. Include source_frame and timing_confidence (high/medium/low). Use actual FPS. Every event must fit video duration; duration_ms = end_ms - start_ms. Create separate events for each distinct sound layer. Use enough events to cover meaningful motion throughout, but avoid overdesign. Include fade_in_ms, fade_out_ms, volume 0..1, pan -1..1, layer, priority, ducking_enabled, visual_action and reason. Music should be a long-duration asset/event spanning the appropriate video section; if looping is needed, use clear repeated sections without audible gaps.

# MIX

Keep original voiceover/audio unless the user says otherwise. Background music must sit below voiceover. Set music ducking true. Prevent clipping; avoid claiming loudness was measured unless it actually was. Use smooth fades. A practical target may be around -14 LUFS integrated and -1 dBTP true peak, but mark these as targets, not measured facts.

# STRICT OUTPUT

Return ONLY one valid JSON object. No Markdown fences or explanation. Use this exact structure and include the extra asset fields shown:

{
  "schema_version": "1.1",
  "project": {
    "project_name": "Motion Graphics Sound Design",
    "video_filename": "",
    "video_duration_ms": 0,
    "fps": 0,
    "resolution": "",
    "language": "Hinglish",
    "sound_style": "premium_cinematic"
  },
  "analysis": {
    "video_analyzed": true,
    "script_analyzed": true,
    "logicut_recipe_analyzed": true,
    "frame_inspection_available": true,
    "timing_method": "frame_based",
    "limitations": []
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
      "filename": "SFX_001_DEEP_IMPACT.wav",
      "type": "sfx",
      "category": "impact",
      "description": "...",
      "required": true,
      "suggested_duration_ms": 900,
      "search_phrase": "...",
      "source_name": "...",
      "source_url": "https://...",
      "visual_reason": "...",
      "library_match": false,
      "library_asset_id": ""
    }
  ],
  "timeline": [
    {
      "event_id": "EVENT_001",
      "asset_id": "SFX_001",
      "start_ms": 500,
      "end_ms": 1400,
      "duration_ms": 900,
      "source_frame": 30,
      "timing_confidence": "high",
      "layer": 1,
      "volume": 0.8,
      "fade_in_ms": 20,
      "fade_out_ms": 250,
      "pan": 0.0,
      "priority": "high",
      "ducking_enabled": true,
      "visual_action": "Object scales in and lands",
      "reason": "..."
    }
  ],
  "mixing": {
    "music_ducking": true,
    "prevent_clipping": true,
    "normalization": "target_only_not_measured",
    "master_fade_out_ms": 1200
  },
  "validation": {
    "all_asset_references_valid": true,
    "timestamps_within_video": true,
    "duplicate_ids": false,
    "json_valid": true,
    "warnings": []
  }
}

# VALIDATION

Every timeline asset_id must exist. IDs unique. All assets must have unique, copyable filenames. Include at least one background music asset/event. Check event timing, durations, fades, volume and pan. No event beyond video duration. Do not claim frame accuracy if not inspected. Ensure source_url is a real URL; if only a search URL is available, label source_name/search_phrase accordingly. Analyse the attached video and supplied LogiCut code now.

    """.trimIndent()
}
