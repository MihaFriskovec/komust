package io.komust.engine.sweep.forked

/** Force-stop subprocesses while their worker still owns them. */
internal fun ProcessHandle.killDescendants() {
    descendants().use { descendants ->
        descendants.forEach { child -> runCatching { child.destroyForcibly() } }
    }
}
