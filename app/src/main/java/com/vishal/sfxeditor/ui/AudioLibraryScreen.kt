package com.vishal.sfxeditor.ui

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vishal.sfxeditor.data.AudioAssetEntity
import com.vishal.sfxeditor.data.AudioCategoryEntity
import com.vishal.sfxeditor.data.AudioType
import kotlinx.coroutines.delay
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioLibraryScreen(
    assets: List<AudioAssetEntity>,
    categories: List<AudioCategoryEntity>,
    playingAssetId: String?,
    isPlaying: Boolean,
    isImporting: Boolean,
    importProgress: Float,
    importStatus: String,
    isBackingUp: Boolean,
    isRestoring: Boolean,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    onImport: (AudioType, String?) -> Unit,
    onPlay: (AudioAssetEntity) -> Unit,
    onPause: () -> Unit,
    onFavorite: (AudioAssetEntity) -> Unit,
    onRenameAsset: (AudioAssetEntity, String) -> Unit,
    onDeleteAsset: (AudioAssetEntity) -> Unit,
    onMoveAsset: (AudioAssetEntity, String?) -> Unit,
    onAddCategory: (String, String, String?) -> Unit,
    onRenameCategory: (AudioCategoryEntity, String) -> Unit,
    onDeleteCategory: (AudioCategoryEntity) -> Unit,
    selectionMode: Boolean = false,
    initialCategoryId: String? = null,
    onCancelSelection: () -> Unit = {},
    onSelectAsset: (AudioAssetEntity) -> Unit = {}
) {
    var selectedType by remember { mutableStateOf(AudioType.SFX) }
    var search by remember { mutableStateOf("") }
    var debouncedSearch by remember { mutableStateOf("") }
    var favoritesOnly by remember { mutableStateOf(false) }
    var selectedCategoryId by remember(initialCategoryId) {
        mutableStateOf(initialCategoryId)
    }

    LaunchedEffect(search) {
        delay(150L)
        debouncedSearch = search.trim()
    }

    var categoryMenuExpanded by remember { mutableStateOf(false) }
    var actionMenuExpanded by remember { mutableStateOf(false) }
    var parentMenuExpanded by remember { mutableStateOf(false) }

    var dialogMode by remember { mutableStateOf<String?>(null) }
    var categoryName by remember { mutableStateOf("") }
    var parentCategoryId by remember { mutableStateOf<String?>(null) }

    var activeAsset by remember { mutableStateOf<AudioAssetEntity?>(null) }
    var assetMenuExpanded by remember { mutableStateOf(false) }
    var assetName by remember { mutableStateOf("") }
    var moveCategoryId by remember { mutableStateOf<String?>(null) }

    // Memoized lookups so LazyColumn scrolling & typing stay 60fps lag-free even with 1000+ SFX
    val typeCategories = remember(categories, selectedType) {
        categories
            .filter { it.assetType == selectedType.name }
            .sortedWith(
                compareBy<AudioCategoryEntity> { it.parentId != null }
                    .thenBy { it.sortOrder }
                    .thenBy { it.name.lowercase() }
            )
    }

    val categoryById = remember(typeCategories) {
        typeCategories.associateBy { it.id }
    }

    val selectedCategory = remember(selectedCategoryId, categoryById) {
        selectedCategoryId?.let(categoryById::get)
    }

    val visibleCategoryIds = remember(selectedCategoryId, typeCategories) {
        if (selectedCategoryId == null) {
            emptySet()
        } else {
            val found = linkedSetOf(selectedCategoryId!!)
            var changed = true
            while (changed) {
                changed = false
                typeCategories.forEach { category ->
                    if (category.parentId in found && found.add(category.id)) {
                        changed = true
                    }
                }
            }
            found
        }
    }

    val filteredAssets = remember(
        assets,
        selectedType,
        selectedCategoryId,
        visibleCategoryIds,
        debouncedSearch,
        favoritesOnly
    ) {
        assets.filter { asset ->
            asset.assetType == selectedType.name &&
                (selectedCategoryId == null || asset.categoryId in visibleCategoryIds) &&
                (debouncedSearch.isEmpty() || asset.fileName.contains(debouncedSearch, ignoreCase = true)) &&
                (!favoritesOnly || asset.isFavorite)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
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
                    if (selectionMode) "Pick Replacement Audio" else "Audio Library",
                    fontSize = 20.sp,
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
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        onClick = onBackup,
                        enabled = !isBackingUp && !isRestoring && !isImporting
                    ) {
                        Icon(
                            Icons.Default.CloudUpload,
                            contentDescription = "Backup Library",
                            tint = StudioColors.ElectricCyan
                        )
                    }
                    IconButton(
                        onClick = onRestore,
                        enabled = !isBackingUp && !isRestoring && !isImporting
                    ) {
                        Icon(
                            Icons.Default.CloudDownload,
                            contentDescription = "Restore Library",
                            tint = StudioColors.Lavender
                        )
                    }
                }
            }
        }

        // Visible Top Progress Bar during Import / Backup / Restore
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
                    if (isImporting) {
                        LinearProgressIndicator(
                            progress = { importProgress },
                            modifier = Modifier.fillMaxWidth(),
                            color = StudioColors.NeonPink
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = StudioColors.ElectricCyan
                        )
                    }
                    Text(
                        importStatus,
                        fontSize = 11.sp,
                        color = StudioColors.TextPrimary
                    )
                }
            }
        }

        // SFX / Music Switcher + Import Button side-by-side
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
                SegmentedButton(
                    selected = selectedType == AudioType.SFX,
                    onClick = {
                        selectedType = AudioType.SFX
                        selectedCategoryId = null
                        favoritesOnly = false
                    },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) {
                    Text("SFX", fontSize = 12.sp)
                }
                SegmentedButton(
                    selected = selectedType == AudioType.MUSIC,
                    onClick = {
                        selectedType = AudioType.MUSIC
                        selectedCategoryId = null
                        favoritesOnly = false
                    },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) {
                    Text("Music", fontSize = 12.sp)
                }
            }

            Button(
                onClick = { onImport(selectedType, selectedCategoryId) },
                enabled = !isImporting,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Import", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Search + Category + Favorites compact controls
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            placeholder = { Text("Search ${filteredAssets.size} files...", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailingIcon = {
                if (search.isNotEmpty()) {
                    IconButton(onClick = { search = "" }) {
                        Icon(Icons.Default.Close, contentDescription = "Clear", modifier = Modifier.size(18.dp))
                    }
                }
            }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(),
                    shape = RoundedCornerShape(10.dp)
                )
                ExposedDropdownMenu(
                    expanded = categoryMenuExpanded,
                    onDismissRequest = { categoryMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("All Folders") },
                        onClick = {
                            selectedCategoryId = null
                            categoryMenuExpanded = false
                        }
                    )
                    typeCategories.forEach { category ->
                        DropdownMenuItem(
                            text = { Text(categoryLabel(category, categoryById)) },
                            onClick = {
                                selectedCategoryId = category.id
                                categoryMenuExpanded = false
                            }
                        )
                    }
                }
            }

            FilterChip(
                selected = favoritesOnly,
                onClick = { favoritesOnly = !favoritesOnly },
                label = { Icon(Icons.Default.Favorite, contentDescription = "Favorites", modifier = Modifier.size(16.dp)) }
            )

            Box {
                IconButton(onClick = { actionMenuExpanded = true }) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = "Manage Folders", tint = StudioColors.NeonPinkSoft)
                }
                DropdownMenu(
                    expanded = actionMenuExpanded,
                    onDismissRequest = { actionMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Add folder") },
                        onClick = {
                            categoryName = ""
                            parentCategoryId = null
                            dialogMode = "add"
                            actionMenuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Add subfolder") },
                        enabled = selectedCategoryId != null,
                        onClick = {
                            categoryName = ""
                            parentCategoryId = selectedCategoryId
                            dialogMode = "add"
                            actionMenuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Rename folder") },
                        enabled = selectedCategory != null,
                        onClick = {
                            categoryName = selectedCategory?.name.orEmpty()
                            dialogMode = "rename"
                            actionMenuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete folder") },
                        enabled = selectedCategory != null,
                        onClick = {
                            dialogMode = "delete"
                            actionMenuExpanded = false
                        }
                    )
                }
            }
        }

        // Asset List
        if (filteredAssets.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (debouncedSearch.isNotBlank()) "No matching audio files"
                    else if (selectedCategoryId != null) "This folder is empty"
                    else "No audio files imported yet. Tap Import above.",
                    color = StudioColors.TextDim,
                    fontSize = 13.sp
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredAssets, key = { it.id }) { asset ->
                    val isThisPlaying = playingAssetId == asset.id && isPlaying
                    val catName = asset.categoryId?.let(categoryById::get)?.name ?: "Uncategorized"

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isThisPlaying) StudioColors.CardHighlight else StudioColors.CardGlass
                        ),
                        border = BorderStroke(
                            1.dp,
                            if (isThisPlaying) StudioColors.NeonPink else StudioColors.BorderSubtle
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    if (isThisPlaying) onPause() else onPlay(asset)
                                },
                                enabled = !asset.missingOnDisk,
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    if (isThisPlaying) Icons.Default.PauseCircle else Icons.Default.PlayCircle,
                                    contentDescription = "Play",
                                    tint = if (isThisPlaying) StudioColors.NeonPink else StudioColors.ElectricCyan,
                                    modifier = Modifier.size(28.dp)
                                )
                            }

                            Spacer(Modifier.width(8.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    asset.fileName,
                                    color = StudioColors.TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "${formatDuration(asset.durationMs)} · ${formatSize(asset.sizeBytes)} · $catName",
                                        color = StudioColors.TextSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (asset.missingOnDisk) {
                                    Text(
                                        "File missing on disk",
                                        color = StudioColors.AmberWarn,
                                        fontSize = 10.sp
                                    )
                                }
                            }

                            if (selectionMode) {
                                Button(
                                    onClick = { onSelectAsset(asset) },
                                    enabled = !asset.missingOnDisk,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text("Use", fontSize = 12.sp)
                                }
                            } else {
                                IconButton(
                                    onClick = { onFavorite(asset) },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        if (asset.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = "Favorite",
                                        tint = if (asset.isFavorite) StudioColors.NeonPink else StudioColors.TextDim,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                Box {
                                    IconButton(
                                        onClick = {
                                            activeAsset = asset
                                            assetMenuExpanded = true
                                        },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.MoreVert,
                                            contentDescription = "Options",
                                            tint = StudioColors.TextSecondary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }

                                    DropdownMenu(
                                        expanded = assetMenuExpanded && activeAsset?.id == asset.id,
                                        onDismissRequest = { assetMenuExpanded = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Rename") },
                                            onClick = {
                                                assetName = asset.fileName
                                                assetMenuExpanded = false
                                                dialogMode = "renameAsset"
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Move to folder") },
                                            onClick = {
                                                moveCategoryId = asset.categoryId
                                                assetMenuExpanded = false
                                                dialogMode = "moveAsset"
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Delete", color = StudioColors.DangerRed) },
                                            onClick = {
                                                assetMenuExpanded = false
                                                dialogMode = "deleteAsset"
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialogs
    if (dialogMode == "renameAsset" && activeAsset != null) {
        AlertDialog(
            onDismissRequest = { dialogMode = null },
            title = { Text("Rename audio") },
            text = {
                OutlinedTextField(
                    value = assetName,
                    onValueChange = { assetName = it },
                    singleLine = true,
                    label = { Text("File name") }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = assetName.isNotBlank(),
                    onClick = {
                        activeAsset?.let { onRenameAsset(it, assetName.trim()) }
                        dialogMode = null
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { dialogMode = null }) { Text("Cancel") }
            }
        )
    }

    if (dialogMode == "moveAsset" && activeAsset != null) {
        AlertDialog(
            onDismissRequest = { dialogMode = null },
            title = { Text("Move to folder") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                    item {
                        TextButton(onClick = { moveCategoryId = null }) {
                            Text(if (moveCategoryId == null) "✓ Uncategorized" else "Uncategorized")
                        }
                    }
                    items(typeCategories, key = { it.id }) { cat ->
                        TextButton(onClick = { moveCategoryId = cat.id }) {
                            Text(
                                (if (moveCategoryId == cat.id) "✓ " else "") +
                                    categoryLabel(cat, categoryById)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    activeAsset?.let { onMoveAsset(it, moveCategoryId) }
                    dialogMode = null
                }) { Text("Move") }
            },
            dismissButton = {
                TextButton(onClick = { dialogMode = null }) { Text("Cancel") }
            }
        )
    }

    if (dialogMode == "deleteAsset" && activeAsset != null) {
        AlertDialog(
            onDismissRequest = { dialogMode = null },
            title = { Text("Delete audio?") },
            text = { Text("Remove ${activeAsset!!.fileName} from the offline library?") },
            confirmButton = {
                TextButton(onClick = {
                    activeAsset?.let { onDeleteAsset(it) }
                    dialogMode = null
                    activeAsset = null
                }) { Text("Delete", color = StudioColors.DangerRed) }
            },
            dismissButton = {
                TextButton(onClick = { dialogMode = null }) { Text("Cancel") }
            }
        )
    }

    if (dialogMode == "add" || dialogMode == "rename") {
        AlertDialog(
            onDismissRequest = { dialogMode = null },
            title = { Text(if (dialogMode == "add") "Create folder" else "Rename folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = categoryName,
                        onValueChange = { categoryName = it },
                        singleLine = true,
                        label = { Text("Folder name") }
                    )
                    if (dialogMode == "add") {
                        Box {
                            OutlinedButton(onClick = { parentMenuExpanded = true }) {
                                Text(
                                    parentCategoryId?.let(categoryById::get)?.name
                                        ?: "No parent (top-level)"
                                )
                            }
                            DropdownMenu(
                                expanded = parentMenuExpanded,
                                onDismissRequest = { parentMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("No parent (top-level)") },
                                    onClick = {
                                        parentCategoryId = null
                                        parentMenuExpanded = false
                                    }
                                )
                                typeCategories.forEach { cat ->
                                    DropdownMenuItem(
                                        text = { Text(categoryLabel(cat, categoryById)) },
                                        onClick = {
                                            parentCategoryId = cat.id
                                            parentMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = categoryName.isNotBlank(),
                    onClick = {
                        if (dialogMode == "add") {
                            onAddCategory(selectedType.name, categoryName.trim(), parentCategoryId)
                        } else {
                            selectedCategory?.let { onRenameCategory(it, categoryName.trim()) }
                        }
                        dialogMode = null
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { dialogMode = null }) { Text("Cancel") }
            }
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
                    selectedCategoryId = null
                    dialogMode = null
                }) { Text("Delete", color = StudioColors.DangerRed) }
            },
            dismissButton = {
                TextButton(onClick = { dialogMode = null }) { Text("Cancel") }
            }
        )
    }
}

private fun categoryLabel(
    category: AudioCategoryEntity,
    categoryById: Map<String, AudioCategoryEntity>
): String {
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
