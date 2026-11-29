package bench

import support.Log

fun obs(block: Log.() -> Any?): String {
    val log = Log()
    val result = try {
        log.block().toString()
    } catch (error: Exception) {
        "!${error.javaClass.simpleName}"
    }
    return "$result@${log.events.joinToString(",")}"
}
