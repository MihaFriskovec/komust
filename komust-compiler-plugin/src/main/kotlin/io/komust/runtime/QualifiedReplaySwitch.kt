package io.komust.runtime

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.util.concurrent.ConcurrentHashMap

/**
 * The verified replay fork can select one manifest-verified ID and attest the
 * running class before executing the guard. The ordinary engine owns its own switch.
 */
internal class QualifiedReplaySwitch(
    private val id: String,
    private val active: Boolean,
    private val output: Path,
) {
    private val callers = ConcurrentHashMap.newKeySet<Class<*>>()

    fun isActive(candidate: String): Boolean {
        if (candidate != id) return false
        val caller = walker.walk { frames -> frames.skip(2).findFirst().orElseThrow().declaringClass }
        if (callers.add(caller)) {
            val origin = caller.protectionDomain.codeSource?.location?.toURI()?.let(Path::of).orEmptyPath()
            Files.writeString(output, "${caller.name}\t$origin\t$candidate\t$active\n", CREATE, APPEND)
        }
        return active
    }

    private fun Path?.orEmptyPath(): String = this?.toAbsolutePath()?.normalize()?.toString().orEmpty()

    companion object {
        private val walker = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
        val current: QualifiedReplaySwitch? =
            System.getProperty("komust.replay.irId")?.let { id ->
                val directory = Path.of(System.getProperty("komust.replay.irTrace"))
                QualifiedReplaySwitch(id, java.lang.Boolean.getBoolean("komust.replay.irActive"),
                    directory.resolve("ir-calls-${ProcessHandle.current().pid()}.txt"))
            }
    }
}
