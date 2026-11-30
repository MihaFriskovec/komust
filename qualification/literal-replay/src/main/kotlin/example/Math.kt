package example

fun mul(a: Int, b: Int, trace: MutableList<String> = mutableListOf()): Int =
    Operands(a, b, trace).product()

// The getters let the same authored multiplication expose operand order and count.
private class Operands(
    val left: Int,
    val right: Int,
    val trace: MutableList<String>,
) {
    val a: Int
        get() {
            trace.add("left")
            return left
        }

    val b: Int
        get() {
            trace.add("right")
            return right
        }

    fun product(): Int = a * b
}
