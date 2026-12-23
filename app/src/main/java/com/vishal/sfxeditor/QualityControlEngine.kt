package com.vishal.sfxeditor

import java.util.Locale

data class QcIssue(
    val severity: String, // WARN | INFO
    val title: String,
    val detail: String
)

data class QcReport(
    val issues: List<QcIssue>,
    val abruptCuts: Int,
    val overlapPeaks: Int,
    val missingCues: Int,
    val maskingRisks: Int
) {
    val isClean: Boolean get() = issues.isEmpty()
    fun shortSummary(): String =
        if (isClean) "All QC checks passed (0 issues)"
        else "${issues.size} issues: $abruptCuts abrupt cuts, $overlapPeaks heavy overlaps, $missingCues missing, $maskingRisks masking"
}

/**
 * Preflight Quality Control Scanner, 1-Tap Cleanup Macro, and CSV Cue-Sheet Exporter.
 */
object QualityControlEngine {

    fun scan(project: SfxProject, assets: List<AssetSlot>, events: List<AudioEvent>): QcReport {
        val issues = mutableListOf<QcIssue>()
        val assetMap = assets.associateBy { it.id }
        val active = events.filterNot { it.muted }

        var abruptCuts = 0
        var missingCues = 0
        var maskingRisks = 0

        for (ev in active) {
            val slot = assetMap[ev.assetId]
            if (slot?.uri == null) {
                missingCues++
                continue
            }
            if (ev.volume >= 0.4f && (ev.fadeInMs < 8L || ev.fadeOutMs < 8L)) {
                abruptCuts++
            }
            val isMusic = slot.type.contains("music", true)
            if (isMusic && ev.volume > 0.55f && !project.musicDucking) {
                maskingRisks++
            }
        }

        // Check heavy stacking overlaps (>= 4 loud cues simultaneously)
        var overlapPeaks = 0
        for (ev in active) {
            val concurrent = active.count { other ->
                other.startMs <= ev.startMs && other.endMs > ev.startMs && other.volume >= 0.5f
            }
            if (concurrent >= 4) overlapPeaks++
        }

        if (abruptCuts > 0) {
            issues += QcIssue("WARN", "Abrupt cuts ($abruptCuts cues)", "Add >=15ms fades to avoid audible clicks/pops.")
        }
        if (overlapPeaks > 0) {
            issues += QcIssue("WARN", "Heavy SFX stacking ($overlapPeaks spots)", "4+ loud cues overlap — ensure Limiter is ON.")
        }
        if (maskingRisks > 0) {
            issues += QcIssue("WARN", "Music masking risk", "Music is loud with Ducking OFF; voiceover may be masked.")
        }
        if (missingCues > 0) {
            issues += QcIssue("INFO", "$missingCues missing SFX", "Will be skipped on export unless linked or Smart-Filled.")
        }

        return QcReport(issues, abruptCuts, overlapPeaks, missingCues, maskingRisks)
    }

    /**
     * 1-Tap Cleanup & QC Auto-Fix Macro:
     * - Adds smooth 15ms anti-click fade-in and 40ms fade-out on abrupt cuts
     * - Enables Voice-Aware Ducking, SFX Ducking, -14 LUFS & Soft Limiter
     * - Clamps excessive music volume to <= 0.45f so voice stays clear
     */
    fun autoFix(
        project: SfxProject,
        assets: List<AssetSlot>,
        events: List<AudioEvent>
    ): Pair<SfxProject, List<AudioEvent>> {
        val assetMap = assets.associateBy { it.id }
        val fixedEvents = events.map { ev ->
            val maxFade = (ev.durationMs / 3L).coerceAtLeast(1L)
            val fi = if (ev.fadeInMs < 15L) minOf(15L, maxFade) else ev.fadeInMs
            val fo = if (ev.fadeOutMs < 40L) minOf(40L, maxFade) else ev.fadeOutMs
            val isMusic = assetMap[ev.assetId]?.type?.contains("music", true) == true
            val vol = if (isMusic && ev.volume > 0.45f) 0.42f else ev.volume.coerceIn(0f, 1.4f)
            ev.copy(fadeInMs = fi, fadeOutMs = fo, volume = vol)
        }
        val fixedProject = project.copy(
            musicDucking = true,
            voiceAwareDucking = true,
            preventClipping = true,
            normalizeLufs = true
        )
        return fixedProject to fixedEvents
    }

    /** Generates a standard CSV Cue-Sheet for external editors (Premiere/Resolve/Clients) */
    fun exportCsvCueSheet(project: SfxProject, assets: List<AssetSlot>, events: List<AudioEvent>): String {
        val assetMap = assets.associateBy { it.id }
        val sb = StringBuilder()
        sb.appendLine("EventID,Filename,Type,StartMs,EndMs,DurationMs,Layer,Volume,Pan,Pitch,Reverse,FadeInMs,FadeOutMs,Status,VisualAction")
        for (ev in events) {
            val slot = assetMap[ev.assetId]
            val name = (slot?.filename ?: ev.assetId).replace(",", " ")
            val type = slot?.type ?: "sfx"
            val st = when {
                ev.muted -> "MUTED"
                slot?.uri != null -> "LINKED"
                else -> "MISSING"
            }
            val act = ev.visualAction.replace(",", " ").replace("\n", " ")
            sb.appendLine(
                String.format(
                    Locale.US,
                    "%s,%s,%s,%d,%d,%d,%d,%.2f,%.2f,%.2f,%b,%d,%d,%s,%s",
                    ev.id, name, type, ev.startMs, ev.endMs, ev.durationMs, ev.layer,
                    ev.volume, ev.pan, ev.pitch, ev.reverse, ev.fadeInMs, ev.fadeOutMs, st, act
                )
            )
        }
        return sb.toString()
    }
}
