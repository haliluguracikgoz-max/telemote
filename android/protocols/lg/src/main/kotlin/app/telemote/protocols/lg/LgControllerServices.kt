// Ported from ios/Packages/Protocols/Sources/LGWebOS/LGWebOSController+Services.swift.
package app.telemote.protocols.lg

import app.telemote.core.TVError
import app.telemote.protocols.support.JsonValue
import app.telemote.protocols.support.KeepAliveSupervisor
import app.telemote.protocols.support.toTVError
import app.telemote.transport.ServerTrust
import app.telemote.transport.WebSocketConnection
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.WebSocketRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * After registering: the service list, the model, the subscriptions, the pointer socket and the MAC
 * addresses, all at once; then the keep-alive. Each part is optional: what fails stays off.
 */
internal suspend fun LgController.startServices(ticket: Int) {
    coroutineScope {
        launch { loadServiceList() }
        launch { loadSystemInfo() }
        for (subscription in LgSubscription.AT_CONNECT) {
            launch { subscribe(subscription) }
        }
        launch { openPointer() }
        launch { learnMacAddresses() }
    }
    if (ticket != epoch) return
    startKeepAlive()
}

/** Subscribes; every reply, the first one included, updates the link in `dispatch`. */
internal suspend fun LgController.subscribe(subscription: LgSubscription) {
    val current = link ?: return
    val id = nextRequestId()
    current.subscriptions[id] = subscription
    val reply = quietly { exchange(id, SsapCodec.subscribe(id, subscription.uri), timing.commandTimeout) }
    if (reply?.outcome !is SsapOutcome.Success) {
        link?.subscriptions?.remove(id)
    }
}

/** A subscription reply: the link takes the new value and, once connected, the state follows. */
internal fun LgController.applyUpdate(subscription: LgSubscription, payload: Map<String, JsonValue>) {
    val current = link ?: return
    when (subscription) {
        LgSubscription.Power -> {
            val power = LgPowerState.parse(payload) ?: return
            current.powerState = power
            current.screenTurnedOff = power.isScreenOff
        }
        LgSubscription.ForegroundApp -> {
            if (payload["appId"] == null) return
            current.foregroundAppId = LgForegroundApp.appId(payload)
        }
        LgSubscription.Volume -> current.volume = LgVolumeStatus.parse(payload) ?: return
        LgSubscription.Inputs -> current.inputs = LgInputs.devices(payload) ?: return
        LgSubscription.LaunchPoints -> applyLaunchPoints(current, payload)
        LgSubscription.Keyboard -> current.isTextInputFocused = LgKeyboard.isFocused(payload) ?: return
    }
    refresh()
}

/**
 * Asks for the pointer socket and opens it. Over TLS it must present the main socket's certificate
 * (docs/protocols/lg.md section 9.1).
 */
internal suspend fun LgController.openPointer() {
    val current = link ?: return
    if (current.pointer != null || current.pointerRefused) return
    val reply = try {
        query(LgUri.GET_POINTER_INPUT_SOCKET, timeout = timing.commandTimeout)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        if (error.toTVError() == TVError.Unsupported) {
            link?.pointerRefused = true
        }
        return
    }
    val path = reply["socketPath"]?.stringValue ?: return
    val url = LgPointerSocket.url(path, device.host, current.endpoint) ?: return
    val pin = current.connection.peerCertificate?.sha256 ?: current.credentials.pinnedCertificateSha256
    val trust = if (url.scheme == "wss") ServerTrust.TrustOnFirstUse(pin) else ServerTrust.System
    val request = WebSocketRequest(url = url, trust = trust, connectTimeout = timing.connectTimeout)
    val pointer = quietly { dependencies.webSockets.connect(request) } ?: return
    val now = link
    if (now == null || now.id != current.id || now.pointer != null) {
        withContext(NonCancellable) { pointer.close() }
        return
    }
    now.pointerGeneration += 1
    now.pointer = pointer
    now.pointerAvailable = true
    now.pointerJob = drain(pointer, now.id, now.pointerGeneration)
}

/** The pointer socket closed: the next button or pointer command opens a new one. */
internal fun LgController.pointerEnded(linkId: Int, generation: Int) {
    val current = link ?: return
    if (current.id != linkId || current.pointerGeneration != generation) return
    current.pointer = null
    current.pointerJob = null
}

/** A request every `keepAliveInterval`; `keepAliveTimeout` of silence ends the link. */
internal fun LgController.startKeepAlive() {
    val current = link ?: return
    val id = current.id
    val supervisor = KeepAliveSupervisor(
        scope = scope,
        interval = timing.keepAliveInterval,
        timeout = timing.keepAliveTimeout,
        timeSource = dependencies.timeSource,
        ping = { ping(id) },
        onTimeout = { linkEnded(id) },
    )
    current.keepAlive = supervisor
    supervisor.start()
}

/** Sends a request without waiting: its reply, like every frame, counts as activity. */
internal suspend fun LgController.ping(linkId: Int) {
    val current = link?.takeIf { it.id == linkId } ?: throw TVError.Unreachable
    val frame = SsapCodec.request(nextRequestId(), LgUri.GET_POWER_STATE)
    current.connection.send(WebSocketMessage.Text(frame))
}

private suspend fun LgController.loadServiceList() {
    val payload = quietly { query(LgUri.GET_SERVICE_LIST, timeout = timing.commandTimeout) } ?: return
    link?.services = LgServices.names(payload)
}

/** The model name (`getSystemInfo`, section 5.2); it needs no permission. */
private suspend fun LgController.loadSystemInfo() {
    val payload = quietly { query(LgUri.GET_SYSTEM_INFO, timeout = timing.commandTimeout) } ?: return
    link?.model = LgText.displayName(payload["modelName"]?.stringValue)
}

/** Learns the Wake-on-LAN addresses and keeps them with the credentials. */
private suspend fun LgController.learnMacAddresses() {
    val payload = quietly { query(LgUri.GET_NETWORK_INFO, timeout = timing.commandTimeout) } ?: return
    val learned = LgNetworkInfo.macAddresses(payload)
    val current = link
    if (learned.isEmpty() || current == null) return
    current.macAddresses = learned
    val text = LgCredentialKey.text(learned)
    val credentials = current.credentials
    if (credentials.extras[LgCredentialKey.MAC_ADDRESSES] == text) return
    val updated = credentials.copy(extras = credentials.extras + (LgCredentialKey.MAC_ADDRESSES to text))
    current.credentials = updated
    quietly { dependencies.credentials.setCredentials(updated, device.id) }
}

/** The first reply holds every app; later ones add, replace or remove one. */
private fun LgController.applyLaunchPoints(current: LgLink, payload: Map<String, JsonValue>) {
    LgLaunchPoints.apps(payload, device.host)?.let {
        current.apps = it
        return
    }
    val apps = current.apps?.toMutableList() ?: return
    when (val change = LgLaunchPoints.change(payload, device.host) ?: return) {
        is LgLaunchPoints.Change.Upsert -> {
            val index = apps.indexOfFirst { it.id == change.app.id }
            if (index >= 0) {
                apps[index] = change.app
            } else if (apps.size < LgLaunchPoints.MAXIMUM_COUNT) {
                apps.add(change.app)
            }
        }
        is LgLaunchPoints.Change.Remove -> apps.removeAll { it.id == change.id }
    }
    current.apps = apps
}

/** Reads the pointer socket (the TV sends nothing there) to notice when it closes. */
private fun LgController.drain(pointer: WebSocketConnection, linkId: Int, generation: Int): Job = scope.launch {
    try {
        pointer.messages.collect {}
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        // A failed pointer socket ends like a closed one.
    }
    pointerEnded(linkId, generation)
}

/** [block]'s result, or null when it fails (Swift's `try?`); cancellation still propagates. */
internal suspend fun <T> quietly(block: suspend () -> T): T? =
    try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }
