package com.example.waypoint.core.database.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProposedSetResolverTest {
    private fun installed() = RuntimeFileSlot.entries.associateWith { File("installed-${it.name}") }
    private fun candidate(slot: RuntimeFileSlot, source: CandidateSource = CandidateSource.PENDING, bytes: Long = 1_689_249_321L): PendingCandidate {
        val file = kotlin.io.path.createTempFile("waypoint-${slot.name}", ".candidate").toFile().also { it.deleteOnExit() }
        return PendingCandidate(slot, file.absolutePath, bytes, "hash", source, "test")
    }

    @Test fun manifestAloneUsesInstalledOldPmtilesAndIsExplicit() {
        val result = ProposedSetResolver.resolve(installed(), mapOf(RuntimeFileSlot.MANIFEST to candidate(RuntimeFileSlot.MANIFEST)))
        assertEquals(CandidateSource.INSTALLED, result.pmtiles.source)
        assertEquals(CandidateSource.PENDING, result.manifest.source)
    }

    @Test fun pmtilesAloneStaysPending() {
        val result = ProposedSetResolver.resolve(installed(), mapOf(RuntimeFileSlot.PMTILES to candidate(RuntimeFileSlot.PMTILES)))
        assertEquals(CandidateSource.PENDING, result.pmtiles.source)
        assertEquals(CandidateSource.INSTALLED, result.manifest.source)
    }

    @Test fun bothPendingUsesInstalledSqlite() {
        val result = ProposedSetResolver.resolve(installed(), mapOf(RuntimeFileSlot.PMTILES to candidate(RuntimeFileSlot.PMTILES), RuntimeFileSlot.MANIFEST to candidate(RuntimeFileSlot.MANIFEST)))
        assertEquals(CandidateSource.PENDING, result.pmtiles.source)
        assertEquals(CandidateSource.PENDING, result.manifest.source)
        assertEquals(CandidateSource.INSTALLED, result.sqlite.source)
    }

    @Test fun selectionOrderDoesNotChangeResolvedSlots() {
        val first = ProposedSetResolver.resolve(installed(), mapOf(RuntimeFileSlot.PMTILES to candidate(RuntimeFileSlot.PMTILES), RuntimeFileSlot.MANIFEST to candidate(RuntimeFileSlot.MANIFEST)))
        val second = ProposedSetResolver.resolve(installed(), mapOf(RuntimeFileSlot.MANIFEST to candidate(RuntimeFileSlot.MANIFEST), RuntimeFileSlot.PMTILES to candidate(RuntimeFileSlot.PMTILES)))
        assertEquals(first.pmtiles.source, second.pmtiles.source); assertEquals(first.manifest.source, second.manifest.source)
    }

    @Test fun copyInProgressWaitsRatherThanUsingInstalledArchive() {
        val result = ProposedSetResolver.resolve(installed(), mapOf(RuntimeFileSlot.PMTILES to candidate(RuntimeFileSlot.PMTILES, CandidateSource.COPY_IN_PROGRESS), RuntimeFileSlot.MANIFEST to candidate(RuntimeFileSlot.MANIFEST)))
        assertTrue(result.waiting); assertEquals(CandidateSource.COPY_IN_PROGRESS, result.pmtiles.source)
    }

    @Test fun missingCandidateIsInvalidAndLargeByteCountRemainsLong() {
        val missing = PendingCandidate(RuntimeFileSlot.PMTILES, "missing-candidate", 5_132_892_422L, "hash", CandidateSource.PENDING, "test")
        val result = ProposedSetResolver.resolve(installed(), mapOf(RuntimeFileSlot.PMTILES to missing))
        assertEquals(CandidateSource.INVALID, result.pmtiles.source)
        assertFalse(result.waiting)
        assertEquals(5_132_892_422L, missing.bytes)
    }
}
