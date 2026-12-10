package io.komust.engine.sweep

import io.komust.engine.coverage.CoveragePassResult
import io.komust.engine.coverage.TestId
import io.komust.engine.sweep.forked.ForkedMutantSweep
import kotlin.time.Duration

/**
 * **Test selection** for one mutant (ADR-0004 §2, ADR-0003 §Per-mutant test
 * execution) — the pieces the sequential ([MutantSweep]) and forked
 * ([ForkedMutantSweep]) sweeps must agree on exactly:
 *
 *  1. use pinned tests when supplied, otherwise look up the covering tests by
 *     `(binary class name, source line)`. An empty set is `NO_COVERAGE`;
 *  2. the set is ordered **fastest-first** by the coverage pass's per-test
 *     timing, with the test id as a tie-break so a covering set with equal or
 *     missing timings still has one deterministic order (a test with no recorded
 *     time sorts last).
 */
internal object CoveringTestSelection {

    /**
     * [tests] ordered fastest-first with a stable `uniqueId` tie-break. A test
     * the coverage pass has no recorded time for sorts last.
     */
    private fun orderFastestFirst(coveragePass: CoveragePassResult, tests: Collection<TestId>): List<TestId> =
        tests.sortedWith(
            compareBy({ coveragePass.timing(it) ?: Duration.INFINITE }, TestId::uniqueId),
        )

    /**
     * The selected tests for [mutant], ordered fastest-first. Empty when there
     * is no override and no test covers the mutant's `(class, line)`.
     */
    fun select(coveragePass: CoveragePassResult, mutant: Mutant, pinned: Set<TestId>?): List<TestId> =
        orderFastestFirst(coveragePass, pinned ?: coveragePass.index.testsCovering(mutant.coverageKey))
}
