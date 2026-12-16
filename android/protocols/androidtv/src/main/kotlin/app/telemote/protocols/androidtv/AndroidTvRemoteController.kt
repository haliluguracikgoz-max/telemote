package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.CodeFormat
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.DeviceCredentials
import app.telemote.core.PairingInteraction
import app.telemote.core.PairingPrompt
import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.KeepAliveSupervisor
import app.telemote.protocols.support.mapTVErrors
import app.telemote.protocols.support.toTVError
import app.telemote.transport.ClientIdentity
import app.telemote.transport.PeerCertificate
import app.telemote.transport.ServerTrust
import app.telemote.transport.StreamConnection
import app.telemote.transport.StreamRequest
import app.telemote.transport.TransportError
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Drives one Android TV, Google TV or Android-based TV through Android TV Remote v2: pairing on port
 * 6467, control on port 6466, both over mutual TLS with this install's client certificate.
 *
 * Capabilities come from the feature bits both sides announce (§7.2), so the UI shows only what the
 * TV can do. When the connection drops, the controller publishes [ConnectionState.Disconnected] and
 * the session manager reconnects; it never reconnects on its own. A paired TV stays paired: only a
 * TLS alert from the TV, which rejects this remote's certificate, is [TVError.PairingRequired] (§9,
 * decision 10, #21), and only then does a pairing screen open port 6467 again.
 *
 * Every state change runs on one serial view of the injected dispatcher, like the iOS actor:
 * coroutines interleave only where they suspend. Call [disconnect] when the controller is no longer
 * needed; it closes the socket and stops every coroutine of the current connection.
 */
internal class AndroidTvRemoteController(
    override val device: TVDevice,
    private val dependencies: AdapterDependencies,
) : TVController {
    private val serial = dependencies.dispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serial)
    private val published = MutableStateFlow(ControllerState())

    override val state: StateFlow<ControllerState> = published.asStateFlow()

    private var phase: ConnectionState = ConnectionState.Disconnected
    private var session = RemoteSession(RemoteSession.ClientInfo.TELEMOTE)
    private var lastConnected: ControllerState? = null
    private var connection: StreamConnection? = null

    /** Grows with every control connection and on [disconnect]: events from older ones are ignored. */
    private var generation = 0
    private var messageCount = 0

    /** Whether the TV has pinged on the current control connection; only then is silence watched. */
    private var heardPing = false
    private var lastEnd: ConnectionEnd? = null

    /** Completed by the TV's first `remote_start` on the current control connection. */
    private var ready: CompletableDeferred<Unit>? = null
    private var silenceWatch: KeepAliveSupervisor? = null
    private var connectJob: Deferred<Unit>? = null

    /** The reader of the current control connection (for tests). */
    internal var readerJob: Job? = null
        private set

    /** Whether silence on the current connection is watched (for tests). */
    internal val isWatchingSilence: Boolean get() = silenceWatch != null

    /** How the latest control connection ended. */
    private sealed interface ConnectionEnd {
        data object Closed : ConnectionEnd

        data object TlsFailure : ConnectionEnd

        data class Failed(val error: TVError) : ConnectionEnd
    }

    /** Why the control port refused this remote: the TV rejected its certificate with a TLS alert. */
    private class PairingLost : Exception() {
        override fun fillInStackTrace(): Throwable = this
    }

    override suspend fun connect(pairing: PairingInteraction?) {
        val (job, created) = withContext(serial) { joinOrStart(pairing) } ?: return
        try {
            job.await()
        } catch (error: CancellationException) {
            // The job was cancelled before it ran (disconnect), not this caller.
            if (coroutineContext.isActive) throw TVError.Cancelled
            if (created) {
                job.cancel()
                withContext(NonCancellable) { job.join() }
            }
            throw error
        } finally {
            if (created) {
                withContext(serial + NonCancellable) {
                    if (connectJob === job) connectJob = null
                }
            }
        }
    }

    /**
     * The connect to wait for, and whether this caller started it; null when already connected. A
     * connect that was cancelled ([disconnect], or its caller) first finishes its cleanup, then a new
     * one starts: the app may come back to the foreground while the old one is still closing.
     */
    private suspend fun joinOrStart(pairing: PairingInteraction?): Pair<Deferred<Unit>, Boolean>? {
        while (true) {
            if (phase == ConnectionState.Connected) return null
            val running = connectJob
            when {
                running == null || running.isCompleted -> break
                running.isCancelled -> running.join()
                else -> return running to false
            }
        }
        val job = scope.async { establish(pairing) }
        connectJob = job
        return job to true
    }

    override suspend fun disconnect() {
        withContext(serial + NonCancellable) {
            connectJob?.cancel()
            generation += 1
            ready?.completeExceptionally(TVError.Cancelled)
            ready = null
            closeControlConnection()
            phase = ConnectionState.Disconnected
            publish()
        }
    }

    override suspend fun perform(command: Command) {
        withContext(serial) {
            if (!CommandEncoder.isEverSupported(command)) throw TVError.Unsupported
            val open = connection
            if (phase != ConnectionState.Connected || open == null) throw TVError.Unreachable
            val messages = CommandEncoder.messages(command, session)
            if (messages.isEmpty()) return@withContext
            mapTVErrors { open.send(Framing.frames(messages.map { it.serialized() })) }
            // The TV does not ping while commands arrive, so a command counts as activity (§7.3).
            silenceWatch?.noteActivity()
        }
    }

    /**
     * Publishes the current snapshot (the state flow drops it when nothing changed). While not
     * connected, the last connected capabilities stay, so the remote does not jump around during a
     * reconnect.
     */
    private fun publish() {
        published.value = if (phase == ConnectionState.Connected) {
            session.controllerState(ConnectionState.Connected).also { lastConnected = it }
        } else {
            (lastConnected ?: ControllerState()).copy(connection = phase, isTextInputFocused = false)
        }
    }

    // region Connecting

    private val controlPort: Int?
        get() = (device.port ?: DEFAULT_CONTROL_PORT).takeIf { it in 1 until MAXIMUM_PORT }

    private suspend fun establish(pairing: PairingInteraction?) {
        phase = ConnectionState.Connecting
        publish()
        try {
            connectOrPair(pairing)
        } catch (error: Exception) {
            val failure = failure(error)
            withContext(NonCancellable) { closeControlConnection() }
            phase = if (failure == TVError.Cancelled) ConnectionState.Disconnected else ConnectionState.Failed(failure)
            publish()
            throw failure
        }
    }

    /**
     * What a failed connect reports. A cancelled connect is [TVError.Cancelled], whatever the
     * transport said while its connection was torn down.
     */
    private suspend fun failure(error: Exception): TVError = when {
        !coroutineContext.isActive -> TVError.Cancelled
        error is PairingLost -> TVError.PairingRequired
        error is WireException -> error.error.tvError
        else -> error.toTVError()
    }

    private suspend fun connectOrPair(pairing: PairingInteraction?) {
        val port = controlPort ?: throw TVError.Unsupported
        val stored = storedCredentials()
        if (stored == null) {
            // Not paired yet: without a pairing screen there is nothing to try (and no key to create).
            if (pairing == null) throw TVError.PairingRequired
            val identity = clientIdentity()
            pair(port + 1, identity, pairing)
            openControl(port, identity, pin = null)
            return
        }
        val identity = clientIdentity()
        try {
            openControl(port, identity, stored.pinnedCertificateSha256)
        } catch (_: PairingLost) {
            // The TV forgot this remote (a reset, or removed in its settings): only now pair again.
            if (pairing == null) throw TVError.PairingRequired
            pair(port + 1, identity, pairing)
            openControl(port, identity, pin = null)
        }
    }

    private suspend fun clientIdentity(): ClientIdentity = try {
        dependencies.clientIdentities.identity(AndroidTvAdapter.CLIENT_IDENTITY_LABEL, dependencies.clientName)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        throw TVError.ProtocolViolation("Client certificate unavailable")
    }

    private suspend fun storedCredentials(): DeviceCredentials? = try {
        dependencies.credentials.credentials(device.id)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        throw TVError.ProtocolViolation("Credentials unavailable")
    }

    private suspend fun save(credentials: DeviceCredentials) {
        try {
            dependencies.credentials.setCredentials(credentials, device.id)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            throw TVError.ProtocolViolation("Credentials unavailable")
        }
    }

    /**
     * Runs the pairing flow, then stores that this TV knows our certificate. The control port's
     * certificate is pinned on its first connection.
     */
    private suspend fun pair(port: Int, identity: ClientIdentity, interaction: PairingInteraction) {
        val flow = PairingFlow(
            host = device.host,
            port = port,
            clientName = dependencies.clientName,
            identity = identity,
            streams = dependencies.streams,
            interaction = interaction,
            codeShown = { showPairingPrompt() },
        )
        try {
            flow.run()
        } finally {
            withContext(NonCancellable) { interaction.finish() }
        }
        phase = ConnectionState.Connecting
        publish()
        save(DeviceCredentials(extras = mapOf(CredentialKey.PAIRING to CredentialKey.PAIRING_VERSION)))
    }

    private fun showPairingPrompt() {
        phase = ConnectionState.Pairing(PairingPrompt.EnterCode(CodeFormat.SIX_HEX))
        publish()
    }

    /**
     * Opens the control connection. Only a TLS alert from the TV means it forgot this remote. A
     * connection the TV drops before saying anything (during or after the TLS handshake) is tried once
     * more, then reported as [TVError.Unreachable], which the session manager retries: a slow,
     * restarting or busy TV is never taken for one that forgot this remote. A changed certificate is
     * [TVError.CertificateChanged] (§9).
     */
    private suspend fun openControl(port: Int, identity: ClientIdentity, pin: Bytes?) {
        if (startControlSession(port, identity, pin)) return
        // Closed before any message: maybe the TV's service was restarting.
        if (startControlSession(port, identity, pin)) return
        throw TVError.Unreachable
    }

    /** One control connection: true once the TV is ready, false when it closed before any message. */
    private suspend fun startControlSession(port: Int, identity: ClientIdentity, pin: Bytes?): Boolean {
        val request = StreamRequest(
            host = device.host,
            port = port,
            tls = ServerTrust.TrustOnFirstUse(pinnedSha256 = pin),
            clientIdentity = identity,
        )
        val opened = try {
            dependencies.streams.connect(request)
        } catch (error: TransportError) {
            when {
                error == TransportError.TlsHandshakeFailed -> throw PairingLost()
                // The TV took the connection, then dropped it during the TLS handshake.
                error == TransportError.Closed && coroutineContext.isActive -> return false
                else -> throw error
            }
        }
        generation += 1
        val current = generation
        connection = opened
        session = RemoteSession(RemoteSession.ClientInfo.TELEMOTE)
        messageCount = 0
        heardPing = false
        silenceWatch?.stop()
        silenceWatch = null
        lastEnd = null
        val signal = CompletableDeferred<Unit>()
        ready = signal
        try {
            startReading(opened, current)
            withTimeout(READY_TIMEOUT) { signal.await() }
        } catch (_: TimeoutCancellationException) {
            return controlSessionFailed(TVError.TimedOut)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return controlSessionFailed(error.toTVError())
        }
        pinIfNeeded(opened.peerCertificate, pin)
        // disconnect() ran while the pin was saved: it closed this connection.
        if (generation != current) throw TVError.Cancelled
        phase = ConnectionState.Connected
        watchSilenceIfPinging(current)
        publish()
        return true
    }

    /** False to try again (closed before any message); throws otherwise. */
    private suspend fun controlSessionFailed(error: TVError): Boolean {
        val silent = messageCount == 0
        val end = lastEnd
        withContext(NonCancellable) { closeControlConnection() }
        if (silent && end == ConnectionEnd.TlsFailure) throw PairingLost()
        // A clean close or a reset before the TV said anything.
        if (silent && (end == ConnectionEnd.Closed || end == ConnectionEnd.Failed(TVError.Unreachable))) return false
        throw error
    }

    private suspend fun pinIfNeeded(certificate: PeerCertificate?, pin: Bytes?) {
        if (pin != null || certificate == null) return
        val credentials = storedCredentials() ?: DeviceCredentials()
        save(
            credentials.copy(
                pinnedCertificateSha256 = certificate.sha256,
                extras = credentials.extras + (CredentialKey.PAIRING to CredentialKey.PAIRING_VERSION),
            ),
        )
    }

    /** Closes the control connection. Callers that may be cancelled run it in `NonCancellable`. */
    private suspend fun closeControlConnection() {
        readerJob?.cancel()
        readerJob = null
        silenceWatch?.stop()
        silenceWatch = null
        val closing = connection
        connection = null
        closing?.close()
    }

    // endregion

    // region Control channel (§7): every event carries its connection's generation.

    /**
     * Starts the single reader of [connection]'s incoming bytes, unless [disconnect] already ended
     * that connection.
     */
    internal fun startReading(connection: StreamConnection, generation: Int) {
        if (generation != this.generation) return
        readerJob?.cancel()
        readerJob = scope.launch {
            val decoder = FrameDecoder()
            var end: ConnectionEnd = ConnectionEnd.Closed
            try {
                connection.incoming.collect { chunk -> received(decoder.append(chunk), generation) }
            } catch (error: CancellationException) {
                // Closed by this controller: nothing to report.
                throw error
            } catch (error: WireException) {
                end = ConnectionEnd.Failed(error.error.tvError)
            } catch (error: TransportError) {
                end = if (error == TransportError.TlsHandshakeFailed) {
                    ConnectionEnd.TlsFailure
                } else {
                    ConnectionEnd.Failed(error.toTVError())
                }
            } catch (error: Exception) {
                end = ConnectionEnd.Failed(error.toTVError())
            }
            withContext(NonCancellable) { connectionEnded(end, generation) }
        }
    }

    /**
     * Applies frames from the TV and sends the replies (configure, set active, pong) in one write.
     * A payload that does not decode is skipped (§7.8); a framing error ends the connection.
     */
    private suspend fun received(payloads: List<ByteArray>, generation: Int) {
        if (generation != this.generation) return
        val open = connection ?: return
        silenceWatch?.noteActivity()
        val replies = ArrayList<RemoteMessage>()
        for (payload in payloads) {
            messageCount += 1
            val message = try {
                RemoteMessage.decode(payload)
            } catch (_: WireException) {
                continue
            }
            if (message.pingRequest != null) heardPing = true
            replies += session.receive(message)
        }
        if (session.isReady) ready?.complete(Unit)
        if (phase == ConnectionState.Connected) {
            watchSilenceIfPinging(generation)
            publish()
        }
        if (replies.isEmpty()) return
        try {
            open.send(Framing.frames(replies.map { it.serialized() }))
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // The reader sees the connection end and reports it.
        }
    }

    /**
     * The TV closed the connection or it failed. While connecting, the waiting connect handles it;
     * once connected, the session manager reconnects after [ConnectionState.Disconnected].
     */
    private suspend fun connectionEnded(end: ConnectionEnd, generation: Int) {
        if (generation != this.generation) return
        lastEnd = end
        val failure = when (end) {
            ConnectionEnd.Closed -> TVError.Unreachable
            ConnectionEnd.TlsFailure -> TVError.ProtocolViolation("TLS handshake failed")
            is ConnectionEnd.Failed -> end.error
        }
        ready?.completeExceptionally(failure)
        if (phase != ConnectionState.Connected) return
        closeControlConnection()
        val protocolViolation = end is ConnectionEnd.Failed && end.error is TVError.ProtocolViolation
        phase = if (protocolViolation) ConnectionState.Failed(failure) else ConnectionState.Disconnected
        publish()
    }

    /**
     * Watches for silence once the TV has pinged on this connection (§7.3). The TV pings about every
     * 5 s while no command is sent; before its first ping, or without the ping feature, nothing
     * arrives regularly, so silence means nothing. Messages in both directions count as activity.
     */
    private fun watchSilenceIfPinging(generation: Int) {
        if (silenceWatch != null || !heardPing || RemoteFeatures.PING !in session.negotiated) return
        val watch = KeepAliveSupervisor(
            scope = scope,
            interval = SILENCE_CHECK_INTERVAL,
            timeout = SILENCE_TIMEOUT,
            timeSource = dependencies.timeSource,
            onTimeout = { withContext(NonCancellable) { silenceTimedOut(generation) } },
        )
        silenceWatch = watch
        watch.start()
    }

    private suspend fun silenceTimedOut(generation: Int) {
        if (generation != this.generation || phase != ConnectionState.Connected) return
        this.generation += 1
        closeControlConnection()
        phase = ConnectionState.Disconnected
        publish()
    }

    // endregion

    companion object {
        const val DEFAULT_CONTROL_PORT: Int = 6_466
        private const val MAXIMUM_PORT = 65_535

        /** From connected to the TV's first `remote_start` (§7.1). */
        val READY_TIMEOUT = 10.seconds

        /**
         * The TV pings about every 5 s while no command is sent (§7.3). Once it has pinged on a
         * connection, this long without a message in either direction means the connection is gone.
         */
        val SILENCE_TIMEOUT = 16.seconds
        val SILENCE_CHECK_INTERVAL = 2.seconds
    }
}

/** Keys in [DeviceCredentials.extras]. */
internal object CredentialKey {
    /** Present once pairing succeeded: the TV knows this install's client certificate. */
    const val PAIRING: String = "androidtv.pairing"
    const val PAIRING_VERSION: String = "polo-v2"
}
