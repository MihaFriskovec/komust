package suite
import fixture.*
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*

class ConsumerTest {
    @Test fun directBoundary() { assertTrue(direct(5), "direct equality") }
    @Test fun integrationWeak() { assertTrue(integration(6)) }
    @Test fun propertyWeak() { assertTrue(configured(6)) }
    @Test fun propertyBoundary() {
        Assumptions.assumeTrue(System.getProperty("lab.mode")=="consumer-enabled","missing consumer JVM property")
        assertTrue(configured(5),"configured equality")
    }
    @Test fun resourceWeak() { assertTrue(resource(6)) }
    @Test fun resourceBoundary() {
        val mode=javaClass.getResourceAsStream("/consumer-mode.txt")?.bufferedReader()?.use {it.readText().trim()}
        Assumptions.assumeTrue(mode=="consumer-enabled","missing consumer test resource")
        assertTrue(resource(5),"resource equality")
    }
    @Test fun taggedWeak() { assertTrue(tagged(6)) }
    @Test @Tag("manual") fun excludedBoundary() { assertTrue(tagged(5),"excluded-tag equality") }
    @Test fun teardownWeak() { assertTrue(teardown(6)) }
    @Test fun abortAtBoundary() {
        Assumptions.assumeTrue(aborting(5),"edited boundary prevents verification")
        assertTrue(true)
    }
    @Test @Disabled("disabled by consumer") fun disabledBoundary() { assertTrue(aborting(5)) }
    @Test fun closedGate() { assertFalse(gated(false,5)) }
    @Test fun observedSurvivor() { assertTrue(survivor(6)) }
    @TestFactory fun generated() = listOf(
        DynamicTest.dynamicTest("above threshold"){assertTrue(dynamic(6))},
        DynamicTest.dynamicTest("at threshold"){assertTrue(dynamic(5),"dynamic equality")}
    )
}
class LifecycleTest {
    @Test fun body() { assertEquals(4,2+2) }
    companion object {
        @JvmStatic @AfterAll fun verifyCleanup() { assertTrue(teardown(5),"after-all equality") }
    }
}
