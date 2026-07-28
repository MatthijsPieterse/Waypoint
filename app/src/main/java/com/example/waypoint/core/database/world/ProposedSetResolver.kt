package com.example.waypoint.core.database.world

import java.io.File

/**
 * Pure proposed-set policy.  Each slot is resolved independently; a manifest selection can
 * therefore never replace a validated PMTiles candidate with the installed archive.
 */
data class ProposedFile(val slot: RuntimeFileSlot, val file: File, val source: CandidateSource)
data class ResolvedProposedSet(val sqlite: ProposedFile, val pmtiles: ProposedFile, val manifest: ProposedFile) {
    val waiting: Boolean get() = listOf(sqlite, pmtiles, manifest).any { it.source == CandidateSource.COPY_IN_PROGRESS }
}

object ProposedSetResolver {
    fun resolve(installed: Map<RuntimeFileSlot, File>, pending: Map<RuntimeFileSlot, PendingCandidate>): ResolvedProposedSet = ResolvedProposedSet(
        component(RuntimeFileSlot.SQLITE, installed.getValue(RuntimeFileSlot.SQLITE), pending[RuntimeFileSlot.SQLITE]),
        component(RuntimeFileSlot.PMTILES, installed.getValue(RuntimeFileSlot.PMTILES), pending[RuntimeFileSlot.PMTILES]),
        component(RuntimeFileSlot.MANIFEST, installed.getValue(RuntimeFileSlot.MANIFEST), pending[RuntimeFileSlot.MANIFEST]),
    )

    private fun component(slot: RuntimeFileSlot, installed: File, candidate: PendingCandidate?): ProposedFile = when {
        candidate?.source == CandidateSource.COPY_IN_PROGRESS -> ProposedFile(slot, File(candidate.path), CandidateSource.COPY_IN_PROGRESS)
        candidate?.source == CandidateSource.PENDING && File(candidate.path).isFile -> ProposedFile(slot, File(candidate.path), CandidateSource.PENDING)
        candidate?.source == CandidateSource.PENDING -> ProposedFile(slot, installed, CandidateSource.INVALID)
        candidate?.source == CandidateSource.INVALID -> ProposedFile(slot, installed, CandidateSource.INVALID)
        else -> ProposedFile(slot, installed, CandidateSource.INSTALLED)
    }
}
