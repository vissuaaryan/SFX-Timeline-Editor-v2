package com.vishal.sfxeditor

import android.net.Uri
import org.json.JSONObject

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
    val muted: Boolean = false,
    val solo: Boolean = false,
    val fadeCurve: String = "linear", // linear | exp | scurve
    val pitch: Float = 1.0f,          // 0.75f .. 1.50f
    val reverse: Boolean = false,
    val trimStartMs: Long = 0L,       // Slip edit offset into source audio
    val eqLowDb: Float = 0f,
    val eqMidDb: Float = 0f,
    val eqHighDb: Float = 0f,
    val hpfEnabled: Boolean = false,
    val lpfEnabled: Boolean = false,  // v4.0 Muffled / distant low-pass filter
    val compressorEnabled: Boolean = false, // v4.0 Broadcast punch compressor
    val stereoWidth: Float = 1.0f
)

data class SfxProject(
    val name: String,
    val durationMs: Long,
    val fps: Double,
    val preserveOriginalAudio: Boolean,
    val assets: List<AssetSlot>,
    val events: List<AudioEvent>,
    val masterVolume: Float = 1.0f,
    val originalAudioVolume: Float = 1.0f,
    val musicDucking: Boolean = true,
    val voiceAwareDucking: Boolean = true,
    val preventClipping: Boolean = true,
    val normalizeLufs: Boolean = true,
    val targetLufs: Float = -14f,
    val masterFadeOutMs: Long = 0L,
    val monoCheck: Boolean = false,   // v4.0 Mono compatibility check
    val exportQuality: String = "reels"
)

object ProjectParser {

    fun parse(raw: String): SfxProject {
        val repaired = repairJson(raw)
        val root = JSONObject(repaired)
        require(root.optString("schema_version").isNotBlank()) { "schema_version missing" }

        val project = root.getJSONObject("project")
        val settings = root.optJSONObject("audio_settings") ?: JSONObject()
        val mixing = root.optJSONObject("mixing") ?: JSONObject()
        val assetArray = root.getJSONArray("assets")
        val timelineArray = root.getJSONArray("timeline")

        val videoDuration = project.optLong("video_duration_ms", 0L)
        require(videoDuration > 0L) { "project.video_duration_ms must be > 0" }

        val assets = mutableListOf<AssetSlot>()
        val assetIds = mutableSetOf<String>()

        for (index in 0 until assetArray.length()) {
            val item = assetArray.getJSONObject(index)
            val id = item.optString("id").trim().ifBlank { "ASSET_${index + 1}" }
            val filename = item.optString("filename").trim().ifBlank { "$id.wav" }
            if (!assetIds.add(id)) continue

            assets += AssetSlot(
                id = id,
                filename = filename,
                type = item.optString("type", "sfx"),
                description = item.optString("description", ""),
                required = item.optBoolean("required", true),
                searchPhrase = item.optString("search_phrase", ""),
                sourceName = item.optString("source_name", ""),
                sourceUrl = item.optString("source_url", ""),
                libraryAssetId = item.optionalString("library_asset_id"),
                libraryCategoryId = item.optionalString("library_category_id") ?: item.optionalString("category_id")
            )
        }

        val events = mutableListOf<AudioEvent>()
        val eventIds = mutableSetOf<String>()

        for (index in 0 until timelineArray.length()) {
            val item = timelineArray.getJSONObject(index)
            var id = item.optString("event_id").trim().ifBlank { "EVENT_${index + 1}" }
            if (!eventIds.add(id)) {
                id = "${id}_${index + 1}"
                eventIds.add(id)
            }
            val assetId = item.optString("asset_id").trim()
            if (!assetIds.contains(assetId)) continue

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
                muted = item.optBoolean("muted", false),
                solo = item.optBoolean("solo", false),
                fadeCurve = item.optString("fade_curve", "linear"),
                pitch = item.optDouble("pitch", 1.0).coerceIn(0.75, 1.5).toFloat(),
                reverse = item.optBoolean("reverse", false),
                trimStartMs = item.optLong("trim_start_ms", 0L).coerceAtLeast(0L),
                eqLowDb = item.optDouble("eq_low_db", 0.0).coerceIn(-12.0, 12.0).toFloat(),
                eqMidDb = item.optDouble("eq_mid_db", 0.0).coerceIn(-12.0, 12.0).toFloat(),
                eqHighDb = item.optDouble("eq_high_db", 0.0).coerceIn(-12.0, 12.0).toFloat(),
                hpfEnabled = item.optBoolean("hpf_enabled", false),
                lpfEnabled = item.optBoolean("lpf_enabled", false),
                compressorEnabled = item.optBoolean("compressor_enabled", false),
                stereoWidth = item.optDouble("stereo_width", 1.0).coerceIn(0.0, 1.8).toFloat()
            )
        }

        return SfxProject(
            name = project.optString("project_name", "SFX Project").ifBlank { "SFX Project" },
            durationMs = videoDuration,
            fps = project.optDouble("fps", 30.0).coerceAtLeast(1.0),
            preserveOriginalAudio = settings.optBoolean("preserve_original_audio", true),
            assets = assets,
            events = events.sortedBy { it.startMs },
            masterVolume = settings.optDouble("master_volume", 1.0).coerceIn(0.0, 1.5).toFloat(),
            originalAudioVolume = 1.0f,
            musicDucking = mixing.optBoolean("music_ducking", true),
            voiceAwareDucking = mixing.optBoolean("music_ducking", true),
            preventClipping = mixing.optBoolean("prevent_clipping", true),
            normalizeLufs = true,
            targetLufs = settings.optDouble("target_lufs", -14.0).coerceIn(-24.0, -6.0).toFloat(),
            masterFadeOutMs = mixing.optLong("master_fade_out_ms", 0L).coerceIn(0L, videoDuration),
            monoCheck = false,
            exportQuality = "reels"
        )
    }

    private fun repairJson(raw: String): String {
        val cleaned = raw.trim()
            .removePrefix("```json").removePrefix("```JSON")
            .removePrefix("```").removeSuffix("```").trim()
        val startIdx = cleaned.indexOf('{')
        val endIdx = cleaned.lastIndexOf('}')
        require(startIdx >= 0 && endIdx > startIdx) {
            "No valid JSON object found. Paste the complete AI JSON output."
        }
        return cleaned.substring(startIdx, endIdx + 1).replace(Regex(",\\s*([}\\]])"), "$1")
    }

    private fun JSONObject.optionalString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).trim().takeIf { it.isNotEmpty() && !it.equals("null", true) }
    }
}
