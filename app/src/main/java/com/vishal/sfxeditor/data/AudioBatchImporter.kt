package com.vishal.sfxeditor.data

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

data class AudioBatchProgress(
    val total: Int,
    val completed: Int,
    val successful: Int,
    val duplicates: Int,
    val failed: Int,
    val currentFile: String? = null
) {
    val percentage: Int
        get() = if (total == 0) 100 else (completed * 100 / total).coerceIn(0, 100)
}

data class AudioBatchResult(
    val successful: List<AudioAssetEntity>,
    val duplicates: Int,
    val failures: List<Pair<Uri, String>>
)

/**
 * High-speed, lag-free batch audio importer:
 * - Loads existing SHA-256 hashes once (avoids N DB queries)
 * - Runs up to 3 parallel IO workers (fast without saturating memory/disk)
 * - Flushes Room DB inserts in chunks of 20 (eliminates Compose recomposition storms)
 * - Throttles UI progress updates to ~120ms intervals
 */
class AudioBatchImporter(
    private val repository: AudioLibraryRepository
) {

    suspend fun importFiles(
        uris: List<Uri>,
        type: AudioType,
        categoryId: String? = null,
        onProgress: (AudioBatchProgress) -> Unit = {}
    ): AudioBatchResult = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) {
            return@withContext AudioBatchResult(emptyList(), 0, emptyList())
        }

        val knownHashes = repository.loadExistingHashes()
        val successful = mutableListOf<AudioAssetEntity>()
        val pendingDbBatch = mutableListOf<AudioAssetEntity>()
        val failures = mutableListOf<Pair<Uri, String>>()
        var duplicateCount = 0
        var completed = 0
        var lastProgressEmitMs = 0L

        val stateMutex = Mutex()
        val semaphore = Semaphore(permits = 3)
        val batchChunkSize = 20

        withContext(Dispatchers.Main) {
            onProgress(
                AudioBatchProgress(
                    total = uris.size,
                    completed = 0,
                    successful = 0,
                    duplicates = 0,
                    failed = 0
                )
            )
        }

        coroutineScope {
            uris.map { uri ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val result = repository.prepareAudioForBatch(
                            uri = uri,
                            type = type,
                            categoryId = categoryId,
                            knownHashes = knownHashes
                        )

                        var toFlush: List<AudioAssetEntity>? = null
                        var progressSnapshot: AudioBatchProgress? = null

                        stateMutex.withLock {
                            when (result) {
                                is AudioImportResult.Success -> {
                                    successful.add(result.asset)
                                    pendingDbBatch.add(result.asset)
                                    if (pendingDbBatch.size >= batchChunkSize) {
                                        toFlush = pendingDbBatch.toList()
                                        pendingDbBatch.clear()
                                    }
                                }
                                is AudioImportResult.Duplicate -> duplicateCount++
                                is AudioImportResult.Failure -> failures.add(uri to result.reason)
                            }
                            completed++

                            val now = System.currentTimeMillis()
                            if (now - lastProgressEmitMs >= 120L || completed == uris.size) {
                                lastProgressEmitMs = now
                                progressSnapshot = AudioBatchProgress(
                                    total = uris.size,
                                    completed = completed,
                                    successful = successful.size,
                                    duplicates = duplicateCount,
                                    failed = failures.size,
                                    currentFile = uri.lastPathSegment
                                )
                            }
                        }

                        if (toFlush != null) {
                            repository.insertBatch(toFlush!!)
                        }

                        if (progressSnapshot != null) {
                            withContext(Dispatchers.Main) {
                                onProgress(progressSnapshot!!)
                            }
                        }
                    }
                }
            }.awaitAll()
        }

        // Flush any remaining items
        if (pendingDbBatch.isNotEmpty()) {
            repository.insertBatch(pendingDbBatch.toList())
            pendingDbBatch.clear()
        }

        AudioBatchResult(
            successful = successful,
            duplicates = duplicateCount,
            failures = failures
        )
    }
}
