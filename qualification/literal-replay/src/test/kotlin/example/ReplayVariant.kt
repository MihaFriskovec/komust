package example

import io.komust.runtime.MutantRegistry

fun configureReplayVariant() {
    val mode = System.getProperty("replay.control.mode")
    val activeId = System.getProperty("replay.control.id")
    if (mode == "active") {
        MutantRegistry.activate(checkNotNull(activeId))
    } else {
        MutantRegistry.clear()
    }
    val origin = Class.forName("example.MathKt").protectionDomain.codeSource.location.toString()
    val woven = mode == "active" || mode == "inactive"
    check(origin.contains("/komust/classes/main/") == woven) { "Unexpected class origin for $mode: $origin" }
    println("mode=$mode activeId=${MutantRegistry.current()} classOrigin=$origin")
}
