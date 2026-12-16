// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGMockProcessTests.swift (the process half).
package app.telemote.protocols.lg

import app.telemote.transport.testing.Fixtures
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.delay

/** Why the mock TV, or a control request to it, failed. */
internal sealed class MockLgFailure(message: String) : Exception(message) {
    class Refused(detail: String) : MockLgFailure("refused: $detail")

    class Closed : MockLgFailure("closed")

    class NotStarted(val output: String) : MockLgFailure("not started: $output")

    class TimedOut(detail: String) : MockLgFailure("timed out: $detail")
}

/**
 * A node process for one test, such as the mock LG TV, stopped with SIGTERM, or SIGKILL when that
 * does not end it. Every wait here has a limit, and the process output is read on a thread of its
 * own, so a mock that hangs fails its test, not the run.
 */
internal class MockLgProcess private constructor(private val process: Process) {
    private val printed = PrintedText()

    init {
        // Closed input; the output is drained for the life of the process, so it never blocks on a full pipe.
        process.outputStream.close()
        thread(isDaemon = true, name = "mock-lg-output") {
            val buffer = ByteArray(8_192)
            try {
                process.inputStream.use { input ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        printed.append(buffer, count)
                    }
                }
            } catch (_: IOException) {
                // The process ended or was killed.
            }
            printed.end()
        }
    }

    val isRunning: Boolean get() = process.isAlive

    /** Ends the process: SIGTERM, then SIGKILL when it still runs after [grace]. */
    fun stop(grace: Duration = 3.seconds) {
        if (!process.isAlive) return
        process.destroy()
        if (!process.waitFor(grace.inWholeMilliseconds, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            process.waitFor(2, TimeUnit.SECONDS)
        }
    }

    private suspend fun waitUntilReady(readyLine: String, limit: Duration) {
        val deadline = TimeSource.Monotonic.markNow() + limit
        while (!printed.contains(readyLine)) {
            if (!process.isAlive) {
                throw MockLgFailure.NotStarted("The process ended: ${outputAtItsEnd()}")
            }
            if (deadline.hasPassedNow()) {
                throw MockLgFailure.TimedOut("The process did not get ready: ${printed.tail}")
            }
            delay(20.milliseconds)
        }
    }

    /** The end of the output once the reader reports it, so a failure shows the process's last words; one second at most. */
    private suspend fun outputAtItsEnd(): String {
        val deadline = TimeSource.Monotonic.markNow() + 1.seconds
        while (!printed.ended && !deadline.hasPassedNow()) {
            delay(10.milliseconds)
        }
        return printed.tail
    }

    companion object {
        /** The test ports, away from the 3000 that development servers like. */
        const val SECURE_PORT = 13_001
        const val PLAIN_PORT = 13_000

        /**
         * The mock LG TV (`tools/mock-tvs/lg/server.mjs` on the test ports, with Wake-on-LAN off), once
         * it listens on both ports: its start-up banner ends with the console commands.
         */
        suspend fun start(): MockLgProcess {
            val arguments = listOf(
                Fixtures.file("tools/mock-tvs/lg/server.mjs").absolutePath,
                "--wss-port", SECURE_PORT.toString(),
                "--ws-port", PLAIN_PORT.toString(),
                "--wol-port", "off",
            )
            return start(arguments, readyLine = "Type a command", limit = 15.seconds)
        }

        /**
         * Runs `node` with [arguments] and returns once it printed [readyLine]. Stops it and throws
         * [MockLgFailure.NotStarted] when it ends first, or [MockLgFailure.TimedOut] when the line does
         * not come within [limit].
         */
        suspend fun start(arguments: List<String>, readyLine: String, limit: Duration): MockLgProcess {
            val process = MockLgProcess(ProcessBuilder(listOf("node") + arguments).redirectErrorStream(true).start())
            try {
                process.waitUntilReady(readyLine, limit)
            } catch (error: Throwable) {
                process.stop()
                throw error
            }
            return process
        }
    }
}

/** What the process printed so far, appended by the reader thread. */
private class PrintedText {
    private val lock = Any()
    private val bytes = ByteArrayOutputStream()
    private var hasEnded = false

    fun append(buffer: ByteArray, count: Int) {
        synchronized(lock) { bytes.write(buffer, 0, count) }
    }

    fun end() {
        synchronized(lock) { hasEnded = true }
    }

    /** Whether the reader reached the end of the output. */
    val ended: Boolean get() = synchronized(lock) { hasEnded }

    fun contains(text: String): Boolean = synchronized(lock) { bytes.toString(Charsets.UTF_8).contains(text) }

    /** The last 500 characters, for a failure message. */
    val tail: String get() = synchronized(lock) { bytes.toString(Charsets.UTF_8).takeLast(500) }
}
