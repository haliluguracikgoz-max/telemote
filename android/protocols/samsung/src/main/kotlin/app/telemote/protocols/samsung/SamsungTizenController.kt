package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.DeviceCredentials
import app.telemote.core.MacAddress
import app.telemote.core.PairingInteraction
import app.telemote.core.PairingPrompt
import app.telemote.core.TVApp
import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.PendingReplies
import app.telemote.protocols.support.mapTVErrors
import app.telemote.protocols.support.toTVError
import app.telemote.transport.HttpRequest
import app.telemote.transport.HttpResponse
import app.telemote.transport.ServerTrust
import app.telemote.transport.WebSocketConnection
import app.telemote.transport.WebSocketRequest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Drives one Samsung Tizen TV (docs/protocols/samsung.md). [connect] reads the device info, then
 * opens `wss://<ip>:8002` with the stored token, pinning the TV's self-signed certificate on first
 * use, or `ws://<ip>:8001` on sets without token pairing (2016). A new client makes the TV show an
 * Allow prompt; the token it hands out is kept in the `CredentialStore` with the certificate pin.
 *
 * Like the iOS actor, all state lives on one serial dispatcher ([serial]): public calls switch to
 * it, and the socket reader, timers and polls run there in [scope]. A suspension lets other work in
 * between, exactly where the actor would.
 */
internal class SamsungTizenController(
    override val device: TVDevice,
    val dependencies: AdapterDependencies,
) : TVController {
    val serial: CoroutineDispatcher = dependencies.dispatcher.limitedParallelism(1)

    /**
     * Background work: the reader, timers, polls and closing sockets. Their failures are handled
     * where they happen; the handler only keeps a missed one from crashing the app.
     */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + serial + CoroutineExceptionHandler { _, _ -> })
    val replies: PendingReplies<String, SamsungEvent> = PendingReplies(scope, dependencies.timeSource)

    private val mutableState = MutableStateFlow(initialState(device.macAddress))
    override val state: StateFlow<ControllerState> = mutableState.asStateFlow()

    var session: SamsungSession? = null

    /** Apps from the last `ed.installedApp.get` answer; null while the TV has not answered one. */
    var installedApps: List<SamsungApp>? = null

    /** For Wake-on-LAN: from discovery, else the stored credentials, else the device info. */
    var wakeOnLanAddress: MacAddress? = device.macAddress

    /** The last device info the TV answered, for [refreshedDevice] (read from any thread). */
    @Volatile
    var reportedInfo: SamsungDeviceInfo? = null
    private var generation = 0
    var readerJob: Job? = null
    var holdJob: Job? = null
    var standbyJob: Job? = null
    var handshakeSignals: Channel<SamsungHandshakeSignal>? = null
    private var connectJob: Deferred<Unit>? = null

    /**
     * [device] with what the TV's device info reported (docs/protocols/samsung.md §3): its name,
     * model, Wake-on-LAN address and UPnP UUID (as discovery records it), and the capabilities while
     * connected. Null before the device info answered.
     */
    override fun refreshedDevice(): TVDevice? {
        val info = reportedInfo ?: return null
        val current = state.value
        val uuid = SamsungDeviceInfo.uuid(info.deviceId)
        return device.copy(
            name = SamsungText.displayText(info.name, 100) ?: device.name,
            manufacturer = "Samsung",
            model = SamsungText.displayText(info.modelName, 40) ?: device.model,
            macAddress = info.wakeOnLanAddress ?: device.macAddress,
            hardwareIds = if (uuid == null) device.hardwareIds else device.hardwareIds + "uuid:$uuid",
            capabilities = if (current.connection == ConnectionState.Connected) current.capabilities else device.capabilities,
        )
    }

    override suspend fun connect(pairing: PairingInteraction?) {
        connect(pairing, allowingStandby = false)
    }

    override suspend fun disconnect() {
        val connection = withContext(serial) {
            connectJob?.cancel()
            connectJob = null
            val detached = detachSession()
            publishDisconnected(ConnectionState.Disconnected)
            detached
        }
        connection?.close()
    }

    override suspend fun perform(command: Command) {
        withContext(serial) { performCommand(command) }
    }

    override suspend fun apps(): List<TVApp> = withContext(serial) { installedAppList() }

    /**
     * Connects once: concurrent callers wait for the attempt in flight. [allowingStandby] lets the
     * power-on path open the channel of a TV in network standby. A caller that is cancelled gets
     * its `CancellationException` (the attempt it started stops too); a caller whose attempt
     * [disconnect] stopped gets [TVError.Cancelled].
     */
    // `CoroutineStart.ATOMIC` is the delicate part: wanted here, see below.
    @OptIn(DelicateCoroutinesApi::class)
    suspend fun connect(pairing: PairingInteraction?, allowingStandby: Boolean) {
        var started = false
        val attempt = withContext(serial) {
            connectJob ?: if (session?.isConnected == true) {
                null
            } else {
                started = true
                // Atomic, like a Swift task: an attempt that [disconnect] stops before it ran still
                // runs, so it ends the pairing screen and publishes its state.
                scope.async(start = CoroutineStart.ATOMIC) { establish(pairing, allowingStandby) }
                    .also { connectJob = it }
            }
        } ?: return
        try {
            attempt.await()
        } catch (cancellation: CancellationException) {
            if (!currentCoroutineContext().isActive) {
                if (started) attempt.cancel()
                throw cancellation
            }
            throw TVError.Cancelled
        }
    }

    private suspend fun establish(pairing: PairingInteraction?, allowingStandby: Boolean) {
        try {
            try {
                // An attempt that `disconnect` stopped before it ran ends here, without network access.
                currentCoroutineContext().ensureActive()
                mutableState.update { it.copy(connection = ConnectionState.Connecting) }
                openSession(pairing, allowingStandby)
            } catch (error: Exception) {
                val failure = if (error is CancellationException) TVError.Cancelled else error.toTVError()
                withContext(NonCancellable) { pairing?.finish() }
                publishDisconnected(connectionState(failure))
                if (error is CancellationException) throw error
                throw failure
            }
            withContext(NonCancellable) { pairing?.finish() }
        } finally {
            if (connectJob === currentCoroutineContext().job) connectJob = null
        }
    }

    private suspend fun openSession(pairing: PairingInteraction?, allowingStandby: Boolean) {
        val stored = loadCredentials()
        // Without stored credentials the TV would show its prompt: that needs a pairing screen.
        if (stored == null && pairing == null) throw TVError.PairingRequired
        val info = fetchDeviceInfo()
        if (wakeOnLanAddress == null) wakeOnLanAddress = info.wakeOnLanAddress
        val channel = SamsungChannel.of(info) ?: throw TVError.Unsupported
        // A TV in network standby counts as off; opening its channel may switch some sets on.
        if (info.powerState == SamsungDeviceInfo.PowerState.Standby && !allowingStandby) throw TVError.Unreachable
        // One channel per TV, never a second one after a failure: a reconnect sends the stored token
        // to 8002 and nothing token-less to 8001 (`SamsungChannel.of`, #21).
        open(channel, info, stored, pairing)
    }

    private suspend fun open(
        channel: SamsungChannel,
        info: SamsungDeviceInfo,
        stored: DeviceCredentials?,
        pairing: PairingInteraction?,
    ) {
        val secure = channel == SamsungChannel.Secure
        val storedToken = if (secure) stored?.token else null
        val pinned = stored?.pinnedCertificateSha256
        val connection = openSocket(secure, storedToken, pinned)
        val presented = if (secure) connection.peerCertificate?.sha256 else null
        if (pinned != null && presented != null && pinned != presented) {
            withContext(NonCancellable) { connection.close() }
            throw TVError.CertificateChanged
        }
        val (generation, signals) = begin(connection, channel, info)
        try {
            val received = awaitHandshake(signals, pairing, paired = stored != null)
            var token = stored?.token
            if (secure) token = SamsungTokenAction.of(received, storedToken).apply(storedToken)
            saveCredentials(stored, token, if (secure) pinned ?: presented else pinned)
        } catch (error: Exception) {
            withContext(NonCancellable) { discardSession(generation) }
            if (error is CancellationException) throw error
            throw error.toTVError()
        }
        // The socket closed after the result, or `disconnect` ran meanwhile.
        if (session?.generation != generation) {
            currentCoroutineContext().ensureActive()
            throw TVError.Unreachable
        }
        publishConnected()
        startStandbyWatch(generation)
        // The answer, if any, adds `AppList` (2020+ sets usually ignore the request).
        try {
            send(SamsungMessages.installedAppsRequest(), generation)
        } catch (_: TVError) {
            // The session ends on its own when the socket is gone.
        }
    }

    private suspend fun openSocket(secure: Boolean, token: String?, pinned: Bytes?): WebSocketConnection {
        val url = SamsungMessages.channelUrl(device.host, secure, dependencies.clientName, token)
            ?: throw TVError.Unreachable
        val request = WebSocketRequest(
            url = url,
            trust = if (secure) ServerTrust.TrustOnFirstUse(pinned) else ServerTrust.System,
            connectTimeout = SamsungTiming.CONNECT,
            // No silence limit: the TV may send nothing for minutes (`SamsungTiming`, #21).
            idleTimeout = null,
        )
        return mapTVErrors { dependencies.webSockets.connect(request) }
    }

    /** Makes [connection] the current session and starts reading it. */
    private fun begin(
        connection: WebSocketConnection,
        channel: SamsungChannel,
        info: SamsungDeviceInfo,
    ): Pair<Int, Channel<SamsungHandshakeSignal>> {
        detachSession()?.let { stale -> scope.launch { stale.close() } }
        generation += 1
        val signals = Channel<SamsungHandshakeSignal>(Channel.UNLIMITED)
        handshakeSignals = signals
        session = SamsungSession(generation, connection, channel, info)
        readerJob = makeReader(connection, generation)
        return generation to signals
    }

    /**
     * Waits for the pairing result, at most [SamsungTiming.PAIRING]; returns the token the TV sent,
     * if any. [paired]: we connected to this TV before (stored credentials).
     */
    private suspend fun awaitHandshake(
        signals: Channel<SamsungHandshakeSignal>,
        pairing: PairingInteraction?,
        paired: Boolean,
    ): String? {
        val promptDelay = if (paired) SamsungTiming.PAIRED_PROMPT_SHOWN else SamsungTiming.PROMPT_SHOWN
        val timer = startHandshakeTimer(signals, promptDelay)
        try {
            var isPromptShown = false
            for (signal in signals) {
                when (signal) {
                    SamsungHandshakeSignal.PromptDue -> {
                        // Also without a pairing screen (a reconnect): the app can still say "Choose
                        // Allow on your TV", and the attempt keeps waiting for the TV's answer (#21).
                        isPromptShown = true
                        mutableState.update { it.copy(connection = ConnectionState.Pairing(PairingPrompt.AcceptOnTV)) }
                        pairing?.show(PairingPrompt.AcceptOnTV)
                    }
                    SamsungHandshakeSignal.Expired -> throw SamsungHandshake.expired(paired)
                    is SamsungHandshakeSignal.Closed -> throw signal.error ?: SamsungHandshake.closedBeforeResult(paired)
                    is SamsungHandshakeSignal.Finished -> return SamsungHandshake.token(signal.outcome, paired, isPromptShown)
                }
            }
            throw TVError.Cancelled
        } finally {
            timer.cancel()
        }
    }

    private fun startHandshakeTimer(signals: Channel<SamsungHandshakeSignal>, promptDelay: Duration): Job = scope.launch {
        delay(promptDelay)
        signals.trySend(SamsungHandshakeSignal.PromptDue)
        delay(SamsungTiming.PAIRING - promptDelay)
        signals.trySend(SamsungHandshakeSignal.Expired)
    }

    private suspend fun discardSession(generation: Int) {
        if (session?.generation != generation) return
        detachSession()?.close()
    }

    /**
     * The stored credentials. A failed read is neither "never paired" nor "asleep": it throws
     * [CREDENTIALS_UNAVAILABLE].
     */
    suspend fun loadCredentials(): DeviceCredentials? {
        val stored = try {
            dependencies.credentials.credentials(device.id)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            throw CREDENTIALS_UNAVAILABLE
        }
        val mac = stored?.extras?.get(MAC_KEY)
        if (wakeOnLanAddress == null && mac != null) wakeOnLanAddress = SamsungWakeOnLan.parseMac(mac)
        return stored
    }

    /**
     * Saves what the TV gave us, before the connection counts as made. A failed save fails the
     * connection with [CREDENTIALS_UNAVAILABLE]: a remote that works now but lost its token by the
     * next reconnect would look like the TV forgetting the pairing (#21).
     */
    private suspend fun saveCredentials(stored: DeviceCredentials?, token: String?, pin: Bytes?) {
        val base = stored ?: DeviceCredentials()
        val extras = LinkedHashMap(base.extras)
        extras[PAIRED_KEY] = "1"
        wakeOnLanAddress?.let { extras[MAC_KEY] = it.toString().lowercase() }
        val updated = base.copy(token = token, pinnedCertificateSha256 = pin, extras = extras)
        if (updated == stored) return
        try {
            dependencies.credentials.setCredentials(updated, device.id)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            throw CREDENTIALS_UNAVAILABLE
        }
    }

    /** `GET http://<ip>:8001/api/v2/`, retried once on a transport failure. */
    suspend fun fetchDeviceInfo(attempts: Int = SamsungTiming.DEVICE_INFO_ATTEMPTS): SamsungDeviceInfo {
        val url = SamsungMessages.deviceInfoUrl(device.host) ?: throw TVError.Unreachable
        val request = HttpRequest(
            url = url,
            timeout = SamsungTiming.DEVICE_INFO,
            maximumResponseBytes = SamsungDeviceInfo.MAXIMUM_BODY_BYTES,
        )
        var failure: TVError = TVError.Unreachable
        repeat(maxOf(1, attempts)) {
            val response: HttpResponse = try {
                dependencies.http.send(request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                failure = error.toTVError()
                if (!isTransportFailure(failure)) throw failure
                return@repeat
            }
            if (response.status != 200) throw TVError.ProtocolViolation("Unexpected device info status")
            val info = SamsungDeviceInfo.parse(response.body)
            reportedInfo = info
            return info
        }
        throw failure
    }

    // region State

    /** Publishes what the connected TV supports right now. */
    fun publishConnected() {
        val current = session?.takeIf { it.isConnected } ?: return
        val capabilities = LinkedHashSet(BASE_CAPABILITIES)
        if (wakeOnLanAddress != null) capabilities.add(Capability.PowerOn)
        if (current.isTouchEnabled) capabilities.add(Capability.Pointer)
        if (installedApps != null) capabilities.add(Capability.AppList)
        mutableState.update {
            it.copy(
                connection = ConnectionState.Connected,
                capabilities = capabilities,
                supportedKeys = SamsungKeys.SUPPORTED,
                holdableKeys = SamsungKeys.SUPPORTED,
                isTextInputFocused = current.isTextFocused,
            )
        }
    }

    /** Without a connection only power on (Wake-on-LAN) remains. */
    fun publishDisconnected(connection: ConnectionState) {
        mutableState.value = initialState(wakeOnLanAddress).copy(connection = connection)
    }

    // endregion

    companion object {
        /** `DeviceCredentials.extras` keys. */
        const val PAIRED_KEY: String = "paired"
        const val MAC_KEY: String = "mac"

        /** Available on every connected TV; pointer, app list and power on depend on what it reports. */
        val BASE_CAPABILITIES: Set<Capability> = setOf(
            Capability.Dpad, Capability.Touchpad, Capability.Volume, Capability.Mute, Capability.Channel,
            Capability.Power, Capability.NumberPad, Capability.MediaTransport, Capability.Keyboard,
            Capability.AppLaunch,
        )

        /**
         * A credential store read or write failed (the same text as the Android TV adapter's). The
         * store's own error is never passed on: the text must stay static.
         */
        val CREDENTIALS_UNAVAILABLE: TVError = TVError.ProtocolViolation("Credentials unavailable")

        /** The state to show after a failed connection attempt. */
        fun connectionState(error: TVError): ConnectionState = when (error) {
            TVError.Cancelled -> ConnectionState.Disconnected
            TVError.Unreachable, TVError.TimedOut, TVError.ConnectionRefused -> ConnectionState.Asleep
            else -> ConnectionState.Failed(error)
        }

        fun isTransportFailure(error: TVError): Boolean =
            error == TVError.Unreachable || error == TVError.TimedOut || error == TVError.ConnectionRefused

        private fun initialState(mac: MacAddress?): ControllerState =
            ControllerState(capabilities = if (mac == null) emptySet() else setOf(Capability.PowerOn))
    }
}
