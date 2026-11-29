package example

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

@Tag("zero-witness")
class ZeroDivisorWitness {
    @Test fun zeroDivisorWitness() {
        configureReplayVariant()
        val trace = mutableListOf<String>()
        val result = try {
            "returned ${mul(7, 0, trace)}"
        } catch (failure: ArithmeticException) {
            "threw ${failure.javaClass.name}"
        }
        println("zeroDivisorWitness mul(7,0)=$result trace=${trace.joinToString(",")}")
    }
}
