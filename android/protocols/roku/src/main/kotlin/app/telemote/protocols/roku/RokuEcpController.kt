// Ported from ios/Packages/Protocols/Sources/RokuECP/RokuECPController.swift and
// RokuECPController+Queries.swift.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.KeyAction
import app.telemote.core.PairingInteraction
import app.telemote.core.TVApp
import app.telemote.core.TVChannel
import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVInput
import app.telemote.core.VolumeState
import app.telemote.protocols.support.EndpointUrl
import app.telemote.protocols.support.toTVError
import app.telemote.transport.HttpClient
import app.telemote.transport.HttpRequest
import app.telemote.transport.HttpResponse
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One Roku device over ECP (docs/protocols/roku.md). ECP is stateless HTTP, so "connected" means:
 * device-info answered, "Control by mobile apps" allows control, and the capabilities are known.
 *
 * - Commands go out one at a time, in the order [perform] was called (a fair [Mutex]), so presses
 *   and characters are never reordered; queries may overlap them.
 * - Limited, Disabled and other refusals throw [TVError.LimitedMode] and leave the controller in
 *   `Failed(LimitedMode)` with no capabilities until a later [connect] succeeds; [controlMode] says
 *   which refusal it was. A command that gets no answer drops the connection (`Disconnected`).
 * - It never connects on its own: the session manager calls [connect] again (with backoff, or after
 *   Wake-on-LAN to the MAC address [refreshedDevice] reports). Until [connect] succeeds, commands,
 *   lists and queries throw [TVError.Unreachable].
 * - A cancelled caller gets its own `CancellationException`. [disconnect] ends a [connect] still
 *   running (which then throws [TVError.Cancelled]) and cancels the commands still waiting for
 *   their turn.
 * - Roku needs no pairing and keeps no credentials.
 *
 * The state lives on a serial view of [dispatcher], so calls interleave only where they suspend,
 * like the iOS actor; HTTP runs on [dispatcher] itself.
 */
class RokuEcpController(
    override val device: TVDevice,
    private val http: HttpClient,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TVController {
    /** `host:port` of the ECP server; null when [TVDevice.host] cannot form a URL. */
    internal val authority: String? = EndpointUrl.authority(device.host, device.port ?: RokuAdapter.DEFAULT_PORT)

    /** Every field below that is not volatile is read and written on this view only. */
    private val confined = dispatcher.limitedParallelism(1)

    internal val mutableState = MutableStateFlow(ControllerState())
    override val state: StateFlow<ControllerState> = mutableState.asStateFlow()

    /** The latest device-info. Identifiers in it stay on the phone (it redacts its description). */
    @Volatile
    var deviceInfo: RokuDeviceInfo? = null
        private set

    /**
     * "Control by mobile apps" as last seen: from device-info, the probe of firmware without the
     * field, or a refusal ([RokuControlMode.Limited] after a Limited answer, [RokuControlMode.Disabled]
     * after a 401). A bare 403 leaves it unchanged.
     */
    @Volatile
    var controlMode: RokuControlMode = RokuControlMode.Unknown
        private set

    internal var isPoweredOn = true

    /** Roku names of keys sent with `keydown` and not released yet. */
    internal val heldKeys = HashSet<String>()

    /** `query/audio-device` answered at the last connection (Roku OS 16.1+). */
    internal var hasAudioDevice = false

    /** Bumped by [disconnect]: work started before it no longer changes the state. */
    private var epoch = 0

    /** The connection attempt in progress; [disconnect] cancels it. */
    private var connectAttempt: Deferred<Unit>? = null

    /** The command gate: fair, so commands keep their order. */
    private val gate = Mutex()

    /**
     * Reads device-info, checks "Control by mobile apps" and learns the capabilities; returns once
     * the state is `Connected`. Throws [TVError.LimitedMode] while control is not allowed, and
     * [TVError.Cancelled] when [disconnect] runs; [pairing] is never used. Calling it again while
     * connected refreshes the capabilities.
     */
    override suspend fun connect(pairing: PairingInteraction?): Unit = withContext(confined) {
        val ticket = epoch
        gate.withLock {
            ensureCurrent(ticket)
            supervisorScope {
                val attempt = async { establish(ticket) }
                connectAttempt = attempt
                try {
                    attempt.await()
                } catch (_: CancellationException) {
                    // Cancelling the caller cancels the attempt too: that stays a
                    // CancellationException. An attempt ended by `disconnect` alone is TVError.Cancelled.
                    ensureActive()
                    throw TVError.Cancelled
                } finally {
                    connectAttempt = null
                }
            }
            // `disconnect` or a refusal may have come in while this call was resuming.
            val connection = state.value.connection
            if (ticket != epoch || connection != ConnectionState.Connected) {
                throw (connection as? ConnectionState.Failed)?.error ?: TVError.Cancelled
            }
        }
    }

    /**
     * Ends a [connect] still running, forgets the capabilities and releases held keys (best effort).
     * Commands still waiting for their turn fail with [TVError.Cancelled]. It runs to the end even
     * when the caller is being cancelled, so it is safe in a `finally` block.
     */
    override suspend fun disconnect(): Unit = withContext(confined + NonCancellable) {
        epoch += 1
        connectAttempt?.cancel()
        mutableState.value = ControllerState(connection = ConnectionState.Disconnected)
        // Wait for the command in flight, so a releasing `keyup` cannot overtake its `keydown`.
        gate.withLock { releaseHeldKeys() }
    }

    /** Sends one command, after the ones before it. Throws [TVError.Unreachable] while not connected. */
    override suspend fun perform(command: Command): Unit = withContext(confined) {
        val ticket = epoch
        ensureConnected()
        gate.withLock {
            ensureCurrent(ticket)
            ensureConnected()
            try {
                execute(command, ticket)
            } catch (error: Exception) {
                val failure = failureOf(error)
                if (ticket == epoch) {
                    noteFailure(failure, duringConnect = false)
                }
                throw failure
            }
        }
    }

    // region Lists and queries (docs/protocols/roku.md sections 5.2 to 5.9)

    /**
     * Installed apps, read fresh from `query/apps` (inputs are in [inputs]). [TVApp.iconUrl] is the
     * app's `query/icon` address on the TV; [iconData] fetches and checks it.
     */
    override suspend fun apps(): List<TVApp> = connectedQuery {
        requireCapability(Capability.AppList)
        appEntries().filterNot { it.isInput }.map { app -> TVApp(app.id, app.name, iconUrl(app.id)) }
    }

    /**
     * The inputs of a Roku TV (`tvinput.dtv`, `tvinput.hdmi1`...) in the TV's order, with the names
     * the user gave them on the TV (the id when a name is empty). [Command.SwitchInput] takes the id.
     * `query/active-app` is read alongside, so [ControllerState.currentInputId] names the input on
     * screen even after a switch with the TV's own remote; when that answer fails or does not parse,
     * the last known value stays.
     */
    override suspend fun inputs(): List<TVInput> = connectedQuery { ticket ->
        requireCapability(Capability.InputList)
        coroutineScope {
            val foregroundAnswer = async { fetch(EcpTarget.ACTIVE_APP) }
            val inputs = appEntries().filter { it.isInput }.map { input ->
                TVInput(input.id, input.name.ifEmpty { input.id })
            }
            val foreground = optionalAnswer(foregroundAnswer.await()) { EcpParser.activeApp(it) }
            if (foreground != null && ticket == epoch) {
                noteForeground(foreground.appId)
            }
            inputs
        }
    }

    /**
     * The channels of the Live TV input the user did not hide. The id is the channel number (`7.1`),
     * which [Command.OpenChannel] takes.
     */
    override suspend fun channels(): List<TVChannel> = connectedQuery {
        requireCapability(Capability.ChannelList)
        EcpParser.tvChannels(query(EcpTarget.TV_CHANNELS))
            .filterNot { it.userHidden }
            .map { TVChannel(it.number, it.number, it.name) }
    }

    /**
     * The icon of an app or input as image bytes (PNG, JPEG, GIF or WebP: decode by content, the
     * `Content-Type` is not reliable). Throws [TVError.Unsupported] when the TV has no icon for it.
     */
    suspend fun iconData(appId: String): Bytes = connectedQuery {
        requireCapability(Capability.AppIcons)
        if (!isUsableIdentifier(appId)) {
            throw TVError.Unsupported
        }
        val body = send(HttpRequest.Method.Get, EcpTarget.icon(appId)).body
        if (!EcpImage.isImage(body)) {
            throw TVError.ProtocolViolation("App icon is not an image")
        }
        body
    }

    /**
     * The foreground app or input (`query/active-app`); also updates
     * [ControllerState.foregroundAppId] and [ControllerState.currentInputId].
     */
    suspend fun activeApp(): RokuActiveApp = connectedQuery { ticket ->
        val activeApp = EcpParser.activeApp(query(EcpTarget.ACTIVE_APP))
        if (ticket == epoch) {
            noteForeground(activeApp.appId)
        }
        activeApp
    }

    /** What the foreground app is playing (`query/media-player`). */
    suspend fun mediaPlayer(): RokuMediaPlayer = connectedQuery {
        EcpParser.mediaPlayer(query(EcpTarget.MEDIA_PLAYER))
    }

    /**
     * [device] updated with what the TV reported at the last connection: its name, maker and model,
     * the MAC address of the interface in use (Wake-on-LAN), its hardware id (`uuid:roku:ecp:<serial>`,
     * as in the SSDP `USN`) and, when connected, its capabilities. Null before device-info answered.
     */
    override fun refreshedDevice(): TVDevice? {
        val info = deviceInfo ?: return null
        val current = state.value
        val serial = info.serialNumber
        return device.copy(
            name = info.displayName,
            manufacturer = info.vendorName ?: device.manufacturer,
            model = info.modelName ?: device.model,
            macAddress = info.activeMacAddress ?: device.macAddress,
            hardwareIds = if (serial == null) device.hardwareIds else device.hardwareIds + "uuid:roku:ecp:$serial",
            capabilities = if (current.connection == ConnectionState.Connected) current.capabilities else device.capabilities,
        )
    }

    /** Runs a list or query; it needs a connection, and a refusal while connected ends it. */
    private suspend fun <T> connectedQuery(block: suspend (ticket: Int) -> T): T = withContext(confined) {
        val ticket = epoch
        try {
            ensureConnected()
            block(ticket)
        } catch (error: Exception) {
            throw queryFailure(error, ticket)
        }
    }

    /** The app list including inputs. */
    private suspend fun appEntries(): List<RokuApp> = EcpParser.apps(query(EcpTarget.APPS))

    private fun iconUrl(appId: String): String? = authority?.let { urlOf(it, EcpTarget.icon(appId))?.toString() }

    // endregion

    // region Connecting

    /**
     * One connection attempt, in its own coroutine so [disconnect] can cancel it; [connect] holds the
     * gate. [ticket] is the epoch the attempt belongs to.
     */
    private suspend fun establish(ticket: Int) {
        try {
            ensureCurrent(ticket)
            if (state.value.connection != ConnectionState.Connected) {
                mutableState.update { it.copy(connection = ConnectionState.Connecting) }
            }
            val snapshot = probe()
            ensureCurrent(ticket)
            adopt(snapshot)
            releaseHeldKeys()
            ensureCurrent(ticket)
            mutableState.update { it.copy(connection = ConnectionState.Connected) }
        } catch (error: Exception) {
            // A cancelled request may surface as a transport error: cancellation wins.
            val isCancelled = !currentCoroutineContext().isActive || ticket != epoch
            val failure = if (isCancelled) TVError.Cancelled else error.toTVError()
            if (ticket == epoch) {
                noteFailure(failure, duringConnect = true)
            }
            currentCoroutineContext().ensureActive()
            throw failure
        }
    }

    /** device-info and the mode check, then what the capabilities need, in parallel. */
    private suspend fun probe(): EcpSnapshot {
        val info = EcpParser.deviceInfo(query(EcpTarget.DEVICE_INFO))
        deviceInfo = info
        controlMode = info.controlMode
        if (controlMode.refusesControl) {
            throw TVError.LimitedMode
        }
        currentCoroutineContext().ensureActive()
        return coroutineScope {
            val appsAnswer = async { fetch(EcpTarget.APPS) }
            val activeAppAnswer = async { fetch(EcpTarget.ACTIVE_APP) }
            val channelsAnswer = async { fetch(EcpTarget.TV_CHANNELS, info.isTv) }
            val audioAnswer = async { fetch(EcpTarget.AUDIO_DEVICE, info.isSoftwareVersionAtLeast(16, 1)) }
            val apps = optionalAnswer(appsAnswer.await()) { EcpParser.apps(it) }
            val activeApp = optionalAnswer(activeAppAnswer.await()) { EcpParser.activeApp(it) }
            val channels = optionalAnswer(channelsAnswer.await()) { EcpParser.tvChannels(it) }
            val audio = optionalAnswer(audioAnswer.await()) { EcpParser.audioDevice(it) }
            if (controlMode == RokuControlMode.Unknown) {
                probeControl(apps)
            }
            EcpSnapshot(info, apps, activeApp, channels, audio)
        }
    }

    /**
     * Firmware without `ecp-setting-mode` (Roku OS 14.1.4): Limited refused the app list on every
     * device seen, so reaching this point means it answered. Roku documents icons as Enabled only, so
     * an icon request settles it without changing anything on the TV (section 4.5).
     */
    private suspend fun probeControl(apps: List<RokuApp>?) {
        val sample = apps?.firstOrNull { !it.isInput } ?: apps?.firstOrNull() ?: return
        try {
            send(HttpRequest.Method.Get, EcpTarget.icon(sample.id))
        } catch (error: TVError) {
            if (error == TVError.LimitedMode || error == TVError.Cancelled) {
                throw error
            }
            // Any other answer (an app without an icon, a slow TV) is not a refusal.
        }
        controlMode = RokuControlMode.Enabled
    }

    private fun adopt(snapshot: EcpSnapshot) {
        val features = EcpFeatures(snapshot.info, snapshot.apps, snapshot.channels)
        isPoweredOn = snapshot.info.isPoweredOn
        hasAudioDevice = snapshot.audio != null
        val foreground = snapshot.activeApp?.appId
        mutableState.update {
            it.copy(
                capabilities = features.capabilities,
                supportedKeys = features.supportedKeys,
                holdableKeys = features.holdableKeys,
                volume = snapshot.audio?.let { audio -> VolumeState(audio.volume, audio.muted) },
                foregroundAppId = foreground,
                currentInputId = EcpFeatures.inputId(foreground, features.capabilities),
                isTextInputFocused = false,
            )
        }
    }

    /**
     * Records the app or input in front while connected: [ControllerState.foregroundAppId], and
     * [ControllerState.currentInputId] when it is one of the TV's inputs (null for an app or the home
     * screen).
     */
    internal fun noteForeground(appId: String?) {
        if (state.value.connection != ConnectionState.Connected) {
            return
        }
        mutableState.update {
            it.copy(foregroundAppId = appId, currentInputId = EcpFeatures.inputId(appId, it.capabilities))
        }
    }

    /**
     * Updates the state after a failure. A refusal hides every control until the next successful
     * connection (a permanent failure: the session manager stops and re-tests on foreground); a TV
     * that does not answer drops the connection (the session manager reconnects or offers Wake TV).
     * Other failures end a connection attempt but leave a working connection alone.
     */
    private fun noteFailure(failure: TVError, duringConnect: Boolean) {
        when (failure) {
            TVError.LimitedMode ->
                mutableState.value = ControllerState(connection = ConnectionState.Failed(TVError.LimitedMode))
            TVError.Unreachable, TVError.TimedOut, TVError.ConnectionRefused ->
                mutableState.update { it.copy(connection = ConnectionState.Disconnected) }
            TVError.Cancelled -> if (duringConnect) {
                mutableState.update { it.copy(connection = ConnectionState.Disconnected) }
            }
            else -> if (duringConnect) {
                mutableState.update { it.copy(connection = ConnectionState.Failed(failure)) }
            }
        }
    }

    /**
     * Throws [TVError.Cancelled] when [disconnect] ran since [ticket] was taken; a cancelled caller
     * gets its `CancellationException`.
     */
    internal suspend fun ensureCurrent(ticket: Int) {
        currentCoroutineContext().ensureActive()
        if (ticket != epoch) {
            throw TVError.Cancelled
        }
    }

    /** Commands, lists and queries need a connection; only [connect] makes one. */
    private fun ensureConnected() {
        if (state.value.connection != ConnectionState.Connected) {
            throw TVError.Unreachable
        }
    }

    // endregion

    // region HTTP exchanges and the classification of answers (docs/protocols/roku.md sections 3 and 9)

    /**
     * Sends one request and returns whatever HTTP answer came back; a failure without an answer
     * becomes its [TVError] (unreachable, refused, timed out). Touches no state, so several can run
     * at once.
     */
    private suspend fun exchange(method: HttpRequest.Method, target: String): HttpResponse {
        // Built from the IP literal and port: Roku refuses a host name in `Host` (fixture
        // `device-info-hostname-host-header`), and HTTP clients derive `Host` from the URL.
        val url = authority?.let { urlOf(it, target) } ?: throw TVError.Unreachable
        val budget = EcpTiming.budget(method, target)
        val request = HttpRequest(
            method = method,
            url = url,
            body = if (method == HttpRequest.Method.Post) Bytes.EMPTY else null,
            timeout = budget.timeout,
            maximumResponseBytes = budget.limit,
        )
        return try {
            withContext(dispatcher) { http.send(request) }
        } catch (error: Exception) {
            throw failureOf(error)
        }
    }

    /** `GET target` as a value instead of a throw, for `async`; null when [condition] is false. */
    private suspend fun fetch(target: String, condition: Boolean = true): Result<HttpResponse>? {
        if (!condition) {
            return null
        }
        return try {
            Result.success(exchange(HttpRequest.Method.Get, target))
        } catch (error: TVError) {
            Result.failure(error)
        }
    }

    /** Sends one request: a 2xx answer is returned, anything else throws its classified error. */
    internal suspend fun send(method: HttpRequest.Method, target: String): HttpResponse =
        classified(exchange(method, target))

    /** The body of a 2xx answer to `GET target`. */
    internal suspend fun query(target: String): Bytes = send(HttpRequest.Method.Get, target).body

    /** A command: `POST` with an empty body. */
    internal suspend fun post(target: String) {
        send(HttpRequest.Method.Post, target)
    }

    /**
     * Returns a 2xx answer; throws the error of any other (section 9.1). A Limited answer or a 401
     * also records the mode it reveals.
     */
    private fun classified(response: HttpResponse): HttpResponse {
        val outcome = EcpOutcome.classify(response.status, response.body)
        when (outcome) {
            EcpOutcome.Ok -> return response
            EcpOutcome.LimitedMode -> controlMode = RokuControlMode.Limited
            EcpOutcome.ControlDisabled -> controlMode = RokuControlMode.Disabled
            else -> Unit
        }
        throw outcome.error ?: TVError.Unreachable
    }

    /**
     * The parsed answer of a query the capabilities can do without: null when it was skipped, failed
     * or did not parse. A refusal (control not allowed) and [TVError.Cancelled] still throw.
     */
    private fun <T> optionalAnswer(answer: Result<HttpResponse>?, parse: (Bytes) -> T): T? {
        if (answer == null) {
            return null
        }
        return try {
            parse(classified(answer.getOrThrow()).body)
        } catch (error: TVError) {
            if (error == TVError.LimitedMode || error == TVError.Cancelled) {
                throw error
            }
            null
        }
    }

    /**
     * The error a list or query throws. A refusal while connected also ends the connection, as it
     * does for commands.
     */
    private suspend fun queryFailure(error: Exception, ticket: Int): TVError {
        val failure = failureOf(error)
        if (failure == TVError.LimitedMode && ticket == epoch && state.value.connection == ConnectionState.Connected) {
            noteFailure(failure, duringConnect = false)
        }
        return failure
    }

    /** `keyup` for every held key, so a lost touch-up cannot leave the TV scrolling. */
    private suspend fun releaseHeldKeys() {
        val held = heldKeys.sorted()
        heldKeys.clear()
        for (name in held) {
            try {
                post(EcpTarget.key(name, KeyAction.Up))
            } catch (_: TVError) {
                // Best effort: a TV that stopped answering has let go of the key anyway.
            }
        }
    }

    /** The [TVError] for [error]; a cancelled caller gets its own `CancellationException` instead. */
    private suspend fun failureOf(error: Exception): TVError {
        currentCoroutineContext().ensureActive()
        return error.toTVError()
    }

    // endregion

    internal companion object {
        /** An identifier a request can carry: not empty, not longer than [Command.Limits.MAXIMUM_IDENTIFIER_LENGTH]. */
        fun isUsableIdentifier(id: String): Boolean =
            id.isNotEmpty() && id.length <= Command.Limits.MAXIMUM_IDENTIFIER_LENGTH

        /** `http://authority/target`, or null when they do not form a URL with a host. */
        fun urlOf(authority: String, target: String): URI? = try {
            URI("http://$authority$target").takeIf { it.host != null }
        } catch (_: URISyntaxException) {
            null
        }
    }
}

/** What one connection attempt learned. */
private class EcpSnapshot(
    val info: RokuDeviceInfo,
    val apps: List<RokuApp>?,
    val activeApp: RokuActiveApp?,
    val channels: List<RokuTVChannel>?,
    val audio: RokuAudioDevice?,
)
