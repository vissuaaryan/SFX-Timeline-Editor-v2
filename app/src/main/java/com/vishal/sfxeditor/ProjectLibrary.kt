package com.vishal.sfxeditor

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class SavedProject(
    val id: String,
    val name: String,
    val savedAt: Long,
    val videoUri: String,
    val videoName: String,
    val project: SfxProject,
    val assets: List<AssetSlot>,
    val events: List<AudioEvent>
)

object ProjectLibrary {
    private const val PREFS = "sfx_project_library"
    private const val KEY = "projects"

    fun load(context: Context): List<SavedProject> =
        loadAll(context).filterNot { it.id == ProjectRecoveryManager.RECOVERY_ID }

    fun loadRecoveryCheckpoint(context: Context): SavedProject? =
        loadAll(context).firstOrNull { it.id == ProjectRecoveryManager.RECOVERY_ID }

    private fun loadAll(context: Context): List<SavedProject> {
        return try {
            val array = JSONArray(
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY, "[]")
            )
            (0 until array.length())
                .mapNotNull { index ->
                    runCatching { decode(array.getJSONObject(index)) }.getOrNull()
                }
                .sortedByDescending { it.savedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun upsert(context: Context, item: SavedProject) {
        val all = loadAll(context)
            .filterNot { it.id == item.id }
            .toMutableList()
        all.add(item)
        persist(context, all)
    }

    fun delete(context: Context, id: String) {
        persist(context, loadAll(context).filterNot { it.id == id })
    }

    fun rename(context: Context, id: String, newName: String): Boolean {
        val cleanName = newName.trim()
        if (cleanName.isBlank()) return false

        val allProjects = loadAll(context).toMutableList()
        val index = allProjects.indexOfFirst { it.id == id }
        if (index < 0) return false

        allProjects[index] = allProjects[index].copy(
            name = cleanName,
            project = allProjects[index].project.copy(name = cleanName),
            savedAt = System.currentTimeMillis()
        )
        persist(context, allProjects)
        return true
    }

    fun duplicate(context: Context, id: String): SavedProject? {
        val source = load(context).firstOrNull { it.id == id } ?: return null
        val now = System.currentTimeMillis()
        val copyName = uniqueCopyName(source.name, load(context).map { it.name })
        val copy = source.copy(
            id = java.util.UUID.randomUUID().toString(),
            name = copyName,
            project = source.project.copy(name = copyName),
            savedAt = now
        )
        upsert(context, copy)
        return copy
    }

    /** Export a single project as a portable .sfxproj JSON string */
    fun exportToJsonString(saved: SavedProject): String = encode(saved).toString(2)

    /** Import a single project from a .sfxproj JSON string */
    fun importFromJsonString(raw: String): SavedProject {
        val decoded = decode(JSONObject(raw))
        return decoded.copy(
            id = java.util.UUID.randomUUID().toString(),
            savedAt = System.currentTimeMillis()
        )
    }

    private fun uniqueCopyName(original: String, existingNames: List<String>): String {
        val existing = existingNames.map { it.trim().lowercase() }.toSet()
        var candidate = "$original Copy"
        var suffix = 2
        while (candidate.lowercase() in existing) {
            candidate = "$original Copy $suffix"
            suffix++
        }
        return candidate
    }

    private fun persist(context: Context, items: List<SavedProject>) {
        val array = JSONArray()
        items.forEach { array.put(encode(it)) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, array.toString())
            .apply()
    }

    private fun encode(saved: SavedProject): JSONObject {
        val assetsJson = JSONArray()
        saved.assets.forEach { asset ->
            assetsJson.put(
                JSONObject()
                    .put("id", asset.id)
                    .put("filename", asset.filename)
                    .put("type", asset.type)
                    .put("description", asset.description)
                    .put("required", asset.required)
                    .put("searchPhrase", asset.searchPhrase)
                    .put("sourceName", asset.sourceName)
                    .put("sourceUrl", asset.sourceUrl)
                    .put("uri", asset.uri?.toString() ?: "")
                    .put("libraryAssetId", asset.libraryAssetId ?: JSONObject.NULL)
                    .put("libraryCategoryId", asset.libraryCategoryId ?: JSONObject.NULL)
            )
        }

        val eventsJson = JSONArray()
        saved.events.forEach { event ->
            eventsJson.put(
                JSONObject()
                    .put("id", event.id)
                    .put("assetId", event.assetId)
                    .put("startMs", event.startMs)
                    .put("endMs", event.endMs)
                    .put("durationMs", event.durationMs)
                    .put("layer", event.layer)
                    .put("volume", event.volume.toDouble())
                    .put("fadeInMs", event.fadeInMs)
                    .put("fadeOutMs", event.fadeOutMs)
                    .put("pan", event.pan.toDouble())
                    .put("visualAction", event.visualAction)
                    .put("reason", event.reason)
                    .put("priority", event.priority)
                    .put("duckingEnabled", event.duckingEnabled)
                    .put("muted", event.muted)
                    .put("solo", event.solo)
                    .put("fadeCurve", event.fadeCurve)
                    .put("pitch", event.pitch.toDouble())
                    .put("reverse", event.reverse)
                    .put("trimStartMs", event.trimStartMs)
                    .put("eqLowDb", event.eqLowDb.toDouble())
                    .put("eqMidDb", event.eqMidDb.toDouble())
                    .put("eqHighDb", event.eqHighDb.toDouble())
                    .put("hpfEnabled", event.hpfEnabled)
                    .put("lpfEnabled", event.lpfEnabled)
                    .put("compressorEnabled", event.compressorEnabled)
                    .put("stereoWidth", event.stereoWidth.toDouble())
            )
        }

        return JSONObject()
            .put("id", saved.id)
            .put("name", saved.name)
            .put("savedAt", saved.savedAt)
            .put("videoUri", saved.videoUri)
            .put("videoName", saved.videoName)
            .put(
                "project",
                JSONObject()
                    .put("name", saved.project.name)
                    .put("durationMs", saved.project.durationMs)
                    .put("fps", saved.project.fps)
                    .put("preserveOriginalAudio", saved.project.preserveOriginalAudio)
                    .put("masterVolume", saved.project.masterVolume.toDouble())
                    .put("originalAudioVolume", saved.project.originalAudioVolume.toDouble())
                    .put("musicDucking", saved.project.musicDucking)
                    .put("voiceAwareDucking", saved.project.voiceAwareDucking)
                    .put("preventClipping", saved.project.preventClipping)
                    .put("normalizeLufs", saved.project.normalizeLufs)
                    .put("targetLufs", saved.project.targetLufs.toDouble())
                    .put("masterFadeOutMs", saved.project.masterFadeOutMs)
                    .put("monoCheck", saved.project.monoCheck)
                    .put("exportQuality", saved.project.exportQuality)
            )
            .put("assets", assetsJson)
            .put("events", eventsJson)
    }

    private fun decode(json: JSONObject): SavedProject {
        val projectJson = json.getJSONObject("project")
        val assetsJson = json.getJSONArray("assets")

        val assets = (0 until assetsJson.length()).map { index ->
            val asset = assetsJson.getJSONObject(index)
            AssetSlot(
                id = asset.getString("id"),
                filename = asset.getString("filename"),
                type = asset.optString("type", "sfx"),
                description = asset.optString("description", ""),
                required = asset.optBoolean("required", true),
                searchPhrase = asset.optString("searchPhrase", ""),
                sourceName = asset.optString("sourceName", ""),
                sourceUrl = asset.optString("sourceUrl", ""),
                uri = asset.optString("uri").takeIf { it.isNotBlank() }?.let(Uri::parse),
                libraryAssetId = asset.optionalNullableString("libraryAssetId"),
                libraryCategoryId = asset.optionalNullableString("libraryCategoryId")
            )
        }

        val eventsJson = json.getJSONArray("events")
        val events = (0 until eventsJson.length()).map { index ->
            val event = eventsJson.getJSONObject(index)
            AudioEvent(
                id = event.getString("id"),
                assetId = event.getString("assetId"),
                startMs = event.getLong("startMs"),
                endMs = event.getLong("endMs"),
                durationMs = event.getLong("durationMs"),
                layer = event.optInt("layer", 1),
                volume = event.optDouble("volume", 1.0).toFloat(),
                fadeInMs = event.optLong("fadeInMs", 0L),
                fadeOutMs = event.optLong("fadeOutMs", 0L),
                pan = event.optDouble("pan", 0.0).toFloat(),
                visualAction = event.optString("visualAction", ""),
                reason = event.optString("reason", ""),
                priority = event.optString("priority", "medium"),
                duckingEnabled = event.optBoolean("duckingEnabled", false),
                muted = event.optBoolean("muted", false),
                solo = event.optBoolean("solo", false),
                fadeCurve = event.optString("fadeCurve", "linear"),
                pitch = event.optDouble("pitch", 1.0).toFloat(),
                reverse = event.optBoolean("reverse", false),
                trimStartMs = event.optLong("trimStartMs", 0L),
                eqLowDb = event.optDouble("eqLowDb", 0.0).toFloat(),
                eqMidDb = event.optDouble("eqMidDb", 0.0).toFloat(),
                eqHighDb = event.optDouble("eqHighDb", 0.0).toFloat(),
                hpfEnabled = event.optBoolean("hpfEnabled", false),
                lpfEnabled = event.optBoolean("lpfEnabled", false),
                compressorEnabled = event.optBoolean("compressorEnabled", false),
                stereoWidth = event.optDouble("stereoWidth", 1.0).toFloat()
            )
        }

        return SavedProject(
            id = json.getString("id"),
            name = json.getString("name"),
            savedAt = json.optLong("savedAt", 0L),
            videoUri = json.optString("videoUri", ""),
            videoName = json.optString("videoName", ""),
            project = SfxProject(
                name = projectJson.getString("name"),
                durationMs = projectJson.getLong("durationMs"),
                fps = projectJson.optDouble("fps", 30.0),
                preserveOriginalAudio = projectJson.optBoolean("preserveOriginalAudio", true),
                assets = assets,
                events = events,
                masterVolume = projectJson.optDouble("masterVolume", 1.0).toFloat(),
                originalAudioVolume = projectJson.optDouble("originalAudioVolume", 1.0).toFloat(),
                musicDucking = projectJson.optBoolean("musicDucking", true),
                voiceAwareDucking = projectJson.optBoolean("voiceAwareDucking", true),
                preventClipping = projectJson.optBoolean("preventClipping", true),
                normalizeLufs = projectJson.optBoolean("normalizeLufs", true),
                targetLufs = projectJson.optDouble("targetLufs", -14.0).toFloat(),
                masterFadeOutMs = projectJson.optLong("masterFadeOutMs", 0L),
                monoCheck = projectJson.optBoolean("monoCheck", false),
                exportQuality = projectJson.optString("exportQuality", "reels")
            ),
            assets = assets,
            events = events
        )
    }

    private fun JSONObject.optionalNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }
}
