package io.komust.scope

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class GitClientTest {
    @Test
    fun `timeout applies while Git keeps stdout open`(@TempDir dir: Path) {
        val helper = wrapper(dir, "exec sleep 3")

        val failure = assertThrows<ScopeResolutionException> {
            GitClient(dir, helper, timeout = 100.milliseconds).run("status")
        }

        assertTrue(failure.message.orEmpty().contains("timed out"), failure.message)
    }

    @Test
    fun `exited wrapper returns even if a child inherits output handles`(@TempDir dir: Path) {
        val helper = wrapper(dir, "sleep 3 &\necho result\necho diagnostic >&2\nsleep 0.2\nexit 7")

        val result = GitClient(dir, helper, timeout = 1.seconds).run("status")

        assertEquals(GitResult(7, "result\n", "diagnostic\n"), result)
    }

    private fun wrapper(dir: Path, commands: String): String {
        assumeTrue(Files.getFileStore(dir).supportsFileAttributeView("posix"))
        return dir.resolve("git-wrapper").apply {
            writeText("#!/bin/sh\n$commands\n")
            check(toFile().setExecutable(true))
        }.toString()
    }
}
