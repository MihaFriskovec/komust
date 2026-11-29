package support

class Log {
    val events = mutableListOf<String>()
    fun <T> mark(tag: String, value: T): T { events += tag; return value }
}
sealed interface State
data object Pending : State
data object Done : State
data object Failed : State
enum class Action { RETRY, STOP, KEEP }
data class Order(val paid: Boolean, val code: String)
class Ordinary(val paid: Boolean) { fun copy(paid: Boolean = this.paid) = Ordinary(paid) }
data class Box(val n: Int)
class Cost(val n: Int, val log: Log) {
    operator fun plus(o: Cost): Int = log.mark("plus($n,${o.n})", n+o.n)
    operator fun minus(o: Cost): Int = log.mark("minus($n,${o.n})", n-o.n)
}
open class Retry(val log: Log) {
    fun retry(attempts: Int = 3): Int {
        log.mark("retry(Int):$attempts", Unit)
        repeat(attempts) { log.mark("failed", Unit) }
        return attempts
    }
}
class Overloaded(log: Log): Retry(log) { fun retry(): Int = log.mark("retry()", 99) }
