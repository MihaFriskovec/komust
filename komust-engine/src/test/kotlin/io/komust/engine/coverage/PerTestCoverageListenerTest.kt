package io.komust.engine.coverage

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.ClassOrderer
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory

/**
 * Drives the listener through a real (tiny) JUnit Platform run with a fake
 * agent, to pin the one-record-per-leaf-test contract, the distinct per-test
 * slices, `@BeforeAll` setup inheritance, and the outcome mapping the fixture
 * end-to-end test does not separately exercise (notably ABORTED).
 */
class PerTestCoverageListenerTest {

    /** Tags each capture and records which fixture code ran in that window. */
    private class FakeAgent : CoverageAgent {
        private var captures = 0

        override fun captureAndReset(): ByteArray {
            val marks = coverageMarks.get()
            return (listOf("snap-${++captures}") + marks).joinToString("\n").toByteArray().also { marks.clear() }
        }
    }

    private fun run(vararg classes: Class<*>): PerTestCoverageListener {
        val listener = PerTestCoverageListener(FakeAgent())
        val request = LauncherDiscoveryRequestBuilder.request()
            .selectors(classes.map { selectClass(it) })
            .configurationParameter("junit.jupiter.execution.parallel.enabled", "false")
            .configurationParameter("junit.jupiter.testclass.order.default", ClassOrderer.OrderAnnotation::class.java.name)
            .build()
        coverageMarks.set(mutableListOf())
        try {
            LauncherFactory.create().execute(request, listener)
        } finally {
            coverageMarks.remove()
        }
        return listener
    }

    @Test
    fun `one record per leaf test, each with a distinct own-slice`() {
        val listener = run(PassingCases::class.java)

        val chunks = listener.perTestCoverageChunks()
        assertEquals(2, chunks.size)
        chunks.values.forEach { assertTrue(it.isNotEmpty()) }

        // The first chunk of each test is that test's own slice — distinct.
        val ownSlices = chunks.values.map { String(it.first()) }.toSet()
        assertEquals(2, ownSlices.size)
    }

    @Test
    fun `records timing and maps outcomes including failure and abort`() {
        val listener = run(MixedOutcomeCases::class.java)

        val byName = listener.executions().associateBy { it.displayName.substringBefore("(") }
        assertEquals(TestOutcome.PASSED, byName["passes"]!!.outcome)
        assertEquals(TestOutcome.FAILED, byName["fails"]!!.outcome)
        assertEquals(TestOutcome.ABORTED, byName["aborts"]!!.outcome)
        listener.executions().forEach { assertTrue(it.duration.inWholeNanoseconds >= 0) }
    }

    @Test
    fun `nested parameterized tests inherit setup without leaking teardown or accumulating slices`() {
        val listener = run(SetupInheritingCases::class.java, UnrelatedCases::class.java)

        val chunks = listener.perTestCoverageChunks()
        val nested = chunks.filterKeys { it.uniqueId.contains("test-template-invocation") }.values.toList()
        assertEquals(4, nested.size)
        for ((index, slices) in nested.withIndex()) {
            val marks = slices.flatMap { it.decodeToString().lines() }
            assertTrue(marks.containsAll(listOf("outer setup", "nested setup", "test setup", "test teardown")))
            assertEquals(listOf("case ${index + 1}"), marks.filter { it.startsWith("case ") })
            assertTrue(slices.size <= nested.first().size + 1, "coverage chunks grew on case ${index + 1}")
        }
        val unrelated = chunks.entries.last()
        assertTrue(unrelated.key.uniqueId.contains("unrelated"))
        val unrelatedMarks = unrelated.value.flatMap { it.decodeToString().lines() }
        assertTrue("unrelated" in unrelatedMarks)
        assertFalse(unrelatedMarks.any { it.startsWith("outer ") || it.startsWith("nested ") })
    }
}

// --- fixtures ---
// Tagged `coverage-fixture` and excluded from this module's own test run
// (build.gradle.kts); the tests above discover them explicitly by class.

private val coverageMarks = ThreadLocal<MutableList<String>>()

private fun markCoverage(mark: String) {
    coverageMarks.get().add(mark)
}

@org.junit.jupiter.api.Tag("coverage-fixture")
class PassingCases {
    @Test fun one() = Unit
    @Test fun two() = Unit
}

@org.junit.jupiter.api.Tag("coverage-fixture")
class MixedOutcomeCases {
    @Test fun passes() = Unit

    @Test fun fails() {
        throw AssertionError("boom")
    }

    @Test fun aborts() {
        org.junit.jupiter.api.Assumptions.assumeTrue(false)
    }
}

@org.junit.jupiter.api.Tag("coverage-fixture")
@Order(1)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SetupInheritingCases {
    @BeforeAll fun outerSetup() = markCoverage("outer setup")
    @AfterAll fun outerTeardown() = markCoverage("outer teardown")

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    inner class NestedCases {
        @BeforeAll fun nestedSetup() = markCoverage("nested setup")
        @AfterAll fun nestedTeardown() = markCoverage("nested teardown")
        @BeforeEach fun beforeTest() = markCoverage("test setup")
        @AfterEach fun afterTest() = markCoverage("test teardown")

        @ParameterizedTest
        @ValueSource(ints = [1, 2, 3, 4])
        fun parameterized(case: Int) = markCoverage("case $case")
    }
}

@org.junit.jupiter.api.Tag("coverage-fixture")
@Order(2)
class UnrelatedCases {
    @Test fun unrelated() = markCoverage("unrelated")
}
