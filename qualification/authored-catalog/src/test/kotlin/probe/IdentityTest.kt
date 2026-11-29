package probe

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class IdentityTest {
    @Test
    fun twinFiles() {
        val actual = listOf(left.nested(8, 3, 2), right.nested(8, 3, 2))
        val expected = when (System.getProperty("qualification.literal")) {
            "left-inner" -> listOf(7, 13)
            "left-outer" -> listOf(9, 13)
            "right-inner" -> listOf(13, 7)
            else -> listOf(13, 13)
        }
        assertEquals(expected, actual)
    }
}
