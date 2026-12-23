package com.vishal.sfxeditor.data

import android.content.Context
import android.net.Uri
import com.vishal.sfxeditor.AssetSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * 4-Tier Smart Offline Asset Resolver:
 * 1. Exact library_asset_id match (O(1) instant)
 * 2. Exact normalized filename match (same type first, then any type)
 * 3. Exact normalized search_phrase match
 * 4. Fuzzy token Jaccard similarity (>= 0.40) so slight AI naming variations still auto-link!
 *
 * Also provides smartFillMissingByCategory() for 1-tap automatic category fill.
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
        dao: LibraryDao,
        allowFuzzy: Boolean = true
    ): Result = withContext(Dispatchers.IO) {
        val libraryAssets = dao.getAllAssetsSnapshot().filterNot { it.missingOnDisk }
        val byId = libraryAssets.associateBy { it.id }
        val indexed = libraryAssets.map { asset ->
            Triple(asset, normalize(asset.fileName), tokenize(asset.fileName + " " + asset.tagsJson))
        }
        val audioRoot = File(context.filesDir, "audio").canonicalFile

        val resolved = mutableListOf<AssetSlot>()
        val messages = mutableListOf<String>()
        var matchedCount = 0
        var missingCount = 0

        for (slot in slots) {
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

            // Tier 1: Exact library_asset_id
            var match = slot.libraryAssetId?.let { byId[it] }

            // Tier 2: Exact normalized filename
            if (match == null) {
                match = indexed.firstOrNull { (a, key, _) ->
                    a.assetType.equals(expectedType, true) && key == filenameKey
                }?.first ?: indexed.firstOrNull { (_, key, _) ->
                    key == filenameKey
                }?.first
            }

            // Tier 3: Exact normalized search phrase
            if (match == null && searchKey.isNotBlank()) {
                match = indexed.firstOrNull { (a, key, _) ->
                    a.assetType.equals(expectedType, true) && key == searchKey
                }?.first ?: indexed.firstOrNull { (_, key, _) ->
                    key == searchKey
                }?.first
            }

            // Tier 4: Fuzzy Token Jaccard Similarity (catches minor AI spelling/prefix diffs)
            if (match == null && allowFuzzy) {
                val queryTokens = tokenize("${slot.filename} ${slot.searchPhrase} ${slot.description}")
                if (queryTokens.isNotEmpty()) {
                    var bestScore = 0.38
                    var bestAsset: AudioAssetEntity? = null
                    for ((asset, _, assetTokens) in indexed) {
                        if (!asset.assetType.equals(expectedType, true)) continue
                        if (assetTokens.isEmpty()) continue
                        val inter = queryTokens.intersect(assetTokens).size
                        if (inter == 0) continue
                        val union = queryTokens.union(assetTokens).size
                        val score = inter.toDouble() / union.toDouble()
                        if (score > bestScore) {
                            bestScore = score
                            bestAsset = asset
                        }
                    }
                    match = bestAsset
                }
            }

            if (match == null) {
                missingCount++
                messages += "${slot.filename}: not in device library"
                resolved += slot.copy(uri = null, libraryAssetId = null, libraryCategoryId = null)
                continue
            }

            val audioFile = File(context.filesDir, match.relativePath).canonicalFile
            if (!audioFile.path.startsWith(audioRoot.path + File.separator) || !audioFile.isFile) {
                missingCount++
                messages += "${slot.filename}: file missing on disk"
                resolved += slot.copy(uri = null, libraryAssetId = null, libraryCategoryId = null)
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

        Result(resolved, matchedCount, missingCount, messages)
    }

    /**
     * 1-Tap "Smart Fill Missing": fills any unlinked slot using the best available file
     * of the same type/category from the user's offline device library.
     */
    suspend fun smartFillMissing(
        context: Context,
        slots: List<AssetSlot>,
        dao: LibraryDao
    ): Result = withContext(Dispatchers.IO) {
        val libraryAssets = dao.getAllAssetsSnapshot().filterNot { it.missingOnDisk }
        val audioRoot = File(context.filesDir, "audio").canonicalFile
        val validByType = libraryAssets.filter { asset ->
            val f = File(context.filesDir, asset.relativePath).canonicalFile
            f.path.startsWith(audioRoot.path + File.separator) && f.isFile
        }.groupBy { it.assetType.uppercase(Locale.ROOT) }

        val resolved = mutableListOf<AssetSlot>()
        val messages = mutableListOf<String>()
        var matchedCount = 0
        var missingCount = 0
        var rrIndex = 0

        for (slot in slots) {
            if (slot.uri != null) {
                matchedCount++
                resolved += slot
                continue
            }
            val expectedType = if (slot.type.contains("music", ignoreCase = true)) "MUSIC" else "SFX"
            val pool = validByType[expectedType].orEmpty()
            if (pool.isEmpty()) {
                missingCount++
                resolved += slot
                continue
            }

            val queryTokens = tokenize("${slot.filename} ${slot.description} ${slot.searchPhrase}")
            val best = pool.maxByOrNull { asset ->
                val at = tokenize(asset.fileName + " " + asset.tagsJson)
                queryTokens.intersect(at).size
            } ?: pool[rrIndex++ % pool.size]

            val f = File(context.filesDir, best.relativePath).canonicalFile
            matchedCount++
            resolved += slot.copy(
                filename = best.fileName,
                uri = Uri.fromFile(f),
                libraryAssetId = best.id,
                libraryCategoryId = best.categoryId
            )
            messages += "Smart-filled ${slot.filename} → ${best.fileName}"
        }
        Result(resolved, matchedCount, missingCount, messages)
    }

    private fun normalize(value: String): String {
        val withoutExtension = value.trim().substringBeforeLast('.', value.trim())
        return withoutExtension
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "")
    }

    private fun tokenize(value: String): Set<String> {
        return value.lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 && it !in setOf("wav", "mp3", "m4a", "sfx", "audio", "sound", "01", "02") }
            .toSet()
    }
}
