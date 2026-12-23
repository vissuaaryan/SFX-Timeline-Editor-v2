package com.vishal.sfxeditor

import android.net.Uri
import org.json.JSONObject

/**
 * A project asset can point to an item already stored in the offline library.
 * Library IDs are optional so older project JSON files remain compatible.
 */
data class AssetSlot(
    val id: String,
    val filename: String,
    val type: String,
    val description: String,
    val required: Boolean,
    val searchPhrase: String = "",
    val sourceName: String = "",
    val sourceUrl: String = "",
    val uri: Uri? = null,
    val libraryAssetId: String? = null,
    val libraryCategoryId: String? = null
)

data class AudioEvent(
    val id: String,
    val assetId: String,
    val startMs: Long,
    val endMs: Long,
    val durationMs: Long,
    val layer: Int,
    val volume: Float,
    val fadeInMs: Long,
    val fadeOutMs: Long,
    val pan: Float,
    val visualAction: String,
    val reason: String,
    val priority: String = "medium",
    val duckingEnabled: Boolean = false,
    val muted: Boolean = false
)

data class SfxProject(
    val name: String,
    val durationMs: Long,
    val fps: Double,
    val preserveOriginalAudio: Boolean,
    val assets: List<AssetSlot>,
    val events: List<AudioEvent>,
    val masterVolume: Float = 1.0f,
    val musicDucking: Boolean = true,
    val preventClipping: Boolean = true,
    val masterFadeOutMs: Long = 0L
)

object ProjectParser {
    fun parse(raw: String): SfxProject {
        // Strip optional markdown code fences if the user pasted ```json ... ```
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val startIdx = cleaned.indexOf('{')
        val endIdx = cleaned.lastIndexOf('}')
        require(startIdx >= 0 && endIdx > startIdx) {
            "No valid JSON object found. Paste the complete AI JSON output."
        }
        val jsonBody = cleaned.substring(startIdx, endIdx + 1)

        val root = JSONObject(jsonBody)
        require(root.optString("schema_version").isNotBlank()) {
            "schema_version missing"
        }

        val project = root.getJSONObject("project")
        val settings = root.optJSONObject("audio_settings") ?: JSONObject()
        val mixing = root.optJSONObject("mixing") ?: JSONObject()
        val assetArray = root.getJSONArray("assets")
        val timelineArray = root.getJSONArray("timeline")

        val videoDuration = project.optLong("video_duration_ms", 0L)
        require(videoDuration > 0L) {
            "project.video_duration_ms must be > 0"
        }

        val assets = mutableListOf<AssetSlot>()
        val assetIds = mutableSetOf<String>()

        for (index in 0 until assetArray.length()) {
            val item = assetArray.getJSONObject(index)
            val id = item.optString("id").trim()
            val filename = item.optString("filename").trim()

            require(id.isNotBlank() && filename.isNotBlank()) {
                "Asset #${index + 1}: id/filename missing"
            }
            require(assetIds.add(id)) { "Duplicate asset ID $id" }

            val libraryAssetId = item.optionalString("library_asset_id")
            val libraryCategoryId = item.optionalString("library_category_id")
                ?: item.optionalString("category_id")

            assets += AssetSlot(
                id = id,
                filename = filename,
                type = item.optString("type", "sfx"),
                description = item.optString("description", ""),
                required = item.optBoolean("required", true),
                searchPhrase = item.optString("search_phrase", ""),
                sourceName = item.optString("source_name", ""),
                sourceUrl = item.optString("source_url", ""),
                libraryAssetId = libraryAssetId,
                libraryCategoryId = libraryCategoryId
            )
        }

        val events = mutableListOf<AudioEvent>()
        val eventIds = mutableSetOf<String>()

        for (index in 0 until timelineArray.length()) {
            val item = timelineArray.getJSONObject(index)
            val id = item.optString("event_id").trim().ifBlank { "EVENT_${index + 1}" }
            val assetId = item.optString("asset_id").trim()

            require(eventIds.add(id)) {
                "Duplicate event ID $id at row ${index + 1}"
            }
            require(assetIds.contains(assetId)) {
                "$id references unknown asset $assetId"
            }

            val rawStart = item.optLong("start_ms", 0L).coerceAtLeast(0L)
            val rawEnd = item.optLong("end_ms", rawStart + item.optLong("duration_ms", 500L))
            val clampedStart = rawStart.coerceAtMost((videoDuration - 1L).coerceAtLeast(0L))
            val clampedEnd = rawEnd.coerceIn(clampedStart + 1L, videoDuration)
            val durationMs = (clampedEnd - clampedStart).coerceAtLeast(1L)

            val volume = item.optDouble("volume", 1.0).coerceIn(0.0, 1.5)
            val pan = item.optDouble("pan", 0.0).coerceIn(-1.0, 1.0)

            var fadeInMs = item.optLong("fade_in_ms", 0L).coerceAtLeast(0L)
            var fadeOutMs = item.optLong("fade_out_ms", 0L).coerceAtLeast(0L)
            if (fadeInMs + fadeOutMs > durationMs) {
                val scale = durationMs.toDouble() / (fadeInMs + fadeOutMs).toDouble()
                fadeInMs = (fadeInMs * scale).toLong()
                fadeOutMs = (fadeOutMs * scale).toLong()
            }

            events += AudioEvent(
                id = id,
                assetId = assetId,
                startMs = clampedStart,
                endMs = clampedEnd,
                durationMs = durationMs,
                layer = item.optInt("layer", 1).coerceAtLeast(0),
                volume = volume.toFloat(),
                fadeInMs = fadeInMs,
                fadeOutMs = fadeOutMs,
                pan = pan.toFloat(),
                visualAction = item.optString("visual_action", ""),
                reason = item.optString("reason", ""),
                priority = item.optString("priority", "medium"),
                duckingEnabled = item.optBoolean("ducking_enabled", false),
                muted = item.optBoolean("muted", false)
            )
        }

        val masterVolume = settings.optDouble("master_volume", 1.0).coerceIn(0.0, 1.5).toFloat()
        val musicDucking = mixing.optBoolean("music_ducking", true)
        val preventClipping = mixing.optBoolean("prevent_clipping", true)
        val masterFadeOutMs = mixing.optLong("master_fade_out_ms", 0L).coerceIn(0L, videoDuration)

        return SfxProject(
            name = project.optString("project_name", "SFX Project").ifBlank { "SFX Project" },
            durationMs = videoDuration,
            fps = project.optDouble("fps", 30.0).coerceAtLeast(1.0),
            preserveOriginalAudio = settings.optBoolean("preserve_original_audio", true),
            assets = assets,
            events = events.sortedBy { it.startMs },
            masterVolume = masterVolume,
            musicDucking = musicDucking,
            preventClipping = preventClipping,
            masterFadeOutMs = masterFadeOutMs
        )
    }

    private fun JSONObject.optionalString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).trim().takeIf { it.isNotEmpty() && !it.equals("null", true) }
    }
}
