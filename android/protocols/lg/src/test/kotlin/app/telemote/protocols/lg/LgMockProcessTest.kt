// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGMockProcessTests.swift.
package app.telemote.protocols.lg

import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/**
 * The handling of the mock TV's process: a mock that hangs has to fail its test by itself instead of
 * stopping the whole run. Real time and a real `node`, so only with `TELEMOTE_INTEGRATION=1`.
 */
@EnabledIfEnvironmentVariable(named = "TELEMOTE_INTEGRATION", matches = "1")
internal class LgMockProcessTest {
    @Test
    fun stopsAProcessThatIgnoresSigterm() = runBlocking {
        val script = "process.on('SIGTERM', () => {}); console.log('ready'); setInterval(() => {}, 1000);"
        val process = MockLgProcess.start(listOf("-e", script), readyLine = "ready", limit = 15.seconds)
        val started = TimeSource.Monotonic.markNow()
        process.stop(grace = 200.milliseconds)
        assertFalse(process.isRunning)
        assertTrue(started.elapsedNow() < 5.seconds)
    }

    @Test
    fun givesUpOnAProcessThatNeverGetsReady() = runBlocking {
        val started = TimeSource.Monotonic.markNow()
        assertThrows<MockLgFailure.TimedOut> {
            MockLgProcess.start(listOf("-e", SILENT), readyLine = "ready", limit = 300.milliseconds)
        }
        assertTrue(started.elapsedNow() < 10.seconds)
    }

    @Test
    fun reportsAProcessThatEndsBeforeItIsReady() = runBlocking {
        val script = "process.stderr.write('listen EADDRINUSE 127.0.0.1:13001\\n', () => process.exit(1));"
        val error = assertThrows<MockLgFailure.NotStarted> {
            MockLgProcess.start(listOf("-e", script), readyLine = "ready", limit = 15.seconds)
        }
        assertTrue("listen EADDRINUSE" in error.output, error.output)
    }

    companion object {
        /** A process that runs and prints nothing. */
        const val SILENT = "setInterval(() => {}, 1000);"
    }
}
