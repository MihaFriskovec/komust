package io.komust.scope

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Outcome of one `git` invocation. */
internal data class GitResult(val exitCode: Int, val stdout: String, val stderr: String) {
    val ok: Boolean get() = exitCode == 0
}

/**
 * A thin `git` command wrapper. `komust-scope` shells out to the user's `git`
 * rather than embedding a Java git implementation: the working-tree state we
 * need (staged + unstaged + untracked, standard ignore rules) is exactly what
 * the porcelain already computes, and it keeps the module dependency-free.
 */
internal class GitClient(
    private val workingDir: Path,
    private val gitExecutable: String = "git",
    private val timeout: Duration = 30.seconds,
) {

    /** Run `git [args]`, returning the result even on a non-zero exit. */
    fun run(vararg args: String): GitResult {
        val command = buildList {
            add(gitExecutable)
            addAll(args)
        }
        // A wrapper's descendants can keep inherited output handles open after Git exits.
        val capture = try {
            Files.createTempDirectory("komust-git-").toFile()
        } catch (e: IOException) {
            throw ScopeResolutionException("could not create a directory for Git output", e)
        }
        val stdout = capture.resolve("stdout")
        val stderr = capture.resolve("stderr")
        try {
            val process = try {
                ProcessBuilder(command)
                    .directory(workingDir.toFile())
                    .redirectOutput(stdout)
                    .redirectError(stderr)
                    .start()
            } catch (e: IOException) {
                throw ScopeResolutionException(
                    "could not run '$gitExecutable' — is git installed and on PATH?", e,
                )
            }
            try {
                process.outputStream.close()
                if (!process.waitFor(timeout.inWholeNanoseconds, TimeUnit.NANOSECONDS)) {
                    throw ScopeResolutionException("git ${args.joinToString(" ")} timed out")
                }
                return GitResult(process.exitValue(), stdout.readText(), stderr.readText())
            } catch (e: IOException) {
                throw ScopeResolutionException("could not capture output from '$gitExecutable'", e)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            } finally {
                if (process.isAlive) {
                    process.descendants().use { children -> children.forEach { it.destroyForcibly() } }
                    process.destroyForcibly()
                }
            }
        } finally {
            if (!capture.deleteRecursively()) {
                capture.deleteOnExit()
                stdout.deleteOnExit()
                stderr.deleteOnExit()
            }
        }
    }

    /** Run `git [args]`, throwing [ScopeResolutionException] on a non-zero exit. */
    fun runOrThrow(vararg args: String): String {
        val result = run(*args)
        if (!result.ok) {
            throw ScopeResolutionException(
                "git ${args.joinToString(" ")} failed (exit ${result.exitCode}): ${result.stderr.trim()}",
            )
        }
        return result.stdout
    }

    fun refExists(ref: String): Boolean =
        run("rev-parse", "--verify", "--quiet", "$ref^{commit}").ok
}
