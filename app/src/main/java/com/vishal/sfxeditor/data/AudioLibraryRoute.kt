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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * 10,000-file Zero-Lag Audio Library Route:
 * Uses SQLite-level indexed filtering & pagination (80 rows/page) so even 5,000 SFX + 5,000 Music
 * never load all rows into Compose RAM or drop a single frame.
 */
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

    val categories by dao.getAllCategories().collectAsStateWithLifecycle(initialValue = emptyList())
    val totalSfxCount by dao.countByType(AudioType.SFX.name).collectAsStateWithLifecycle(initialValue = 0)
    val totalMusicCount by dao.countByType(AudioType.MUSIC.name).collectAsStateWithLifecycle(initialValue = 0)

    // SQLite Query filter state
    var selectedType by remember { mutableStateOf(AudioType.SFX) }
    var search by remember { mutableStateOf("") }
    var debouncedSearch by remember { mutableStateOf("") }
    var favoritesOnly by remember { mutableStateOf(false) }
    var durationFilter by remember { mutableStateOf("all") } // all | short | medium | long
    var sortBy by remember { mutableStateOf("name") } // name | newest | duration
    var selectedCategoryId by remember(initialCategoryId) { mutableStateOf(initialCategoryId) }
    var pageLimit by remember { mutableIntStateOf(80) }

    LaunchedEffect(search) {
        delay(150L)
        debouncedSearch = search.trim()
        pageLimit = 80
    }

    LaunchedEffect(selectedType, selectedCategoryId, favoritesOnly, durationFilter, sortBy) {
        pageLimit = 80
    }

    val typeCategories = remember(categories, selectedType) {
        categories
            .filter { it.assetType == selectedType.name }
            .sortedWith(
                compareBy<AudioCategoryEntity> { it.parentId != null }
                    .thenBy { it.sortOrder }
                    .thenBy { it.name.lowercase() }
            )
    }

    val visibleCategoryIds = remember(selectedCategoryId, typeCategories) {
        if (selectedCategoryId == null) {
            listOf("__NONE__")
        } else {
            val found = linkedSetOf(selectedCategoryId!!)
            var changed = true
            while (changed) {
                changed = false
                typeCategories.forEach { cat ->
                    if (cat.parentId in found && found.add(cat.id)) changed = true
                }
            }
            found.toList()
        }
    }

    val minDurMs = when (durationFilter) {
        "medium" -> 1_000L
        "long" -> 3_001L
        else -> 0L
    }
    val maxDurMs = when (durationFilter) {
        "short" -> 999L
        "medium" -> 3_000L
        else -> 0L
    }

    val pagedAssetsFlow = remember(
        selectedType, selectedCategoryId, visibleCategoryIds, favoritesOnly,
        debouncedSearch, minDurMs, maxDurMs, sortBy, pageLimit
    ) {
        dao.queryAssetsPaged(
            type = selectedType.name,
            filterByCategory = if (selectedCategoryId == null) 0 else 1,
            categoryIds = visibleCategoryIds,
            favoritesOnly = if (favoritesOnly) 1 else 0,
            query = debouncedSearch,
            minDurationMs = minDurMs,
            maxDurationMs = maxDurMs,
            sortBy = sortBy,
            limit = pageLimit
        )
    }

    val filteredCountFlow = remember(
        selectedType, selectedCategoryId, visibleCategoryIds, favoritesOnly,
        debouncedSearch, minDurMs, maxDurMs
    ) {
        dao.countAssetsFiltered(
            type = selectedType.name,
            filterByCategory = if (selectedCategoryId == null) 0 else 1,
            categoryIds = visibleCategoryIds,
            favoritesOnly = if (favoritesOnly) 1 else 0,
            query = debouncedSearch,
            minDurationMs = minDurMs,
            maxDurationMs = maxDurMs
        )
    }

    val assets by pagedAssetsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val filteredTotalCount by filteredCountFlow.collectAsStateWithLifecycle(initialValue = 0)

    val scope = rememberCoroutineScope()

    var selectedImportType by remember { mutableStateOf(AudioType.SFX) }
    var selectedImportCategoryId by remember { mutableStateOf<String?>(null) }
    var playingAssetId by remember { mutableStateOf<String?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var importProgress by remember { mutableFloatStateOf(0f) }
    var importStatus by remember { mutableStateOf("10K-ready SQLite library") }
    var isBackingUp by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }
    var storageStats by remember { mutableStateOf<StorageStats?>(null) }

    val backupCreateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isBackingUp = true
                importStatus = "Creating library backup..."
                try {
                    backupManager.exportBackup(uri)
                        .onSuccess { r -> importStatus = "Backup saved: ${r.assets} files, ${r.categories} folders" }
                        .onFailure { e -> importStatus = "Backup failed: ${e.message}" }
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
                        .onSuccess { r -> importStatus = "Restored: ${r.assetsAdded} added, ${r.alreadyPresent} existing" }
                        .onFailure { e -> importStatus = "Restore failed: ${e.message}" }
                } finally {
                    isRestoring = false
                }
            }
        }
    }

    val zipPackImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isImporting = true
                importProgress = 0.25f
                importStatus = "Extracting ZIP audio pack..."
                try {
                    val summary = repository.importZipPack(
                        zipUri = uri,
                        type = selectedImportType,
                        categoryId = selectedImportCategoryId
                    ) { imp, dup ->
                        importStatus = "ZIP pack: $imp imported · $dup duplicates..."
                    }
                    importStatus = "ZIP Done: ${summary.imported} added · ${summary.duplicates} duplicates · ${summary.failed} skipped"
                } catch (e: Exception) {
                    importStatus = "ZIP import failed: ${e.message}"
                } finally {
                    isImporting = false
                    importProgress = 0f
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
        previewController.onPlaybackStateChanged = { playing -> isPlaying = playing }
        onDispose { previewController.release() }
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
                } catch (e: kotlinx.coroutines.CancellationException) {
                    importStatus = "Import cancelled"
                    throw e
                } catch (e: Exception) {
                    importStatus = "Import failed: ${e.message}"
                } finally {
                    isImporting = false
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AudioLibraryScreen(
            assets = assets,
            filteredTotalCount = filteredTotalCount,
            totalSfxCount = totalSfxCount,
            totalMusicCount = totalMusicCount,
            typeCategories = typeCategories,
            selectedType = selectedType,
            onSelectType = {
                selectedType = it
                selectedCategoryId = null
                favoritesOnly = false
            },
            search = search,
            onSearchChange = { search = it },
            favoritesOnly = favoritesOnly,
            onToggleFavorites = { favoritesOnly = !favoritesOnly },
            durationFilter = durationFilter,
            onDurationFilterChange = { durationFilter = it },
            sortBy = sortBy,
            onSortByChange = { sortBy = it },
            selectedCategoryId = selectedCategoryId,
            onSelectCategory = { selectedCategoryId = it },
            hasMorePages = assets.size < filteredTotalCount,
            onLoadMore = { pageLimit += 80 },
            playingAssetId = playingAssetId,
            isPlaying = isPlaying,
            isImporting = isImporting,
            importProgress = importProgress,
            importStatus = importStatus,
            isBackingUp = isBackingUp,
            isRestoring = isRestoring,
            storageStats = storageStats,
            onRefreshStorageStats = {
                scope.launch { storageStats = repository.getStorageStats() }
            },
            onClearCache = {
                scope.launch {
                    val freed = repository.clearRenderCache()
                    storageStats = repository.getStorageStats()
                    importStatus = "Cleared ${freed / 1024} KB render cache"
                }
            },
            onCleanBroken = {
                scope.launch {
                    val removed = repository.cleanBrokenAssets()
                    importStatus = if (removed > 0) "Removed $removed broken entries" else "Library is clean (0 broken)"
                }
            },
            onBackup = { backupCreateLauncher.launch("SFX_Library_Backup.zip") },
            onRestore = { backupRestoreLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
            onImportZipPack = { type, catId ->
                selectedImportType = type
                selectedImportCategoryId = catId
                zipPackImportLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
            },
            selectionMode = selectionMode,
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
                scope.launch(Dispatchers.IO) { dao.updateAsset(asset.copy(isFavorite = !asset.isFavorite)) }
            },
            onRenameAsset = { asset, newName ->
                scope.launch(Dispatchers.IO) { runCatching { dao.updateAsset(asset.copy(fileName = newName)) } }
                importStatus = "Audio renamed"
            },
            onMoveAsset = { asset, categoryId ->
                scope.launch(Dispatchers.IO) { dao.updateAsset(asset.copy(categoryId = categoryId)) }
                importStatus = "Moved to folder"
            },
            onDeleteAsset = { asset ->
                scope.launch {
                    if (playingAssetId == asset.id) {
                        previewController.pause()
                        playingAssetId = null
                    }
                    repository.deleteAudio(asset)
                    importStatus = "Audio deleted"
                }
            },
            onBatchDelete = { list ->
                scope.launch {
                    val count = repository.deleteBatch(list)
                    importStatus = "Deleted $count files"
                }
            },
            onBatchMove = { ids, catId ->
                scope.launch(Dispatchers.IO) { dao.moveAssetsToCategory(ids, catId) }
                importStatus = "Moved ${ids.size} files"
            },
            onBatchFavorite = { ids, fav ->
                scope.launch(Dispatchers.IO) { dao.setFavoritesForIds(ids, fav) }
                importStatus = "Updated favorites (${ids.size})"
            },
            onAddCategory = { type, name, parentId ->
                scope.launch(Dispatchers.IO) {
                    val allCategories = dao.getAllCategoriesSnapshot()
                    val validParent = parentId?.let { id -> allCategories.firstOrNull { it.id == id && it.assetType == type } }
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
                scope.launch(Dispatchers.IO) { dao.updateCategory(category.copy(name = newName)) }
                importStatus = "Folder renamed"
            },
            onDeleteCategory = { category ->
                scope.launch(Dispatchers.IO) {
                    val allAssets = dao.getAllAssetsSnapshot()
                    val allCategories = dao.getAllCategoriesSnapshot()
                    val affectedIds = allAssets.filter { it.categoryId == category.id }.map { it.id }
                    if (affectedIds.isNotEmpty()) {
                        affectedIds.chunked(200).forEach { dao.moveAssetsToCategory(it, category.parentId) }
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
        dao.insertCategory(AudioCategoryEntity(id, name, type.name, null, 0, false, now))
        children.forEachIndexed { index, child ->
            dao.insertCategory(AudioCategoryEntity(child.first, child.second, type.name, id, index, false, now))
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
