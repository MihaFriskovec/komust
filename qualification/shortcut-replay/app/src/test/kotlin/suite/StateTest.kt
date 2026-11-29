package suite

import fixture.masked
import fixture.primeLocal
import fixture.primeProcess
import fixture.slow
import fixture.victimLocal
import fixture.victimProcess
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

private object LocalState { var dirty = false }

class StateTest {
    private val key = "komust.fixture.prime"

    @Test
    fun primeProcessTest() {
        if (!primeProcess(5)) System.setProperty(key, "dirty")
    }

    @Test
    fun primeLocalTest() {
        if (!primeLocal(5)) LocalState.dirty = true
    }

    @Test
    fun victimProcessTest() {
        if (!victimProcess(5)) assertNull(System.getProperty(key), "leaked process property")
    }

    @Test
    fun victimLocalTest() {
        if (!victimLocal(5)) assertFalse(LocalState.dirty, "leaked singleton")
    }

    @Test
    fun maskedTest() {
        assertTrue(masked(5) || System.getProperty(key) == "dirty", "boundary failure masked by process property")
    }

    @Test
    fun slowTest() {
        if (!slow(5)) {
            System.setProperty(key, "dirty")
            Thread.sleep(5_000)
            fail<Unit>("slow boundary assertion")
        }
    }
}
