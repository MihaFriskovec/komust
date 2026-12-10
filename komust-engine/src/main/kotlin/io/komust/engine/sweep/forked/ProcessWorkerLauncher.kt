package io.komust.engine.sweep.forked

import io.komust.engine.sweep.forked.worker.WorkerMain
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The production [WorkerLauncher]: forks a real JVM running [WorkerMain].
 *
 * The command is `<java> <jvmArgs> -D<reloadableRoots> -cp <classpath> WorkerMain`.
 * The controller tails the capture files while the worker runs. The worker's
 * protocol file is separate from the console streams subprocesses can inherit.
 *
 * @param javaExecutable the `java` binary (defaults to the one running this JVM).
 * @param classpath everything a worker needs on its class path: the engine, the
 *   JUnit Platform + a Jupiter engine, the `io.komust.runtime` switch, the
 *   Kotlin stdlib, **and** the code-under-test + test-class roots.
 * @param reloadableRoots the subset of [classpath] — code-under-test + test
 *   classes — the worker reloads in a fresh loader per mutant for state
 *   isolation (see [io.komust.engine.sweep.forked.worker.MutantClassLoader]).
 * @param jvmArgs extra JVM flags (heap sizing for the OOM path, `-javaagent`, …).
 */
internal class ProcessWorkerLauncher(
    private val classpath: List<Path>,
    private val reloadableRoots: List<Path>,
    private val jvmArgs: List<String> = emptyList(),
    private val javaExecutable: Path = defaultJavaExecutable(),
) : WorkerLauncher {

    override fun launch(id: Int, sink: (WorkerEnvelope) -> Unit): WorkerHandle {
        val capture = Files.createTempDirectory("komust-worker-").toFile()
        val protocol = capture.resolve("protocol")
        val diagnostics = capture.resolve("diagnostics")
        // The forked engine can exit before its daemon readers finish cleanup.
        capture.deleteOnExit()
        protocol.deleteOnExit()
        diagnostics.deleteOnExit()
        val command = buildList {
            add(javaExecutable.toString())
            addAll(jvmArgs)
            add("-D${WorkerMain.PROP_RELOADABLE_ROOTS}=${reloadableRoots.joinToString(File.pathSeparator)}")
            add("-D${WorkerMain.PROP_PROTOCOL_OUTPUT}=$protocol")
            add("-cp")
            add(classpath.joinToString(File.pathSeparator))
            add(WORKER_MAIN_CLASS)
        }
        val process = try {
            Files.createFile(protocol.toPath())
            ProcessBuilder(command).redirectErrorStream(true).redirectOutput(diagnostics).start()
        } catch (e: Exception) {
            removeCapture(capture)
            throw e
        }

        val readers = AtomicInteger(2)
        fun readerFinished() {
            if (readers.decrementAndGet() == 0) removeCapture(capture)
        }

        thread(isDaemon = true, name = "komust-worker-$id-diagnostics") {
            try {
                WorkerOutput(diagnostics, process, pollMillis = 25).bufferedReader().forEachLine {
                    System.err.println("[komust worker $id] $it")
                }
            } finally {
                readerFinished()
            }
        }
        thread(isDaemon = true, name = "komust-worker-$id-protocol") {
            try {
                WorkerOutput(protocol, process, pollMillis = 1).bufferedReader().forEachLine { line ->
                    WorkerMessage.parse(line)?.let { sink(WorkerEnvelope(id, WorkerEvent.Message(it))) }
                }
                sink(WorkerEnvelope(id, WorkerEvent.Exited(process.exitValue())))
            } catch (e: Exception) {
                val message = WorkerMessage.Fatal("could not read worker $id output: ${e.message}")
                sink(WorkerEnvelope(id, WorkerEvent.Message(message)))
            } finally {
                readerFinished()
            }
        }

        val stdin = process.outputStream.bufferedWriter()
        return object : WorkerHandle {
            override val id: Int = id

            override fun submit(item: WorkItem) = synchronized(stdin) {
                stdin.write(WorkerProtocol.json.encodeToString(WorkItem.serializer(), item))
                stdin.newLine()
                stdin.flush()
            }

            override fun endInput() {
                synchronized(stdin) { runCatching { stdin.close() } }
            }

            override fun kill() {
                val handle = process.toHandle()
                try {
                    handle.killDescendants()
                } finally {
                    handle.destroyForcibly()
                }
            }
        }
    }

    private fun removeCapture(directory: File) {
        if (!directory.deleteRecursively()) {
            // Windows can defer deletion while a subprocess still has an inherited handle.
            System.err.println("Could not remove worker output at $directory. Cleanup will retry on JVM exit.")
        }
    }

    private companion object {
        const val WORKER_MAIN_CLASS = "io.komust.engine.sweep.forked.worker.WorkerMain"

        fun defaultJavaExecutable(): Path {
            val name = if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java"
            return Path.of(System.getProperty("java.home"), "bin", name)
        }
    }
}

/** EOF on a growing file is temporary until the direct worker exits. */
private class WorkerOutput(file: File, private val process: Process, private val pollMillis: Long) : InputStream() {
    private val channel = FileChannel.open(file.toPath())
    private var finalSize: Long? = null

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xff
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val buffer = ByteBuffer.wrap(bytes, offset, length)
        while (true) {
            if (finalSize == null && !process.isAlive) finalSize = channel.size()
            finalSize?.let { end ->
                // Drain a finite snapshot even if a subprocess still writes to the file.
                val remaining = end - channel.position()
                if (remaining <= 0) return -1
                buffer.limit(offset + minOf(length.toLong(), remaining).toInt())
            }
            val read = channel.read(buffer)
            if (read >= 0 || finalSize != null) return read
            process.waitFor(pollMillis, TimeUnit.MILLISECONDS)
        }
    }

    override fun close() = channel.close()
}
