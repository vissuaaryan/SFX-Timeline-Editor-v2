package com.vishal.sfxeditor.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds an offline audio library manifest for AI sound-design prompts.
 * Supports:
 * - Ultra-Compact TSV mode (~75% fewer tokens than JSON — essential for 5,000-10,000 files!)
 * - Standard JSON mode
 * - Optional folder/category & favorites filtering
 */
object LibraryManifestBuilder {

    data class ManifestOutput(
        val content: String,
        val assetCount: Int,
        val folderCount: Int,
        val estimatedTokens: Int
    )

    fun buildCompactTsv(
        assets: List<AudioAssetEntity>,
        categories: List<AudioCategoryEntity>,
        onlyFavorites: Boolean = false,
        allowedCategoryIds: Set<String>? = null
    ): ManifestOutput {
        val categoryById = categories.associateBy { it.id }
        val filtered = assets.filter { asset ->
            !asset.missingOnDisk &&
                (!onlyFavorites || asset.isFavorite) &&
                (allowedCategoryIds == null || allowedCategoryIds.isEmpty() || asset.categoryId in allowedCategoryIds)
        }.sortedWith(compareBy<AudioAssetEntity> { it.assetType }.thenBy { it.fileName.lowercase() })

        val sb = StringBuilder(filtered.size * 64 + 256)
        sb.appendLine("FORMAT: TSV (asset_id|filename|type|category|duration_ms|tags)")
        sb.appendLine("TOTAL: ${filtered.size} offline files (SFX: ${filtered.count { it.assetType == AudioType.SFX.name }}, MUSIC: ${filtered.count { it.assetType == AudioType.MUSIC.name }})")
        for (asset in filtered) {
            val cat = asset.categoryId?.let(categoryById::get)?.name ?: "General"
            val tags = parseTagsList(asset.tagsJson).joinToString(",")
            sb.append(asset.id).append('|')
                .append(asset.fileName).append('|')
                .append(asset.assetType.lowercase()).append('|')
                .append(cat).append('|')
                .append(asset.durationMs).append('|')
                .append(tags).append('\n')
        }

        val text = sb.toString()
        return ManifestOutput(
            content = text,
            assetCount = filtered.size,
            folderCount = categories.size,
            estimatedTokens = (text.length / 4).coerceAtLeast(1)
        )
    }

    fun build(
        assets: List<AudioAssetEntity>,
        categories: List<AudioCategoryEntity>
    ): JSONObject {
        val categoryById = categories.associateBy { it.id }
        val categoryJson = JSONArray()
        categories
            .sortedWith(compareBy<AudioCategoryEntity> { it.assetType }.thenBy { it.sortOrder }.thenBy { it.name.lowercase() })
            .forEach { category ->
                categoryJson.put(
                    JSONObject()
                        .put("category_id", category.id)
                        .put("name", category.name)
                        .put("type", category.assetType.lowercase())
                        .put("parent_id", category.parentId ?: JSONObject.NULL)
                )
            }

        val assetJson = JSONArray()
        assets
            .filterNot { it.missingOnDisk }
            .sortedWith(compareBy<AudioAssetEntity> { it.assetType }.thenBy { it.fileName.lowercase() })
            .forEach { asset ->
                val category = asset.categoryId?.let(categoryById::get)
                assetJson.put(
                    JSONObject()
                        .put("asset_id", asset.id)
                        .put("filename", asset.fileName)
                        .put("type", asset.assetType.lowercase())
                        .put("category", category?.name ?: "Uncategorized")
                        .put("duration_ms", asset.durationMs)
                        .put("tags", parseTags(asset.tagsJson))
                )
            }

        return JSONObject()
            .put("manifest_version", "2.0")
            .put("total_assets", assetJson.length())
            .put("folders", categoryJson)
            .put("assets", assetJson)
    }

    private fun parseTagsList(raw: String): List<String> {
        return try {
            val parsed = JSONArray(raw)
            (0 until parsed.length()).mapNotNull { i ->
                parsed.optString(i).trim().takeIf { it.isNotEmpty() }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseTags(raw: String): JSONArray {
        val arr = JSONArray()
        parseTagsList(raw).forEach { arr.put(it) }
        return arr
    }
}
