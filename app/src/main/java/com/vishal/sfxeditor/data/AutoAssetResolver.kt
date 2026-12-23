package com.vishal.sfxeditor.data

import android.content.Context
import android.net.Uri
import com.vishal.sfxeditor.AssetSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Resolves project asset slots against the user's offline audio library.
 * Priority order:
 * 1. Exact library_asset_id match (if provided by AI from manifest)
 * 2. Exact normalized filename match (same audio type first, then any type)
 * 3. Exact normalized search_phrase match
 */
object AutoAssetResolver {

    data class Result(
        val assets: List<AssetSlot>,
        val matched: Int,
        val missing: Int,
        val messages: List<String>
    )

    suspend fun resolve(
        context: Context,
        slots: List<AssetSlot>,
        dao: LibraryDao
    ): Result = withContext(Dispatchers.IO) {
        val libraryAssets = dao.getAllAssets().first().filterNot { it.missingOnDisk }
        val byId = libraryAssets.associateBy { it.id }
        val normalizedList = libraryAssets.map { it to normalize(it.fileName) }
        val audioRoot = File(context.filesDir, "audio").canonicalFile

        val resolved = mutableListOf<AssetSlot>()
        val messages = mutableListOf<String>()
        var matchedCount = 0
        var missingCount = 0

        for (slot in slots) {
            // Keep already-linked valid URI if present
            if (slot.uri != null) {
                matchedCount++
                resolved += slot
                continue
            }

            val expectedType = if (slot.type.contains("music", ignoreCase = true)) {
                AudioType.MUSIC.name
            } else {
                AudioType.SFX.name
            }

            val filenameKey = normalize(slot.filename)
            val searchKey = normalize(slot.searchPhrase)

            // 1. Direct library_asset_id match (highest accuracy!)
            val directMatch = slot.libraryAssetId?.let { byId[it] }

            // 2. Exact normalized filename match (prefer matching type, fallback to any type)
            val filenameMatch = directMatch
                ?: normalizedList.firstOrNull { (asset, key) ->
                    asset.assetType.equals(expectedType, true) && key == filenameKey
                }?.first
                ?: normalizedList.firstOrNull { (_, key) ->
                    key == filenameKey
                }?.first

            // 3. Exact normalized search phrase match
            val match = filenameMatch
                ?: if (searchKey.isNotBlank()) {
                    normalizedList.firstOrNull { (asset, key) ->
                        asset.assetType.equals(expectedType, true) && key == searchKey
                    }?.first ?: normalizedList.firstOrNull { (_, key) ->
                        key == searchKey
                    }?.first
                } else {
                    null
                }

            if (match == null) {
                missingCount++
                messages += "${slot.filename}: not found in offline library"
                resolved += slot.copy(
                    uri = null,
                    libraryAssetId = null,
                    libraryCategoryId = null
                )
                continue
            }

            val audioFile = File(context.filesDir, match.relativePath).canonicalFile
            if (!audioFile.path.startsWith(audioRoot.path + File.separator) || !audioFile.isFile) {
                missingCount++
                messages += "${slot.filename}: library file missing on disk"
                resolved += slot.copy(
                    uri = null,
                    libraryAssetId = null,
                    libraryCategoryId = null
                )
                continue
            }

            matchedCount++
            resolved += slot.copy(
                filename = match.fileName,
                uri = Uri.fromFile(audioFile),
                libraryAssetId = match.id,
                libraryCategoryId = match.categoryId
            )
            messages += "${slot.filename} → ${match.fileName}"
        }

        Result(
            assets = resolved,
            matched = matchedCount,
            missing = missingCount,
            messages = messages
        )
    }

    private fun normalize(value: String): String {
        val withoutExtension = value.trim().substringBeforeLast('.', value.trim())
        return withoutExtension
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "")
    }
}
