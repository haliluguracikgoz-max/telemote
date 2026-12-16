// Ported from ios/Packages/Protocols/Sources/LGWebOS/LGWebOSController+Commands.swift.
package app.telemote.protocols.lg

import app.telemote.core.Command
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.protocols.support.JsonValue
import app.telemote.protocols.support.toTVError
import app.telemote.transport.WakeOnLanSender
import app.telemote.transport.WebSocketMessage
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.truncate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Runs one command on the connected TV (docs/protocols/lg.md sections 7, 9 and 11). */
internal suspend fun LgController.execute(command: Command) {
    when (command) {
        is Command.Key -> {
            // SSAP has no press-and-hold: the command engine repeats taps instead.
            if (command.action != KeyAction.Tap) throw TVError.Unsupported
            press(command.key)
        }
        is Command.Text -> insert(command.text)
        is Command.DeleteBackward -> {
            if (command.count !in 1..Command.Limits.MAXIMUM_DELETE_COUNT) throw TVError.Unsupported
            editText(LgUri.DELETE_CHARACTERS, mapOf("count" to JsonValue.Num(command.count)))
        }
        Command.SubmitText -> editText(LgUri.SEND_ENTER_KEY)
        is Command.SetVolume -> {
            if (link?.volume?.acceptsLevel != true) throw TVError.Unsupported
            runRequest(LgUri.SET_VOLUME, mapOf("volume" to JsonValue.Num(command.level.coerceIn(0, 100))))
        }
        is Command.SetMute -> runRequest(LgUri.SET_MUTE, mapOf("mute" to JsonValue.Bool(command.muted)))
        is Command.LaunchApp -> launchApp(command.id, command.deepLink)
        is Command.SwitchInput -> {
            val input = LgCommands.identifier(command.id)
            runRequest(LgUri.SWITCH_INPUT, mapOf("inputId" to JsonValue.Str(input)))
        }
        is Command.OpenChannel -> {
            val channel = LgCommands.identifier(command.id)
            runRequest(LgUri.OPEN_CHANNEL, mapOf("channelId" to JsonValue.Str(channel)))
        }
        Command.PowerOn -> powerOn()
        Command.PowerOff -> powerOff()
        Command.ScreenOff -> screenOff()
        is Command.PointerMove -> movePointer(command.dx, command.dy)
        Command.PointerClick -> sendPointer(LgPointerMessage.Click)
        is Command.PointerScroll -> scrollPointer(command.dx, command.dy)
    }
}

/** Command rules that need no connection. */
internal object LgCommands {
    /** An app, input or channel id that goes back to the TV. */
    fun identifier(raw: String): String = LgText.identifier(raw) ?: throw TVError.Unsupported

    /** `-102` / `POWER_ERROR_0005` from `turnOnScreen`: the screen is (now) on (section 7.4). */
    fun isAlreadyOn(error: SsapError): Boolean {
        val code = error.serviceErrorCode ?: return false
        return code == "-102" || code == "POWER_ERROR_0005"
    }

    /** Swift's `rounded()`: to the nearest whole number, halves away from zero. */
    fun rounded(value: Double): Int {
        val whole = truncate(value)
        return (if (abs(value - whole) >= 0.5) whole + sign(value) else whole).toInt()
    }
}

/** A command request; the reply within `commandTimeout` says whether it worked. */
internal suspend fun LgController.runRequest(uri: String, payload: Map<String, JsonValue> = emptyMap()) {
    query(uri, payload, timing.commandTimeout)
}

/** Sends on the pointer socket, opening it first when it closed since. */
internal suspend fun LgController.sendPointer(message: LgPointerMessage) {
    if (link?.pointer == null) {
        openPointer()
    }
    val current = link
    val pointer = current?.pointer
        ?: throw if (link?.pointerAvailable == true) TVError.Unreachable else TVError.Unsupported
    try {
        pointer.send(WebSocketMessage.Text(message.text))
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        pointerEnded(current.id, current.pointerGeneration)
        withContext(NonCancellable) { pointer.close() }
        throw error.toTVError()
    }
}

private suspend fun LgController.press(key: RemoteKey) {
    val current = link ?: throw TVError.Unreachable
    when (val route = current.route(key)) {
        is LgKeyRoute.Button -> sendPointer(LgPointerMessage.Button(route.name))
        is LgKeyRoute.Request -> runRequest(route.uri)
        LgKeyRoute.ToggleMute -> toggleMute(current)
        LgKeyRoute.PowerOff -> {
            // `power` toggles: a TV in standby with the socket open (Quick Start+) wakes instead.
            if (key == RemoteKey.Power && current.powerState?.isTurningOff == true) {
                powerOn()
            } else {
                powerOff()
            }
        }
        LgKeyRoute.PowerOn -> powerOn()
        null -> throw TVError.Unsupported
    }
}

private suspend fun LgController.toggleMute(current: LgLink) {
    val muted = current.volume?.isMuted
    when {
        muted != null -> runRequest(LgUri.SET_MUTE, mapOf("mute" to JsonValue.Bool(!muted)))
        current.pointerAvailable -> sendPointer(LgPointerMessage.Button("MUTE"))
        else -> throw TVError.Unsupported
    }
}

private suspend fun LgController.insert(text: String) {
    if (text.isEmpty()) return
    if (LgText.characterCount(text) > Command.Limits.MAXIMUM_TEXT_LENGTH) throw TVError.Unsupported
    editText(LgUri.INSERT_TEXT, mapOf("text" to JsonValue.Str(text), "replace" to JsonValue.Num(0)))
}

/**
 * IME requests. The first one also follows the TV's text focus: `registerRemoteKeyboard` belongs to
 * the time a phone keyboard is in use (section 10).
 */
private suspend fun LgController.editText(uri: String, payload: Map<String, JsonValue> = emptyMap()) {
    val current = link
    if (current != null && !current.observesKeyboard) {
        current.observesKeyboard = true
        subscribe(LgSubscription.Keyboard)
    }
    runRequest(uri, payload)
}

/**
 * `system.launcher/launch`: a web address goes to the app as `params.contentTarget` (YouTube and
 * other web apps), anything else as `contentId` (section 7.2).
 */
private suspend fun LgController.launchApp(appId: String, deepLink: String?) {
    val id = LgCommands.identifier(appId)
    val payload = LinkedHashMap<String, JsonValue>()
    payload["id"] = JsonValue.Str(id)
    if (!deepLink.isNullOrEmpty()) {
        if (LgText.characterCount(deepLink) > Command.Limits.MAXIMUM_IDENTIFIER_LENGTH) throw TVError.Unsupported
        val lowered = deepLink.lowercase(Locale.ROOT)
        if (lowered.startsWith("https://") || lowered.startsWith("http://")) {
            payload["params"] = JsonValue.Obj(mapOf("contentTarget" to JsonValue.Str(deepLink)))
        } else {
            payload["contentId"] = JsonValue.Str(deepLink)
        }
    }
    runRequest(LgUri.LAUNCH, payload)
}

/** `system/turnOff`, not awaited: the TV may drop the socket before it answers (section 7.4). */
private suspend fun LgController.powerOff() {
    val current = link ?: throw TVError.Unreachable
    val frame = SsapCodec.request(nextRequestId(), LgUri.TURN_OFF)
    current.connection.send(WebSocketMessage.Text(frame))
}

/**
 * While connected the TV is on, in standby with the socket open (Quick Start+), or dark after
 * `turnOffScreen`: Wake-on-LAN for standby, `turnOnScreen` for a dark screen.
 */
private suspend fun LgController.powerOn() {
    val current = link ?: throw TVError.Unreachable
    if (current.powerState?.isTurningOff == true) {
        wake(current)
    } else if (current.screenTurnedOff) {
        turnOnScreen(current)
    }
}

/**
 * `turnOffScreen` on webOS 5 and later; webOS 4.x has the older `tv.power` service, which needs
 * `standbyMode` (section 7.4).
 */
private suspend fun LgController.screenOff() {
    val current = link ?: throw TVError.Unreachable
    val release = current.hello.releaseMajor ?: 0
    if (release < 4) throw TVError.Unsupported
    if (!current.usesLegacyScreenService) {
        try {
            runRequest(LgUri.TURN_OFF_SCREEN)
            link?.screenTurnedOff = true
            return
        } catch (failure: TVError) {
            if (failure != TVError.Unsupported || release >= 5) throw failure
            link?.usesLegacyScreenService = true
        }
    }
    runRequest(LgUri.LEGACY_TURN_OFF_SCREEN, mapOf("standbyMode" to JsonValue.Str("active")))
    link?.screenTurnedOff = true
}

private suspend fun LgController.turnOnScreen(current: LgLink) {
    val legacy = current.usesLegacyScreenService
    val uri = if (legacy) LgUri.LEGACY_TURN_ON_SCREEN else LgUri.TURN_ON_SCREEN
    val payload = if (legacy) mapOf("standbyMode" to JsonValue.Str("active")) else emptyMap()
    val outcome = request(uri, payload, timing.commandTimeout).outcome
    if (outcome is SsapOutcome.Failure && !LgCommands.isAlreadyOn(outcome.error)) {
        throw failure(outcome.error)
    }
    link?.screenTurnedOff = false
}

/** Magic packets for every known address of the TV, sent to its last address (section 11). */
private suspend fun LgController.wake(current: LgLink) {
    val addresses = current.macAddresses.toMutableList()
    val known = device.macAddress
    if (known != null && known !in addresses) {
        addresses.add(0, known)
    }
    if (addresses.isEmpty()) throw TVError.Unsupported
    // The pauses between rounds run on the controller's dispatcher (virtual time in tests).
    val sender = WakeOnLanSender(dependencies.datagrams)
    var sent = 0
    for (address in addresses) {
        sent += quietly { sender.wake(address, device.host) } ?: 0
    }
    if (sent == 0) throw TVError.Unreachable
}

private suspend fun LgController.movePointer(dx: Double, dy: Double) {
    val (stepX, stepY) = link?.pointerRemainder?.add(dx, dy) ?: throw TVError.Unreachable
    if (stepX == 0 && stepY == 0) return
    sendPointer(LgPointerMessage.Move(stepX, stepY, drag = false))
}

private suspend fun LgController.scrollPointer(dx: Double, dy: Double) {
    val stepX = LgCommands.rounded(LgPointerRemainder.capped(dx))
    val stepY = LgCommands.rounded(LgPointerRemainder.capped(dy))
    if (stepX == 0 && stepY == 0) return
    sendPointer(LgPointerMessage.Scroll(stepX, stepY))
}
