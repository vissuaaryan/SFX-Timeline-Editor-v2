package com.vishal.sfxeditor.data

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vishal.sfxeditor.ui.AudioLibraryScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
fun AudioLibraryRoute(
    modifier: Modifier = Modifier,
    selectionMode: Boolean = false,
    initialCategoryId: String? = null,
    onCancelSelection: () -> Unit = {},
    onSelectAsset: (AudioAssetEntity) -> Unit = {}
) {
    val context = LocalContext.current
    val database = remember(context) { LibraryDatabase.getDatabase(context) }
    val dao = remember(database) { database.libraryDao() }
    val repository = remember(context, dao) { AudioLibraryRepository(context, dao) }
    val batchImporter = remember(repository) { AudioBatchImporter(repository) }
    val backupManager = remember(context, dao) { LibraryBackupManager(context, dao) }
    val previewController = remember(context) { AudioPreviewController(context) }

    val assets by dao.getAllAssets().collectAsStateWithLifecycle(initialValue = emptyList())
    val categories by dao.getAllCategories().collectAsStateWithLifecycle(initialValue = emptyList())

    val scope = rememberCoroutineScope()

    var selectedImportType by remember { mutableStateOf(AudioType.SFX) }
    var selectedImportCategoryId by remember { mutableStateOf<String?>(null) }
    var playingAssetId by remember { mutableStateOf<String?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var importProgress by remember { mutableFloatStateOf(0f) }
    var importStatus by remember { mutableStateOf("Offline library ready") }
    var isBackingUp by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }

    val backupCreateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isBackingUp = true
                importStatus = "Creating library backup..."
                try {
                    backupManager.exportBackup(uri)
                        .onSuccess { result ->
                            importStatus = "Backup saved: ${result.assets} files, ${result.categories} folders"
                        }
                        .onFailure { error ->
                            importStatus = "Backup failed: ${error.message}"
                        }
                } finally {
                    isBackingUp = false
                }
            }
        }
    }

    val backupRestoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isRestoring = true
                importStatus = "Restoring library backup..."
                try {
                    backupManager.restoreBackup(uri)
                        .onSuccess { result ->
                            importStatus = "Restored: ${result.assetsAdded} added, ${result.alreadyPresent} existing"
                        }
                        .onFailure { error ->
                            importStatus = "Restore failed: ${error.message}"
                        }
                } finally {
                    isRestoring = false
                }
            }
        }
    }

    LaunchedEffect(dao) {
        withContext(Dispatchers.IO) {
            seedDefaultCategories(dao, AudioType.SFX)
            seedDefaultCategories(dao, AudioType.MUSIC)
        }
    }

    DisposableEffect(previewController) {
        previewController.onPlaybackStateChanged = { playing ->
            isPlaying = playing
        }
        onDispose {
            previewController.release()
        }
    }

    val importPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                isImporting = true
                importProgress = 0f
                importStatus = "Importing 0/${uris.size}..."
                try {
                    val result = batchImporter.importFiles(
                        uris = uris,
                        type = selectedImportType,
                        categoryId = selectedImportCategoryId,
                        onProgress = { progress ->
                            importProgress = progress.percentage / 100f
                            importStatus = "Importing ${progress.completed}/${progress.total} (${progress.successful} added)"
                        }
                    )
                    importStatus = "Done: ${result.successful.size} added · ${result.duplicates} duplicates · ${result.failures.size} failed"
                } catch (error: kotlinx.coroutines.CancellationException) {
                    importStatus = "Import cancelled"
                    throw error
                } catch (error: Exception) {
                    importStatus = "Import failed: ${error.message}"
                } finally {
                    isImporting = false
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AudioLibraryScreen(
            assets = assets,
            categories = categories,
            playingAssetId = playingAssetId,
            isPlaying = isPlaying,
            isImporting = isImporting,
            importProgress = importProgress,
            importStatus = importStatus,
            isBackingUp = isBackingUp,
            isRestoring = isRestoring,
            onBackup = { backupCreateLauncher.launch("SFX_Library_Backup.zip") },
            onRestore = { backupRestoreLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
            selectionMode = selectionMode,
            initialCategoryId = initialCategoryId,
            onCancelSelection = onCancelSelection,
            onSelectAsset = { selected ->
                previewController.pause()
                playingAssetId = null
                onSelectAsset(selected)
            },
            onImport = { type, categoryId ->
                selectedImportType = type
                selectedImportCategoryId = categoryId
                importPicker.launch(arrayOf("audio/*"))
            },
            onPlay = { asset ->
                playingAssetId = asset.id
                if (!previewController.play(asset)) {
                    importStatus = "Audio file missing: ${asset.fileName}"
                    playingAssetId = null
                }
            },
            onPause = { previewController.pause() },
            onFavorite = { asset ->
                scope.launch(Dispatchers.IO) {
                    dao.updateAsset(asset.copy(isFavorite = !asset.isFavorite))
                }
            },
            onRenameAsset = { asset, newName ->
                scope.launch(Dispatchers.IO) {
                    runCatching { dao.updateAsset(asset.copy(fileName = newName)) }
                }
                importStatus = "Audio renamed"
            },
            onMoveAsset = { asset, categoryId ->
                scope.launch(Dispatchers.IO) {
                    val validCategory = categoryId?.let { id ->
                        categories.firstOrNull { it.id == id && it.assetType == asset.assetType }
                    }
                    dao.updateAsset(asset.copy(categoryId = validCategory?.id))
                }
                importStatus = "Moved to folder"
            },
            onDeleteAsset = { asset ->
                scope.launch {
                    if (playingAssetId == asset.id) {
                        previewController.pause()
                        playingAssetId = null
                    }
                    val deleted = repository.deleteAudio(asset)
                    importStatus = if (deleted) "Audio deleted" else "Could not delete audio"
                }
            },
            onAddCategory = { type, name, parentId ->
                scope.launch(Dispatchers.IO) {
                    val allCategories = dao.getAllCategories().first()
                    val validParent = parentId?.let { id ->
                        allCategories.firstOrNull { it.id == id && it.assetType == type }
                    }
                    val nextOrder = allCategories
                        .filter { it.assetType == type && it.parentId == validParent?.id }
                        .maxOfOrNull { it.sortOrder }?.plus(1) ?: 0
                    dao.insertCategory(
                        AudioCategoryEntity(
                            id = UUID.randomUUID().toString(),
                            name = name,
                            assetType = type,
                            parentId = validParent?.id,
                            sortOrder = nextOrder,
                            isCustom = true,
                            createdAt = System.currentTimeMillis()
                        )
                    )
                }
                importStatus = "Folder created"
            },
            onRenameCategory = { category, newName ->
                scope.launch(Dispatchers.IO) {
                    dao.updateCategory(category.copy(name = newName))
                }
                importStatus = "Folder renamed"
            },
            onDeleteCategory = { category ->
                scope.launch(Dispatchers.IO) {
                    val allAssets = dao.getAllAssets().first()
                    val allCategories = dao.getAllCategories().first()
                    allAssets.filter { it.categoryId == category.id }.forEach { asset ->
                        dao.updateAsset(asset.copy(categoryId = category.parentId))
                    }
                    allCategories.filter { it.parentId == category.id }.forEach { child ->
                        dao.updateCategory(child.copy(parentId = category.parentId))
                    }
                    dao.deleteCategory(category)
                }
                importStatus = "Folder deleted"
            }
        )
    }
}

private suspend fun seedDefaultCategories(dao: LibraryDao, type: AudioType) {
    val existing = dao.getCategoriesByType(type.name).first()
    if (existing.isNotEmpty()) return
    val now = System.currentTimeMillis()

    suspend fun addRoot(id: String, name: String, children: List<Pair<String, String>> = emptyList()) {
        dao.insertCategory(
            AudioCategoryEntity(
                id = id,
                name = name,
                assetType = type.name,
                parentId = null,
                sortOrder = 0,
                isCustom = false,
                createdAt = now
            )
        )
        children.forEachIndexed { index, child ->
            dao.insertCategory(
                AudioCategoryEntity(
                    id = child.first,
                    name = child.second,
                    assetType = type.name,
                    parentId = id,
                    sortOrder = index,
                    isCustom = false,
                    createdAt = now
                )
            )
        }
    }

    if (type == AudioType.SFX) {
        addRoot(
            "default_sfx_cinematic", "Cinematic",
            listOf(
                "default_sfx_deep_impact" to "Deep Impact",
                "default_sfx_heavy_impact" to "Heavy Impact",
                "default_sfx_metallic_impact" to "Metallic Impact",
                "default_sfx_sub_impact" to "Sub Impact"
            )
        )
        addRoot(
            "default_sfx_whoosh", "Whoosh",
            listOf(
                "default_sfx_fast_whoosh" to "Fast",
                "default_sfx_soft_whoosh" to "Soft",
                "default_sfx_reverse_whoosh" to "Reverse"
            )
        )
        addRoot("default_sfx_transitions", "Transitions")
        addRoot("default_sfx_ui", "UI Sounds")
        addRoot("default_sfx_ambience", "Ambience")
        addRoot("default_sfx_foley", "Foley")
        addRoot("default_sfx_risers", "Risers")
    } else {
        addRoot(
            "default_music_cinematic", "Cinematic",
            listOf(
                "default_music_epic" to "Epic",
                "default_music_dark" to "Dark",
                "default_music_emotional" to "Emotional",
                "default_music_suspense" to "Suspense"
            )
        )
        addRoot("default_music_documentary", "Documentary")
        addRoot("default_music_corporate", "Corporate")
        addRoot("default_music_ambient", "Ambient")
        addRoot("default_music_background", "Background")
    }
}
