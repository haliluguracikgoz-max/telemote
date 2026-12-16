// Ported from ios/Packages/Features/Sources/RemoteFeature/RemoteCommandSink.swift.
package app.telemote.features.remote

import app.telemote.core.Command
import app.telemote.core.CommandEngine
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.SessionManager
import app.telemote.core.TVController
import app.telemote.core.TVError
import app.telemote.core.TVInput
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Where the remote screen sends what the user presses. [SessionCommandSink] sends to the app's
 * [SessionManager], [EngineCommandSink] to a [CommandEngine] (previews); tests use fakes.
 *
 * [RemoteViewModel] calls it in the order the user pressed, one call at a time: each call returns
 * before the next one starts. A thrown [TVError] becomes an error haptic and an inline toast.
 */
interface RemoteCommandSink {
    /** Presses and releases [key] once. */
    suspend fun tap(key: RemoteKey)

    /**
     * Starts pressing [key] and returns once the press has begun, never waiting for the release
     * (the command engine's `keyDown`). A key the TV holds natively
     * ([app.telemote.core.ControllerState.holdableKeys]) goes down. A key that repeats while held
     * sends one tap now and repeats until [release].
     */
    suspend fun hold(key: RemoteKey)

    /** Ends a press started with [hold]. Does nothing for a key that is not held. */
    suspend fun release(key: RemoteKey)

    /** Wakes a sleeping TV (Wake-on-LAN) and reconnects to it. */
    suspend fun wake()

    /** Tries to connect to the TV again now ("Try again"). */
    suspend fun reconnect()

    /** The TV's inputs ([app.telemote.core.Capability.InputList]), for the Source list (#27). */
    suspend fun inputs(): List<TVInput>

    /** Switches the TV to the input with [id] ([app.telemote.core.Capability.InputSwitch]). */
    suspend fun switchInput(id: String)
}

/**
 * Sends to the app's session: commands go through its command engine in order, and the power key
 * wakes a TV that is not connected.
 */
class SessionCommandSink(private val session: SessionManager) : RemoteCommandSink {
    override suspend fun tap(key: RemoteKey) = session.send(Command.Key(key, KeyAction.Tap))

    override suspend fun hold(key: RemoteKey) = session.keyDown(key)

    override suspend fun release(key: RemoteKey) = session.keyUp(key)

    override suspend fun wake() = session.wake()

    override suspend fun reconnect() = session.reconnect()

    override suspend fun inputs(): List<TVInput> = session.inputs()

    override suspend fun switchInput(id: String) = session.send(Command.SwitchInput(id))
}

/**
 * Sends straight to a [CommandEngine], for a TV driven without a session (previews, tests). Such a TV
 * cannot be woken or reconnected: [wake] and [reconnect] throw [TVError.Unsupported].
 *
 * @param controller the engine's TV, which answers questions such as its inputs; without it, [inputs]
 *   throws [TVError.Unsupported].
 */
class EngineCommandSink(
    private val engine: CommandEngine,
    private val controller: TVController? = null,
) : RemoteCommandSink {
    override suspend fun tap(key: RemoteKey) = engine.send(Command.Key(key, KeyAction.Tap))

    override suspend fun hold(key: RemoteKey) = engine.keyDown(key)

    override suspend fun release(key: RemoteKey) = engine.keyUp(key)

    override suspend fun wake(): Unit = throw TVError.Unsupported

    override suspend fun reconnect(): Unit = throw TVError.Unsupported

    override suspend fun inputs(): List<TVInput> {
        val tv = controller ?: throw TVError.Unsupported
        return try {
            tv.inputs()
        } catch (error: CancellationException) {
            throw error
        } catch (error: TVError) {
            throw error
        } catch (_: Exception) {
            throw TVError.ProtocolViolation("Unexpected error")
        }
    }

    override suspend fun switchInput(id: String) = engine.send(Command.SwitchInput(id))
}

/**
 * [error], from a sink call, as a [TVError]. Sinks throw only [TVError]s, so anything else is
 * unexpected. A cancellation that ends the caller itself is rethrown. Any other cancellation, such as
 * a session that gave up a command, is [TVError.Cancelled], which the screen does not show.
 */
internal suspend fun sinkError(error: Throwable): TVError {
    if (error is CancellationException) {
        currentCoroutineContext().ensureActive()
        return TVError.Cancelled
    }
    return error as? TVError ?: TVError.ProtocolViolation("Unexpected error")
}
