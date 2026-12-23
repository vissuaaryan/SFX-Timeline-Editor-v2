package com.vishal.sfxeditor

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Offline, low-memory, crash-proof PCM audio mixer.
 *
 * Why this eliminates Media3 export crashes & OOM "auto-back":
 * Instead of passing 30-60 simultaneous EditedMediaItemSequences to Media3 Transformer
 * (which exhausts Android MediaCodec instances and RAM), this mixer:
 * 1. Decodes each UNIQUE audio asset once to 48 kHz Stereo 16-bit PCM on disk cache.
 * 2. Streams the entire timeline in 1-second float chunks (~384 KB RAM constant).
 * 3. Applies exact ms timing, volume, smooth fade-in/out, constant-power stereo pan,
 *    real smart music ducking, master volume, master fade-out, and soft-knee limiting.
 * 4. Outputs ONE clean 48 kHz Stereo WAV track so Media3 only ever mixes Video + 1 Audio!
 */
class OfflineAudioMixer(private val context: Context) {

    companion object {
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
        const val BYTES_PER_FRAME = CHANNELS * 2 // 16-bit stereo = 4 bytes/frame
        private const val CHUNK_FRAMES = SAMPLE_RATE // 1 second per streaming chunk
        private const val DUCK_GAIN = 0.35f
        private const val DUCK_ATTACK_MS = 120L
        private const val DUCK_RELEASE_MS = 250L
    }

    data class MixResult(
        val wavFile: File?,
        val mixedEvents: Int,
        val skippedEvents: Int,
        val warnings: List<String>
    )

    private data class DecodedPcmAsset(
        val pcmFile: File,
        val totalFrames: Long
    )

    private data class PlayableEvent(
        val event: AudioEvent,
        val asset: AssetSlot,
        val decoded: DecodedPcmAsset,
        val isMusic: Boolean
    )

    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    fun mixProjectToWav(
        project: SfxProject,
        onProgress: (Int) -> Unit
    ): MixResult {
        cancelled = false
        val tempPcmFiles = mutableListOf<File>()
        val warnings = mutableListOf<String>()

        try {
            val assetMap = project.assets.associateBy { it.id }
            val activeEvents = project.events.filter { !it.muted }

            val eventsWithUri = mutableListOf<Pair<AudioEvent, AssetSlot>>()
            var skippedMissing = 0

            for (ev in activeEvents) {
                val slot = assetMap[ev.assetId]
                if (slot == null || slot.uri == null) {
                    skippedMissing++
                } else {
                    eventsWithUri += ev to slot
                }
            }

            if (eventsWithUri.isEmpty()) {
                onProgress(100)
                return MixResult(
                    wavFile = null,
                    mixedEvents = 0,
                    skippedEvents = skippedMissing,
                    warnings = warnings
                )
            }

            // Step 1: Decode each unique asset once to 48kHz stereo 16-bit PCM file (0% -> 45%)
            val uniqueSlots = eventsWithUri.map { it.second }.distinctBy { it.id }
            val decodedMap = mutableMapOf<String, DecodedPcmAsset>()

            uniqueSlots.forEachIndexed { idx, slot ->
                if (cancelled) throw InterruptedException("Export cancelled")
                val uri = slot.uri ?: return@forEachIndexed
                val pcmFile = File(
                    context.cacheDir,
                    "sfx_dec_${slot.id.hashCode()}_${System.nanoTime()}.pcm"
                )
                tempPcmFiles += pcmFile
                val frames = decodeUriTo48kStereoPcm(uri, pcmFile)
                if (frames > 0L) {
                    decodedMap[slot.id] = DecodedPcmAsset(pcmFile, frames)
                } else {
                    pcmFile.delete()
                    warnings += "Skipped unreadable audio: ${slot.filename}"
                }
                val pct = ((idx + 1) * 45) / uniqueSlots.size.coerceAtLeast(1)
                onProgress(pct.coerceIn(1, 45))
            }

            val playable = mutableListOf<PlayableEvent>()
            for ((ev, slot) in eventsWithUri) {
                val dec = decodedMap[slot.id]
                if (dec == null) {
                    skippedMissing++
                } else {
                    playable += PlayableEvent(
                        event = ev,
                        asset = slot,
                        decoded = dec,
                        isMusic = slot.type.contains("music", ignoreCase = true)
                    )
                }
            }

            if (playable.isEmpty()) {
                onProgress(100)
                return MixResult(
                    wavFile = null,
                    mixedEvents = 0,
                    skippedEvents = skippedMissing,
                    warnings = warnings
                )
            }

            // Build ducking intervals from high-priority or duckingEnabled SFX events
            val duckingWindows: List<Pair<Long, Long>> = if (project.musicDucking) {
                playable.filter {
                    !it.isMusic && (it.event.duckingEnabled || it.event.priority.equals("high", true))
                }.map {
                    val startFrame = msToFrames(it.event.startMs)
                    val endFrame = msToFrames(it.event.endMs)
                    startFrame to endFrame
                }
            } else {
                emptyList()
            }

            // Step 2: Stream-mix all playable events in 1-second float chunks (45% -> 100%)
            val totalProjectFrames = msToFrames(project.durationMs).coerceAtLeast(1L)
            val outputWav = File(
                context.cacheDir,
                "sfx_master_mix_${System.currentTimeMillis()}.wav"
            )
            val dataBytesLong = totalProjectFrames * BYTES_PER_FRAME
            require(dataBytesLong <= Int.MAX_VALUE - 44L) {
                "Video duration is too long for WAV master mix"
            }

            val floatMix = FloatArray(CHUNK_FRAMES * CHANNELS)
            val outBytes = ByteArray(CHUNK_FRAMES * BYTES_PER_FRAME)
            val readBuf = ByteArray(CHUNK_FRAMES * BYTES_PER_FRAME)

            val masterVol = project.masterVolume.coerceIn(0f, 1.5f)
            val masterFadeFrames = msToFrames(project.masterFadeOutMs).coerceIn(0L, totalProjectFrames)
            val masterFadeStartFrame = totalProjectFrames - masterFadeFrames
            val duckAttackFrames = msToFrames(DUCK_ATTACK_MS).coerceAtLeast(1L)
            val duckReleaseFrames = msToFrames(DUCK_RELEASE_MS).coerceAtLeast(1L)

            // Open RandomAccessFile handles once per unique decoded asset
            val rafMap = decodedMap.mapValues { (_, dec) -> RandomAccessFile(dec.pcmFile, "r") }

            try {
                BufferedOutputStream(FileOutputStream(outputWav), 64 * 1024).use { wavOut ->
                    writeWavHeader(wavOut, dataBytesLong.toInt())

                    var chunkStart = 0L
                    while (chunkStart < totalProjectFrames) {
                        if (cancelled) {
                            outputWav.delete()
                            throw InterruptedException("Export cancelled")
                        }

                        val framesInChunk = minOf(CHUNK_FRAMES.toLong(), totalProjectFrames - chunkStart).toInt()
                        val chunkEnd = chunkStart + framesInChunk
                        floatMix.fill(0f, 0, framesInChunk * CHANNELS)

                        for (item in playable) {
                            val ev = item.event
                            val evStart = msToFrames(ev.startMs)
                            val evEnd = msToFrames(ev.endMs).coerceAtMost(totalProjectFrames)
                            if (evEnd <= chunkStart || evStart >= chunkEnd) continue

                            val overlapStart = maxOf(chunkStart, evStart)
                            val overlapEnd = minOf(chunkEnd, evEnd)
                            val overlapFrames = (overlapEnd - overlapStart).toInt()
                            if (overlapFrames <= 0) continue

                            val evTotalFrames = (evEnd - evStart).coerceAtLeast(1L)
                            val fadeInFrames = msToFrames(ev.fadeInMs).coerceAtMost(evTotalFrames)
                            val fadeOutFrames = msToFrames(ev.fadeOutMs).coerceAtMost(evTotalFrames)
                            val fadeOutStart = evTotalFrames - fadeOutFrames

                            // Constant-power stereo balance
                            val pan = ev.pan.coerceIn(-1f, 1f)
                            val leftPan = if (pan > 0f) cos(pan * PI.toFloat() / 2f) else 1f
                            val rightPan = if (pan < 0f) cos(-pan * PI.toFloat() / 2f) else 1f

                            val raf = rafMap[item.asset.id] ?: continue
                            val assetFrames = item.decoded.totalFrames
                            if (assetFrames <= 0L) continue

                            var framesDone = 0
                            while (framesDone < overlapFrames) {
                                val timelineFrame = overlapStart + framesDone
                                val evOffset = timelineFrame - evStart

                                val srcFrame = if (item.isMusic) {
                                    evOffset % assetFrames
                                } else {
                                    if (evOffset >= assetFrames) break
                                    evOffset
                                }

                                val maxReadable = (assetFrames - srcFrame).coerceAtMost((overlapFrames - framesDone).toLong()).toInt()
                                if (maxReadable <= 0) break

                                val bytesToRead = maxReadable * BYTES_PER_FRAME
                                raf.seek(srcFrame * BYTES_PER_FRAME)
                                val bytesRead = readFullyOrEof(raf, readBuf, bytesToRead)
                                val framesRead = bytesRead / BYTES_PER_FRAME
                                if (framesRead <= 0) break

                                for (f in 0 until framesRead) {
                                    val absFrame = timelineFrame + f
                                    val localEvFrame = absFrame - evStart
                                    val chunkIdx = ((absFrame - chunkStart).toInt()) * CHANNELS

                                    // Envelope (fade in / fade out)
                                    var env = ev.volume.coerceIn(0f, 1.5f)
                                    if (fadeInFrames > 0L && localEvFrame < fadeInFrames) {
                                        env *= (localEvFrame.toFloat() / fadeInFrames.toFloat())
                                    }
                                    if (fadeOutFrames > 0L && localEvFrame > fadeOutStart) {
                                        val rem = (evTotalFrames - localEvFrame).coerceAtLeast(0L)
                                        env *= (rem.toFloat() / fadeOutFrames.toFloat())
                                    }

                                    // Smart Music Ducking
                                    if (item.isMusic && duckingWindows.isNotEmpty()) {
                                        env *= computeDuckGain(
                                            absFrame,
                                            duckingWindows,
                                            duckAttackFrames,
                                            duckReleaseFrames
                                        )
                                    }

                                    val byteOff = f * 4
                                    val sL = ((readBuf[byteOff + 1].toInt() shl 8) or (readBuf[byteOff].toInt() and 0xFF)).toShort()
                                    val sR = ((readBuf[byteOff + 3].toInt() shl 8) or (readBuf[byteOff + 2].toInt() and 0xFF)).toShort()

                                    floatMix[chunkIdx] += (sL / 32768f) * env * leftPan
                                    floatMix[chunkIdx + 1] += (sR / 32768f) * env * rightPan
                                }

                                framesDone += framesRead
                            }
                        }

                        // Apply master volume, master fade-out, soft limiter, and convert to 16-bit PCM
                        for (f in 0 until framesInChunk) {
                            val absFrame = chunkStart + f
                            var mGain = masterVol
                            if (masterFadeFrames > 0L && absFrame > masterFadeStartFrame) {
                                val rem = (totalProjectFrames - absFrame).coerceAtLeast(0L)
                                mGain *= (rem.toFloat() / masterFadeFrames.toFloat())
                            }

                            val idx = f * 2
                            var l = floatMix[idx] * mGain
                            var r = floatMix[idx + 1] * mGain

                            if (project.preventClipping) {
                                l = softLimit(l)
                                r = softLimit(r)
                            } else {
                                l = l.coerceIn(-1f, 1f)
                                r = r.coerceIn(-1f, 1f)
                            }

                            val pcmL = (l * 32767f).toInt().coerceIn(-32768, 32767)
                            val pcmR = (r * 32767f).toInt().coerceIn(-32768, 32767)

                            val bOff = f * 4
                            outBytes[bOff] = (pcmL and 0xFF).toByte()
                            outBytes[bOff + 1] = ((pcmL shr 8) and 0xFF).toByte()
                            outBytes[bOff + 2] = (pcmR and 0xFF).toByte()
                            outBytes[bOff + 3] = ((pcmR shr 8) and 0xFF).toByte()
                        }

                        wavOut.write(outBytes, 0, framesInChunk * BYTES_PER_FRAME)
                        chunkStart = chunkEnd

                        val mixPct = 45 + ((chunkStart * 55L) / totalProjectFrames).toInt()
                        onProgress(mixPct.coerceIn(45, 100))
                    }
                    wavOut.flush()
                }
            } finally {
                rafMap.values.forEach { runCatching { it.close() } }
            }

            return MixResult(
                wavFile = outputWav,
                mixedEvents = playable.size,
                skippedEvents = skippedMissing,
                warnings = warnings
            )
        } finally {
            tempPcmFiles.forEach { runCatching { it.delete() } }
        }
    }

    private fun computeDuckGain(
        frame: Long,
        windows: List<Pair<Long, Long>>,
        attackFrames: Long,
        releaseFrames: Long
    ): Float {
        var minGain = 1.0f
        for ((start, end) in windows) {
            if (frame < start - attackFrames || frame > end + releaseFrames) continue
            val g = when {
                frame in start..end -> DUCK_GAIN
                frame < start -> {
                    val t = (start - frame).toFloat() / attackFrames.toFloat()
                    DUCK_GAIN + (1f - DUCK_GAIN) * t
                }
                else -> {
                    val t = (frame - end).toFloat() / releaseFrames.toFloat()
                    DUCK_GAIN + (1f - DUCK_GAIN) * t
                }
            }
            if (g < minGain) minGain = g
        }
        return minGain
    }

    private fun softLimit(sample: Float): Float {
        val absVal = kotlin.math.abs(sample)
        if (absVal <= 0.88f) return sample
        val sign = if (sample >= 0f) 1f else -1f
        val excess = (absVal - 0.88f) / 0.12f
        return sign * (0.88f + 0.115f * tanh(excess.toDouble()).toFloat())
    }

    private fun readFullyOrEof(raf: RandomAccessFile, buf: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val r = raf.read(buf, total, length - total)
            if (r <= 0) break
            total += r
        }
        return total
    }

    /**
     * Decodes any Android-supported audio URI (WAV, MP3, M4A, AAC, OGG, FLAC)
     * to raw 48,000 Hz, 2-channel, 16-bit little-endian PCM on disk.
     */
    private fun decodeUriTo48kStereoPcm(uri: Uri, outFile: File): Long {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var totalOutFrames = 0L

        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || trackFormat == null) return 0L

            extractor.selectTrack(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return 0L
            var srcSampleRate = trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcChannels = trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var srcFracPos = 0.0
            var prevL = 0f
            var prevR = 0f
            var hasPrev = false

            BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { out ->
                val writeScratch = ByteArray(16 * 1024)
                var scratchPos = 0

                fun flushScratch() {
                    if (scratchPos > 0) {
                        out.write(writeScratch, 0, scratchPos)
                        scratchPos = 0
                    }
                }

                fun emitFrame(l: Short, r: Short) {
                    if (scratchPos + 4 > writeScratch.size) flushScratch()
                    val li = l.toInt()
                    val ri = r.toInt()
                    writeScratch[scratchPos++] = (li and 0xFF).toByte()
                    writeScratch[scratchPos++] = ((li shr 8) and 0xFF).toByte()
                    writeScratch[scratchPos++] = (ri and 0xFF).toByte()
                    writeScratch[scratchPos++] = ((ri shr 8) and 0xFF).toByte()
                    totalOutFrames++
                }

                while (!outputDone) {
                    if (cancelled) throw InterruptedException("Export cancelled")

                    if (!inputDone) {
                        val inIndex = codec.dequeueInputBuffer(10_000L)
                        if (inIndex >= 0) {
                            val inBuf = codec.getInputBuffer(inIndex)
                            if (inBuf != null) {
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    codec.queueInputBuffer(
                                        inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    inputDone = true
                                } else {
                                    codec.queueInputBuffer(
                                        inIndex, 0, sampleSize, extractor.sampleTime, 0
                                    )
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFmt = codec.outputFormat
                            if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                srcSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                srcChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        outIndex >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIndex)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                val totalShorts = shortBuf.remaining()
                                val ch = srcChannels.coerceAtLeast(1)
                                val srcFrames = totalShorts / ch

                                if (srcFrames > 0) {
                                    if (srcSampleRate == SAMPLE_RATE) {
                                        for (f in 0 until srcFrames) {
                                            val base = f * ch
                                            val sL = shortBuf.get(base)
                                            val sR = if (ch >= 2) shortBuf.get(base + 1) else sL
                                            emitFrame(sL, sR)
                                        }
                                    } else {
                                        val step = srcSampleRate.toDouble() / SAMPLE_RATE.toDouble()
                                        while (srcFracPos < srcFrames) {
                                            val idx0 = srcFracPos.toInt()
                                            val frac = (srcFracPos - idx0).toFloat()

                                            val l0: Float
                                            val r0: Float
                                            if (idx0 == 0 && hasPrev && srcFracPos < 0.0) {
                                                l0 = prevL
                                                r0 = prevR
                                            } else {
                                                val b0 = idx0.coerceIn(0, srcFrames - 1) * ch
                                                l0 = shortBuf.get(b0).toFloat()
                                                r0 = if (ch >= 2) shortBuf.get(b0 + 1).toFloat() else l0
                                            }

                                            val idx1 = (idx0 + 1).coerceAtMost(srcFrames - 1)
                                            val b1 = idx1 * ch
                                            val l1 = shortBuf.get(b1).toFloat()
                                            val r1 = if (ch >= 2) shortBuf.get(b1 + 1).toFloat() else l1

                                            val outL = (l0 + (l1 - l0) * frac).toInt().coerceIn(-32768, 32767).toShort()
                                            val outR = (r0 + (r1 - r0) * frac).toInt().coerceIn(-32768, 32767).toShort()
                                            emitFrame(outL, outR)
                                            srcFracPos += step
                                        }
                                        val lastBase = (srcFrames - 1) * ch
                                        prevL = shortBuf.get(lastBase).toFloat()
                                        prevR = if (ch >= 2) shortBuf.get(lastBase + 1).toFloat() else prevL
                                        hasPrev = true
                                        srcFracPos -= srcFrames
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
                flushScratch()
            }
            return totalOutFrames
        } catch (_: Exception) {
            return 0L
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun msToFrames(ms: Long): Long = (ms.coerceAtLeast(0L) * SAMPLE_RATE) / 1_000L

    private fun writeWavHeader(out: BufferedOutputStream, dataBytes: Int) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataBytes)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(CHANNELS.toShort())
        header.putInt(SAMPLE_RATE)
        header.putInt(SAMPLE_RATE * BYTES_PER_FRAME)
        header.putShort(BYTES_PER_FRAME.toShort())
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataBytes)
        out.write(header.array())
    }
}
