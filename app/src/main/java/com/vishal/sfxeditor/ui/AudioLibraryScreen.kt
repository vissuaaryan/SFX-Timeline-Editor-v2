package com.vishal.sfxeditor.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vishal.sfxeditor.data.AudioAssetEntity
import com.vishal.sfxeditor.data.AudioCategoryEntity
import com.vishal.sfxeditor.data.AudioType
import com.vishal.sfxeditor.data.StorageStats
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioLibraryScreen(
    assets: List<AudioAssetEntity>,
    filteredTotalCount: Int,
    totalSfxCount: Int,
    totalMusicCount: Int,
    typeCategories: List<AudioCategoryEntity>,
    selectedType: AudioType,
    onSelectType: (AudioType) -> Unit,
    search: String,
    onSearchChange: (String) -> Unit,
    favoritesOnly: Boolean,
    onToggleFavorites: () -> Unit,
    durationFilter: String,
    onDurationFilterChange: (String) -> Unit,
    sortBy: String,
    onSortByChange: (String) -> Unit,
    selectedCategoryId: String?,
    onSelectCategory: (String?) -> Unit,
    hasMorePages: Boolean,
    onLoadMore: () -> Unit,
    playingAssetId: String?,
    isPlaying: Boolean,
    isImporting: Boolean,
    importProgress: Float,
    importStatus: String,
    isBackingUp: Boolean,
    isRestoring: Boolean,
    storageStats: StorageStats?,
    onRefreshStorageStats: () -> Unit,
    onClearCache: () -> Unit,
    onCleanBroken: () -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    onImportZipPack: (AudioType, String?) -> Unit,
    onImport: (AudioType, String?) -> Unit,
    onPlay: (AudioAssetEntity) -> Unit,
    onPause: () -> Unit,
    onFavorite: (AudioAssetEntity) -> Unit,
    onRenameAsset: (AudioAssetEntity, String) -> Unit,
    onDeleteAsset: (AudioAssetEntity) -> Unit,
    onMoveAsset: (AudioAssetEntity, String?) -> Unit,
    onBatchDelete: (List<AudioAssetEntity>) -> Unit,
    onBatchMove: (List<String>, String?) -> Unit,
    onBatchFavorite: (List<String>, Boolean) -> Unit,
    onAddCategory: (String, String, String?) -> Unit,
    onRenameCategory: (AudioCategoryEntity, String) -> Unit,
    onDeleteCategory: (AudioCategoryEntity) -> Unit,
    selectionMode: Boolean = false,
    onCancelSelection: () -> Unit = {},
    onSelectAsset: (AudioAssetEntity) -> Unit = {}
) {
    var categoryMenuExpanded by remember { mutableStateOf(false) }
    var toolsMenuExpanded by remember { mutableStateOf(false) }
    var parentMenuExpanded by remember { mutableStateOf(false) }
    var dialogMode by remember { mutableStateOf<String?>(null) }
    var categoryName by remember { mutableStateOf("") }
    var parentCategoryId by remember { mutableStateOf<String?>(null) }

    var activeAsset by remember { mutableStateOf<AudioAssetEntity?>(null) }
    var assetMenuExpanded by remember { mutableStateOf(false) }
    var assetName by remember { mutableStateOf("") }
    var moveCategoryId by remember { mutableStateOf<String?>(null) }

    // Multi-Select Batch Mode
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val categoryById = remember(typeCategories) { typeCategories.associateBy { it.id } }
    val selectedCategory = remember(selectedCategoryId, categoryById) {
        selectedCategoryId?.let(categoryById::get)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Header Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    if (selectionMode) "Pick Audio from Library" else "Audio Library",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = StudioColors.TextPrimary
                )
                Text(
                    importStatus,
                    fontSize = 11.sp,
                    color = StudioColors.ElectricCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (selectionMode) {
                TextButton(onClick = onCancelSelection) {
                    Text("Cancel", color = StudioColors.NeonPinkSoft)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            multiSelectMode = !multiSelectMode
                            selectedIds = emptySet()
                        }
                    ) {
                        Icon(
                            if (multiSelectMode) Icons.Default.Close else Icons.Default.Checklist,
                            contentDescription = "Batch Select",
                            tint = if (multiSelectMode) StudioColors.NeonPink else StudioColors.TextSecondary
                        )
                    }
                    Box {
                        IconButton(onClick = { toolsMenuExpanded = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Tools", tint = StudioColors.ElectricCyan)
                        }
                        DropdownMenu(
                            expanded = toolsMenuExpanded,
                            onDismissRequest = { toolsMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Import ZIP Pack") },
                                leadingIcon = { Icon(Icons.Default.FolderZip, contentDescription = null) },
                                onClick = {
                                    toolsMenuExpanded = false
                                    onImportZipPack(selectedType, selectedCategoryId)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Add Folder") },
                                leadingIcon = { Icon(Icons.Default.CreateNewFolder, contentDescription = null) },
                                onClick = {
                                    categoryName = ""
                                    parentCategoryId = null
                                    dialogMode = "add"
                                    toolsMenuExpanded = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Add Subfolder") },
                                enabled = selectedCategoryId != null,
                                onClick = {
                                    categoryName = ""
                                    parentCategoryId = selectedCategoryId
                                    dialogMode = "add"
                                    toolsMenuExpanded = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Rename Folder") },
                                enabled = selectedCategory != null,
                                onClick = {
                                    categoryName = selectedCategory?.name.orEmpty()
                                    dialogMode = "rename"
                                    toolsMenuExpanded = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Delete Folder") },
                                enabled = selectedCategory != null,
                                onClick = {
                                    dialogMode = "delete"
                                    toolsMenuExpanded = false
                                }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Backup Library (ZIP)") },
                                enabled = !isBackingUp && !isRestoring && !isImporting,
                                onClick = {
                                    toolsMenuExpanded = false
                                    onBackup()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Restore Library (ZIP)") },
                                enabled = !isBackingUp && !isRestoring && !isImporting,
                                onClick = {
                                    toolsMenuExpanded = false
                                    onRestore()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Clean Broken Files") },
                                onClick = {
                                    toolsMenuExpanded = false
                                    onCleanBroken()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Storage & Cache Manager") },
                                onClick = {
                                    toolsMenuExpanded = false
                                    onRefreshStorageStats()
                                    dialogMode = "storage"
                                }
                            )
                        }
                    }
                }
            }
        }

        // Batch Selection Action Bar
        if (multiSelectMode && selectedIds.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = StudioColors.CardHighlight),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, StudioColors.NeonPink.copy(alpha = 0.5f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("${selectedIds.size} selected", color = StudioColors.NeonPinkSoft, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = {
                        onBatchFavorite(selectedIds.toList(), true)
                        selectedIds = emptySet()
                        multiSelectMode = false
                    }) { Text("Fav", fontSize = 11.sp) }
                    TextButton(onClick = {
                        moveCategoryId = null
                        dialogMode = "batchMove"
                    }) { Text("Move", fontSize = 11.sp) }
                    TextButton(onClick = {
                        val targets = assets.filter { it.id in selectedIds }
                        onBatchDelete(targets)
                        selectedIds = emptySet()
                        multiSelectMode = false
                    }) { Text("Delete", fontSize = 11.sp, color = StudioColors.DangerRed) }
                }
            }
        }

        // Top Progress Banner
        if (isImporting || isBackingUp || isRestoring) {
            Card(
                colors = CardDefaults.cardColors(containerColor = StudioColors.CardHighlight),
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isImporting && importProgress > 0f) {
                        LinearProgressIndicator(progress = { importProgress }, modifier = Modifier.fillMaxWidth(), color = StudioColors.NeonPink)
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = StudioColors.ElectricCyan)
                    }
                    Text(importStatus, fontSize = 11.sp, color = StudioColors.TextPrimary)
                }
            }
        }

        // SFX / Music Switcher + Import + ZIP buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
                SegmentedButton(
                    selected = selectedType == AudioType.SFX,
                    onClick = { onSelectType(AudioType.SFX) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) { Text("SFX ($totalSfxCount)", fontSize = 11.sp, maxLines = 1) }

                SegmentedButton(
                    selected = selectedType == AudioType.MUSIC,
                    onClick = { onSelectType(AudioType.MUSIC) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) { Text("Music ($totalMusicCount)", fontSize = 11.sp, maxLines = 1) }
            }

            Button(
                onClick = { onImport(selectedType, selectedCategoryId) },
                enabled = !isImporting,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(3.dp))
                Text("Add", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Search + Folder Dropdown
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = onSearchChange,
                modifier = Modifier.weight(1.3f),
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                placeholder = { Text("Search ($filteredTotalCount)...", fontSize = 12.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            )

            ExposedDropdownMenuBox(
                expanded = categoryMenuExpanded,
                onExpandedChange = { categoryMenuExpanded = !categoryMenuExpanded },
                modifier = Modifier.weight(1f)
            ) {
                OutlinedTextField(
                    value = selectedCategory?.name ?: "All Folders",
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = categoryMenuExpanded) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(),
                    shape = RoundedCornerShape(10.dp)
                )
                ExposedDropdownMenu(
                    expanded = categoryMenuExpanded,
                    onDismissRequest = { categoryMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("All Folders") },
                        onClick = { onSelectCategory(null); categoryMenuExpanded = false }
                    )
                    typeCategories.forEach { cat ->
                        DropdownMenuItem(
                            text = { Text(categoryLabel(cat, categoryById)) },
                            onClick = { onSelectCategory(cat.id); categoryMenuExpanded = false }
                        )
                    }
                }
            }
        }

        // Horizontal Filter Chips: Favorites, Duration (<1s, 1-3s, >3s), Sort
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = favoritesOnly,
                onClick = onToggleFavorites,
                label = { Text("Fav", fontSize = 11.sp) },
                leadingIcon = { Icon(Icons.Default.Favorite, contentDescription = null, modifier = Modifier.size(14.dp)) }
            )
            listOf("all" to "Any Len", "short" to "<1s", "medium" to "1-3s", "long" to ">3s").forEach { (key, lbl) ->
                FilterChip(
                    selected = durationFilter == key,
                    onClick = { onDurationFilterChange(key) },
                    label = { Text(lbl, fontSize = 11.sp) }
                )
            }
            listOf("name" to "A-Z", "newest" to "Newest", "duration" to "Longest").forEach { (key, lbl) ->
                FilterChip(
                    selected = sortBy == key,
                    onClick = { onSortByChange(key) },
                    label = { Text(lbl, fontSize = 11.sp) }
                )
            }
        }

        // Paginated SQLite Asset List (10,000-file ready!)
        if (assets.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (search.isNotBlank()) "No matching audio files"
                    else "No audio files yet. Tap Add or Menu → Import ZIP Pack.",
                    color = StudioColors.TextDim,
                    fontSize = 13.sp
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(assets, key = { it.id }) { asset ->
                    val isThisPlaying = playingAssetId == asset.id && isPlaying
                    val catName = asset.categoryId?.let(categoryById::get)?.name ?: "General"
                    val isChecked = asset.id in selectedIds

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = multiSelectMode) {
                                selectedIds = if (isChecked) selectedIds - asset.id else selectedIds + asset.id
                            },
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = when {
                                isChecked -> StudioColors.CardHighlight
                                isThisPlaying -> StudioColors.CardHighlight
                                else -> StudioColors.CardGlass
                            }
                        ),
                        border = BorderStroke(
                            1.dp,
                            when {
                                isChecked -> StudioColors.ElectricCyan
                                isThisPlaying -> StudioColors.NeonPink
                                else -> StudioColors.BorderSubtle
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (multiSelectMode) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        selectedIds = if (checked) selectedIds + asset.id else selectedIds - asset.id
                                    }
                                )
                            } else {
                                IconButton(
                                    onClick = { if (isThisPlaying) onPause() else onPlay(asset) },
                                    enabled = !asset.missingOnDisk,
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        if (isThisPlaying) Icons.Default.PauseCircle else Icons.Default.PlayCircle,
                                        contentDescription = "Play",
                                        tint = if (isThisPlaying) StudioColors.NeonPink else StudioColors.ElectricCyan,
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                            }

                            Spacer(Modifier.width(6.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    asset.fileName,
                                    color = StudioColors.TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${formatDuration(asset.durationMs)} · ${formatSize(asset.sizeBytes)} · $catName",
                                    color = StudioColors.TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            if (selectionMode) {
                                Button(
                                    onClick = { onSelectAsset(asset) },
                                    enabled = !asset.missingOnDisk,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    shape = RoundedCornerShape(10.dp)
                                ) { Text("Use", fontSize = 12.sp) }
                            } else if (!multiSelectMode) {
                                IconButton(
                                    onClick = { onFavorite(asset) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        if (asset.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = "Fav",
                                        tint = if (asset.isFavorite) StudioColors.NeonPink else StudioColors.TextDim,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Box {
                                    IconButton(
                                        onClick = { activeAsset = asset; assetMenuExpanded = true },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.MoreVert, contentDescription = null, tint = StudioColors.TextSecondary, modifier = Modifier.size(18.dp))
                                    }
                                    DropdownMenu(
                                        expanded = assetMenuExpanded && activeAsset?.id == asset.id,
                                        onDismissRequest = { assetMenuExpanded = false }
                                    ) {
                                        DropdownMenuItem(text = { Text("Rename") }, onClick = {
                                            assetName = asset.fileName; assetMenuExpanded = false; dialogMode = "renameAsset"
                                        })
                                        DropdownMenuItem(text = { Text("Move to folder") }, onClick = {
                                            moveCategoryId = asset.categoryId; assetMenuExpanded = false; dialogMode = "moveAsset"
                                        })
                                        DropdownMenuItem(text = { Text("Delete", color = StudioColors.DangerRed) }, onClick = {
                                            assetMenuExpanded = false; dialogMode = "deleteAsset"
                                        })
                                    }
                                }
                            }
                        }
                    }
                }

                if (hasMorePages) {
                    item {
                        OutlinedButton(
                            onClick = onLoadMore,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Load More (${assets.size} / $filteredTotalCount shown)")
                        }
                    }
                }
            }
        }
    }

    // Dialogs
    if (dialogMode == "storage") {
        AlertDialog(
            onDismissRequest = { dialogMode = null },
            title = { Text("Storage & Cache") },
            text = {
                val st = storageStats
                if (st == null) {
                    Text("Calculating...")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Offline Library: ${formatSize(st.libraryBytes)} (${st.totalFiles} files)")
                        Text("Render / Preview Cache: ${formatSize(st.cacheBytes)}")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onClearCache() }) { Text("Clear Cache") }
            },
            dismissButton = {
                TextButton(onClick = { dialogMode = null }) { Text("Close") }
            }
        )
    }

    if (dialogMode == "batchMove") {
        AlertDialog(
            onDismissRequest = { dialogMode = null },
            title = { Text("Move ${selectedIds.size} files to folder") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 280.dp)) {
                    item {
                        TextButton(onClick = { moveCategoryId = null }) {
                            Text(if (moveCategoryId == null) "✓ Uncategorized" else "Uncategorized")
                        }
                    }
                    items(typeCategories, key = { it.id }) { cat ->
                        TextButton(onClick = { moveCategoryId = cat.id }) {
                            Text((if (moveCategoryId == cat.id) "✓ " else "") + categoryLabel(cat, categoryById))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onBatchMove(selectedIds.toList(), moveCategoryId)
                    selectedIds = emptySet()
                    multiSelectMode = false
                    dialogMode = null
                }) { Text("Move All") }
            },
            dismissButton = { TextButton(onClick = { dialogMode = null }) { Text("Cancel") } }
        )
    }

    if (dialogMode == "renameAsset" && activeAsset != null) {
        AlertDialog(
            onDismissRequest = { dialogMode = null },
            title = { Text("Rename audio") },
            text = {
                OutlinedTextField(value = assetName, onValueChange = { assetName = it }, singleLine = true, label = { Text("File name") })
            },
            confirmButton = {
                TextButton(enabled = assetName.isNotBlank(), onClick = {
                    activeAsset?.let { onRenameAsset(it, assetName.trim()) }; dialogMode = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { dialogMode = null }) { Text("Cancel") } }
        )
    }

    if (dialogMode == "moveAsset" && activeAsset != null) {
        AlertDialog(
            onDismissRequest = { dialogMode = null },
            title = { Text("Move to folder") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 280.dp)) {
                    item {
                        TextButton(onClick = { moveCategoryId = null }) {
                            Text(if (moveCategoryId == null) "✓ Uncategorized" else "Uncategorized")
                        }
                    }
                    items(typeCategories, key = { it.id }) { cat ->
                        TextButton(onClick = { moveCategoryId = cat.id }) {
                            Text((if (moveCategoryId == cat.id) "✓ " else "") + categoryLabel(cat, categoryById))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    activeAsset?.let { onMoveAsset(it, moveCategoryId) }; dialogMode = null
                }) { Text("Move") }
            },
            dismissButton = { TextButton(onClick = { dialogMode = null }) { Text("Cancel") } }
        )
    }

    if (dialogMode == "deleteAsset" && activeAsset != null) {
        AlertDialog(
            onDismissRequest = { dialogMode = null },
            title = { Text("Delete audio?") },
            text = { Text("Remove ${activeAsset!!.fileName} from the offline library?") },
            confirmButton = {
                TextButton(onClick = {
                    activeAsset?.let { onDeleteAsset(it) }; dialogMode = null; activeAsset = null
                }) { Text("Delete", color = StudioColors.DangerRed) }
            },
            dismissButton = { TextButton(onClick = { dialogMode = null }) { Text("Cancel") } }
        )
    }

    if (dialogMode == "add" || dialogMode == "rename") {
        AlertDialog(
            onDismissRequest = { dialogMode = null },
            title = { Text(if (dialogMode == "add") "Create folder" else "Rename folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = categoryName, onValueChange = { categoryName = it }, singleLine = true, label = { Text("Folder name") })
                    if (dialogMode == "add") {
                        Box {
                            OutlinedButton(onClick = { parentMenuExpanded = true }) {
                                Text(parentCategoryId?.let(categoryById::get)?.name ?: "No parent (top-level)")
                            }
                            DropdownMenu(expanded = parentMenuExpanded, onDismissRequest = { parentMenuExpanded = false }) {
                                DropdownMenuItem(text = { Text("No parent (top-level)") }, onClick = { parentCategoryId = null; parentMenuExpanded = false })
                                typeCategories.forEach { cat ->
                                    DropdownMenuItem(text = { Text(categoryLabel(cat, categoryById)) }, onClick = { parentCategoryId = cat.id; parentMenuExpanded = false })
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = categoryName.isNotBlank(), onClick = {
                    if (dialogMode == "add") onAddCategory(selectedType.name, categoryName.trim(), parentCategoryId)
                    else selectedCategory?.let { onRenameCategory(it, categoryName.trim()) }
                    dialogMode = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { dialogMode = null }) { Text("Cancel") } }
        )
    }

    if (dialogMode == "delete") {
        AlertDialog(
            onDismissRequest = { dialogMode = null },
            title = { Text("Delete folder?") },
            text = { Text("Audio files in this folder will move up to its parent folder.") },
            confirmButton = {
                TextButton(onClick = {
                    selectedCategory?.let { onDeleteCategory(it) }
                    onSelectCategory(null)
                    dialogMode = null
                }) { Text("Delete", color = StudioColors.DangerRed) }
            },
            dismissButton = { TextButton(onClick = { dialogMode = null }) { Text("Cancel") } }
        )
    }
}

private fun categoryLabel(category: AudioCategoryEntity, categoryById: Map<String, AudioCategoryEntity>): String {
    val parent = category.parentId?.let(categoryById::get)
    return if (parent == null) category.name else "↳ ${category.name} (${parent.name})"
}

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs / 1000
    return String.format(Locale.US, "%02d:%02d", totalSeconds / 60, totalSeconds % 60)
}

private fun formatSize(bytes: Long): String {
    return when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
