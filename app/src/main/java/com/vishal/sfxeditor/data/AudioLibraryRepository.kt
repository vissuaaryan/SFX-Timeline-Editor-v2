package com.vishal.sfxeditor.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

enum class AudioType {
    SFX,
    MUSIC
}

sealed class AudioImportResult {
    data class Success(val asset: AudioAssetEntity) : AudioImportResult()
    data class Duplicate(val existing: AudioAssetEntity?) : AudioImportResult()
    data class Failure(val reason: String) : AudioImportResult()
}

data class ZipImportSummary(
    val imported: Int,
    val duplicates: Int,
    val failed: Int
)

data class StorageStats(
    val libraryBytes: Long,
    val cacheBytes: Long,
    val totalFiles: Int
)

class AudioLibraryRepository(
    private val context: Context,
    private val dao: LibraryDao
) {

    companion object {
        private val SUPPORTED_EXTS = setOf("wav", "mp3", "m4a", "aac", "ogg", "flac", "opus")
    }

    suspend fun prepareAudioForBatch(
        uri: Uri,
        type: AudioType,
        categoryId: String? = null,
        knownHashes: MutableSet<String>
    ): AudioImportResult = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val originalName = getDisplayName(uri)
            ?: "audio_${System.currentTimeMillis()}"

        val extension = originalName
            .substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
            .takeIf { it.matches(Regex("[a-z0-9]{1,10}")) }
            ?: resolver.getType(uri)
                ?.substringAfter("/")
                ?.substringBefore(";")
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it.matches(Regex("[a-z0-9]{1,10}")) }
            ?: "audio"

        val directory = File(
            context.filesDir,
            if (type == AudioType.SFX) "audio/sfx" else "audio/music"
        )
        if (!directory.exists() && !directory.mkdirs()) {
            return@withContext AudioImportResult.Failure("Could not create audio storage directory")
        }

        val id = UUID.randomUUID().toString()
        val temporaryFile = File(directory, "$id.tmp")
        var finalFile: File? = null

        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = resolver.openInputStream(uri)
                ?: return@withContext AudioImportResult.Failure("Cannot open selected audio file")

            var totalBytes = 0L
            input.use { source ->
                temporaryFile.outputStream().buffered(64 * 1024).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = source.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        totalBytes += count
                    }
                }
            }

            if (totalBytes == 0L) {
                temporaryFile.delete()
                return@withContext AudioImportResult.Failure("Audio file is empty")
            }

            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val isNewHash = synchronized(knownHashes) { knownHashes.add(hash) }
            if (!isNewHash) {
                temporaryFile.delete()
                return@withContext AudioImportResult.Duplicate(null)
            }

            val durationMs = extractDurationMs(temporaryFile)
            if (durationMs <= 0L) {
                synchronized(knownHashes) { knownHashes.remove(hash) }
                temporaryFile.delete()
                return@withContext AudioImportResult.Failure("Unsupported or invalid audio file")
            }

            val storedName = "$id.$extension"
            finalFile = File(directory, storedName)
            if (!temporaryFile.renameTo(finalFile)) {
                synchronized(knownHashes) { knownHashes.remove(hash) }
                temporaryFile.delete()
                return@withContext AudioImportResult.Failure("Could not save audio file")
            }

            val relativePath = if (type == AudioType.SFX) "audio/sfx/$storedName" else "audio/music/$storedName"
            val autoTags = extractAutoTags(originalName)
            val resolvedCategory = categoryId ?: guessDefaultCategoryId(originalName, type)

            val asset = AudioAssetEntity(
                id = id,
                fileName = originalName,
                assetType = type.name,
                relativePath = relativePath,
                categoryId = resolvedCategory,
                durationMs = durationMs,
                sizeBytes = totalBytes,
                sha256 = hash,
                extension = extension,
                tagsJson = autoTags,
                importedAt = System.currentTimeMillis()
            )
            AudioImportResult.Success(asset)
        } catch (error: SecurityException) {
            temporaryFile.delete()
            finalFile?.delete()
            AudioImportResult.Failure("Permission denied while reading audio")
        } catch (error: IOException) {
            temporaryFile.delete()
            finalFile?.delete()
            AudioImportResult.Failure(error.message ?: "Audio import failed")
        } catch (error: Exception) {
            temporaryFile.delete()
            finalFile?.delete()
            AudioImportResult.Failure(error.message ?: "Unexpected import error")
        }
    }

    /**
     * Direct ZIP Pack Importer: extracts all supported audio files inside a .zip archive
     * in chunks of 20 into Room DB with zero UI lag and auto-tagging.
     */
    suspend fun importZipPack(
        zipUri: Uri,
        type: AudioType,
        categoryId: String?,
        onProgress: (Int, Int) -> Unit
    ): ZipImportSummary = withContext(Dispatchers.IO) {
        val knownHashes = dao.getAllHashes().toMutableSet()
        val directory = File(
            context.filesDir,
            if (type == AudioType.SFX) "audio/sfx" else "audio/music"
        )
        if (!directory.exists()) directory.mkdirs()

        var imported = 0
        var duplicates = 0
        var failed = 0
        val pendingBatch = mutableListOf<AudioAssetEntity>()

        context.contentResolver.openInputStream(zipUri)?.use { rawIn ->
            ZipInputStream(BufferedInputStream(rawIn, 64 * 1024)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val fileName = entry.name.substringAfterLast('/')
                        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if (ext in SUPPORTED_EXTS && !fileName.startsWith("._")) {
                            val id = UUID.randomUUID().toString()
                            val tmp = File(directory, "$id.tmp")
                            try {
                                val digest = MessageDigest.getInstance("SHA-256")
                                var totalBytes = 0L
                                tmp.outputStream().buffered(64 * 1024).use { out ->
                                    val buf = ByteArray(64 * 1024)
                                    while (true) {
                                        val r = zis.read(buf)
                                        if (r <= 0) break
                                        out.write(buf, 0, r)
                                        digest.update(buf, 0, r)
                                        totalBytes += r
                                    }
                                }
                                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                                if (totalBytes == 0L) {
                                    tmp.delete()
                                    failed++
                                } else if (!knownHashes.add(hash)) {
                                    tmp.delete()
                                    duplicates++
                                } else {
                                    val dur = extractDurationMs(tmp)
                                    val finalFile = File(directory, "$id.$ext")
                                    if (dur > 0L && tmp.renameTo(finalFile)) {
                                        val relPath = if (type == AudioType.SFX) "audio/sfx/$id.$ext" else "audio/music/$id.$ext"
                                        pendingBatch += AudioAssetEntity(
                                            id = id,
                                            fileName = fileName,
                                            assetType = type.name,
                                            relativePath = relPath,
                                            categoryId = categoryId ?: guessDefaultCategoryId(fileName, type),
                                            durationMs = dur,
                                            sizeBytes = totalBytes,
                                            sha256 = hash,
                                            extension = ext,
                                            tagsJson = extractAutoTags(fileName),
                                            importedAt = System.currentTimeMillis()
                                        )
                                        imported++
                                        if (pendingBatch.size >= 20) {
                                            dao.insertAssets(pendingBatch.toList())
                                            pendingBatch.clear()
                                            onProgress(imported, duplicates)
                                        }
                                    } else {
                                        knownHashes.remove(hash)
                                        tmp.delete()
                                        failed++
                                    }
                                }
                            } catch (_: Exception) {
                                tmp.delete()
                                failed++
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }

        if (pendingBatch.isNotEmpty()) {
            dao.insertAssets(pendingBatch.toList())
            pendingBatch.clear()
        }
        onProgress(imported, duplicates)
        ZipImportSummary(imported, duplicates, failed)
    }

    /** Scans offline library and removes entries whose physical audio files are missing on disk */
    suspend fun cleanBrokenAssets(): Int = withContext(Dispatchers.IO) {
        val all = dao.getAllAssetsSnapshot()
        val brokenIds = all.filter { asset ->
            val f = File(context.filesDir, asset.relativePath)
            !f.exists() || !f.isFile || f.length() <= 0L
        }.map { it.id }

        if (brokenIds.isNotEmpty()) {
            brokenIds.chunked(200).forEach { chunk ->
                dao.deleteAssetsByIds(chunk)
            }
        }
        brokenIds.size
    }

    suspend fun getStorageStats(): StorageStats = withContext(Dispatchers.IO) {
        val audioDir = File(context.filesDir, "audio")
        var libBytes = 0L
        var filesCount = 0
        if (audioDir.exists()) {
            audioDir.walkTopDown().filter { it.isFile }.forEach {
                libBytes += it.length()
                filesCount++
            }
        }
        var cacheBytes = 0L
        context.cacheDir.walkTopDown().filter { it.isFile }.forEach {
            cacheBytes += it.length()
        }
        StorageStats(libBytes, cacheBytes, filesCount)
    }

    suspend fun clearRenderCache(): Long = withContext(Dispatchers.IO) {
        var freed = 0L
        context.cacheDir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.startsWith("sfx_") || f.name.startsWith("SFX_"))) {
                freed += f.length()
                f.delete()
            }
        }
        freed
    }

    suspend fun insertBatch(assets: List<AudioAssetEntity>) = withContext(Dispatchers.IO) {
        if (assets.isNotEmpty()) dao.insertAssets(assets)
    }

    suspend fun loadExistingHashes(): MutableSet<String> = withContext(Dispatchers.IO) {
        dao.getAllHashes().toMutableSet()
    }

    suspend fun deleteAudio(asset: AudioAssetEntity): Boolean = withContext(Dispatchers.IO) {
        val root = File(context.filesDir, "audio").canonicalFile
        val file = File(context.filesDir, asset.relativePath).canonicalFile
        if (!file.path.startsWith(root.path + File.separator)) return@withContext false
        if (file.exists() && !file.delete()) return@withContext false
        dao.deleteAsset(asset)
        true
    }

    suspend fun deleteBatch(assets: List<AudioAssetEntity>): Int = withContext(Dispatchers.IO) {
        val root = File(context.filesDir, "audio").canonicalFile
        val deletedIds = mutableListOf<String>()
        for (asset in assets) {
            val file = File(context.filesDir, asset.relativePath).canonicalFile
            if (file.path.startsWith(root.path + File.separator)) {
                runCatching { if (file.exists()) file.delete() }
                deletedIds += asset.id
            }
        }
        deletedIds.chunked(200).forEach { dao.deleteAssetsByIds(it) }
        deletedIds.size
    }

    private fun extractAutoTags(fileName: String): String {
        val base = fileName.substringBeforeLast('.', fileName).lowercase(Locale.ROOT)
        val tokens = base.split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && !it.all { c -> c.isDigit() } }
            .distinct()
            .take(6)
        val arr = JSONArray()
        tokens.forEach { arr.put(it) }
        return arr.toString()
    }

    private fun guessDefaultCategoryId(fileName: String, type: AudioType): String? {
        val lower = fileName.lowercase(Locale.ROOT)
        return if (type == AudioType.SFX) {
            when {
                "whoosh" in lower || "swoosh" in lower || "swish" in lower -> "default_sfx_whoosh"
                "riser" in lower || "swell" in lower || "reverse" in lower -> "default_sfx_risers"
                "impact" in lower || "boom" in lower || "hit" in lower || "slam" in lower || "sub" in lower -> "default_sfx_cinematic"
                "click" in lower || "pop" in lower || "type" in lower || "ui" in lower || "beep" in lower || "glitch" in lower -> "default_sfx_ui"
                "transition" in lower || "wipe" in lower -> "default_sfx_transitions"
                "ambience" in lower || "wind" in lower || "rain" in lower || "drone" in lower -> "default_sfx_ambience"
                else -> null
            }
        } else {
            when {
                "epic" in lower || "trailer" in lower -> "default_music_epic"
                "dark" in lower || "horror" in lower || "tension" in lower -> "default_music_dark"
                "suspense" in lower || "mystery" in lower -> "default_music_suspense"
                "emotional" in lower || "sad" in lower || "piano" in lower -> "default_music_emotional"
                "doc" in lower -> "default_music_documentary"
                "ambient" in lower -> "default_music_ambient"
                else -> "default_music_background"
            }
        }
    }

    private fun extractDurationMs(file: File): Long {
        val metadata = MediaMetadataRetriever()
        return try {
            metadata.setDataSource(file.absolutePath)
            metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { metadata.release() }
        }
    }

    private fun getDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
