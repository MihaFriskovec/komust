package example

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class MathTest {
    @BeforeEach fun configure() = configureReplayVariant()

    @Test fun positiveProduct() {
        val value = mul(7, 2)
        println("positiveProduct mul(7,2)=$value")
        assertTrue(value > 0)
    }

    @Test fun exactProduct() {
        val value = mul(7, 2)
        println("exactProduct mul(7,2)=$value")
        assertEquals(14, value)
    }
}
