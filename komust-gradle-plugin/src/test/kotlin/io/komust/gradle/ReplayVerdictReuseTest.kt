package io.komust.gradle

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ReplayVerdictReuseTest {
    @Test
    fun `verified matching input reuses the immutable originating observation`(@TempDir folder: Path) {
        val cache = ReplayVerdictReuse(folder)
        val actual = ReplayVerdict(ReplayStatus.KILLED, "helper boundary", taskPath = ":test", eventId = "CacheTest")
        val evidence = buildJsonObject { put("actualTestCount", 1) }
        val edit = "a".repeat(64)
        val weakProof = "b".repeat(64)
        val helperProof = "c".repeat(64)

        assertNull(cache.lookup(edit, weakProof))
        cache.record(edit, helperProof, actual, evidence, complete = true)
        val hit = checkNotNull(cache.lookup(edit, helperProof))
        assertEquals(actual, hit.verdict)
        assertEquals(evidence, hit.evidence)
        assertNull(cache.lookup(edit, weakProof))
        assertNull(cache.lookup(edit, null))
    }

    @Test
    fun `a later incomplete or timed out result clears the reusable index`(@TempDir folder: Path) {
        val cache = ReplayVerdictReuse(folder)
        val actual = ReplayVerdict(ReplayStatus.SURVIVED, "reached with a complete suite")
        val evidence = buildJsonObject { put("actualTestCount", 1) }
        val edit = "d".repeat(64)
        val proof = "e".repeat(64)
        cache.record(edit, proof, actual, evidence, complete = true)
        checkNotNull(cache.lookup(edit, proof))

        cache.record(edit, proof, actual, evidence, complete = false)
        assertNull(cache.lookup(edit, proof))

        val timeoutAfterKill = ReplayVerdict(
            ReplayStatus.KILLED, "boundary", cutoff = "test worker timed out", taskPath = ":test", eventId = "CacheTest",
        )
        cache.record(edit, proof, timeoutAfterKill, evidence, complete = true)
        assertNull(cache.lookup(edit, proof))
    }
}
