package io.komust.engine.sweep.forked

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ProcessWorkerLauncherTest {
    @Test
    fun `closing stdout during a kill still reports the worker exit`() {
        val killed = CountDownLatch(1)
        val process = object : Process() {
            override fun getOutputStream() = ByteArrayOutputStream()
            override fun getErrorStream(): InputStream = InputStream.nullInputStream()
            override fun getInputStream(): InputStream = object : InputStream() {
                override fun read(): Int {
                    check(killed.await(5, TimeUnit.SECONDS))
                    throw IOException("Stream closed")
                }
            }
            override fun waitFor(): Int {
                check(killed.await(5, TimeUnit.SECONDS))
                return 137
            }
            override fun exitValue() = if (killed.count == 0L) 137 else throw IllegalThreadStateException()
            override fun destroy() = killed.countDown()
        }
        val events = LinkedBlockingQueue<WorkerEnvelope>()
        val launcher = ProcessWorkerLauncher(emptyList(), emptyList(), startProcess = { process })

        launcher.launch(2, events::add).kill()

        assertEquals(WorkerEnvelope(2, WorkerEvent.Exited(137)), events.poll(5, TimeUnit.SECONDS))
    }
}
