package probe

import client.left
import client.right
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PairTest {
    @Test
    fun callersAgree() {
        assertEquals(left(5, 5), right(5))
    }

    @Test
    fun equality() {
        val pair = listOf(left(5, 5), right(5))
        println("OBS inline $pair")
        val literal = System.getProperty("qualification.literal") == "inline"
        assertEquals(if (literal) listOf(false, false) else listOf(true, true), pair)
    }

    @Test
    fun offBoundary() {
        assertEquals(listOf(false, false), listOf(left(4, 5), right(4)))
        assertEquals(listOf(true, true), listOf(left(6, 5), right(6)))
    }
}
