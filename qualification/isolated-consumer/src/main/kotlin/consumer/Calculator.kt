package consumer

import io.komust.runtime.SuppressMutations

interface Adder {
    fun add(left: Int, right: Int = 1): Int
}

class Calculator : Adder {
    @SuppressMutations
    fun stableSeed(): Int = 2

    override fun add(left: Int, right: Int): Int = left + right
}

fun explicitAdd(calculator: Calculator): Int = calculator.add(2, 3)
