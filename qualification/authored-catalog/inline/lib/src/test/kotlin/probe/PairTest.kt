package probe

import client.left
import client.right
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.util.HexFormat

class PairTest {
    @BeforeEach
    fun activateStockControl() {
        val mutation = System.getProperty("qualification.stockMutation") ?: return
        val registry = Class.forName("io.komust.runtime.MutantRegistry")
        val switch = registry.getField("INSTANCE").get(null)
        registry.getMethod("activate", String::class.java).invoke(switch, mutation)
        val active = registry.getMethod("current").invoke(switch)
        check(active == mutation)
        val declaration = Class.forName("decl.BoundaryKt").protectionDomain.codeSource.location
        println("OBS active $active $declaration")
    }

    private fun observe(n: Int): List<Boolean> {
        val pair = listOf(left(n, 5), right(n))
        listOf("LeftKt", "RightKt").zip(pair).forEach { (caller, result) ->
            val type = Class.forName("client.$caller")
            val origin = type.protectionDomain.codeSource.location
            val bytes = type.getResourceAsStream("$caller.class")!!.use { it.readBytes() }
            val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
            println("OBS caller $n $caller $result $origin $digest ${ProcessHandle.current().pid()}")
        }
        return pair
    }

    @Test
    fun callersAgree() {
        val (left, right) = observe(5)
        assertEquals(left, right)
    }

    @Test
    fun equality() {
        val pair = observe(5)
        val literal = System.getProperty("qualification.literal") == "inline"
        assertEquals(if (literal) listOf(false, false) else listOf(true, true), pair)
    }

    @Test
    fun offBoundary() {
        assertEquals(listOf(false, false), observe(4))
        assertEquals(listOf(true, true), observe(6))
    }
}
