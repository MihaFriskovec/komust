package suite

import fixture.selection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder

@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class SelectionTest {
    companion object { var observed = true }

    @Test
    @Order(1)
    fun produce() {
        assertEquals("consumer-enabled", System.getProperty("lab.mode"))
        observed = selection(5)
    }

    @Test
    @Order(2)
    fun verify() {
        assertTrue(observed, "previous test produced false")
    }

    @Test
    @Tag("manual")
    fun excluded() {
        fail<Unit>("excluded by the consumer task")
    }
}
