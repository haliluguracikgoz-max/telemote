// Commands and queries (docs/protocols/samsung.md §4.4, §4.6, §6). Everything here runs on the
// controller's serial dispatcher.
package app.telemote.protocols.samsung

import app.telemote.core.Command
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVApp
import app.telemote.core.TVError
import app.telemote.protocols.support.mapTVErrors
import app.telemote.transport.WakeOnLanSender
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.truncate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal suspend fun SamsungTizenController.performCommand(command: Command) {
    when (command) {
        is Command.Key -> press(command.key, command.action)
        is Command.Text -> insertText(command.text)
        is Command.DeleteBackward -> deleteBackward(command.count)
        Command.SubmitText -> submitText()
        is Command.LaunchApp -> launchApp(command.id, command.deepLink)
        is Command.OpenChannel -> openChannel(command.id)
        Command.PowerOn -> powerOn()
        Command.PowerOff -> powerOff()
        is Command.PointerMove -> movePointer(command.dx, command.dy)
        Command.PointerClick -> clickPointer()
        is Command.SetVolume, is Command.SetMute, is Command.SwitchInput, Command.ScreenOff, is Command.PointerScroll ->
            throw TVError.Unsupported
    }
}

/** A fresh `ed.installedApp.get`; on a timeout the last answer, if any. */
internal suspend fun SamsungTizenController.installedAppList(): List<TVApp> {
    val current = connectedSession()
    val reply = try {
        replies.request(SamsungEvent.INSTALLED_APPS_EVENT, SamsungTiming.APP_LIST) {
            send(SamsungMessages.installedAppsRequest(), current)
        }
    } catch (error: TVError) {
        if (error != TVError.TimedOut) throw error
        val known = installedApps ?: throw TVError.Unsupported
        return known.map { TVApp(it.id, it.name) }
    }
    val apps = (reply as? SamsungEvent.InstalledApps)?.apps ?: throw TVError.ProtocolViolation("Invalid app list")
    return apps.map { TVApp(it.id, it.name) }
}

// region Keys

private suspend fun SamsungTizenController.press(key: RemoteKey, action: KeyAction) {
    val code = SamsungKeys.code(key) ?: throw TVError.Unsupported
    val current = connectedSession()
    when (action) {
        KeyAction.Tap -> {
            if (key == RemoteKey.Power) notePowerKey(current)
            send(SamsungMessages.key(code, SamsungKeyCommand.Click), current)
        }
        KeyAction.Down -> {
            val held = current.heldKey
            val heldCode = held?.takeIf { it != key }?.let(SamsungKeys::code)
            if (heldCode != null) {
                mutateSession(current.generation) { it.heldKey = null }
                send(SamsungMessages.key(heldCode, SamsungKeyCommand.Release), current)
            }
            mutateSession(current.generation) { it.heldKey = key }
            startHoldTimer(key, current.generation)
            send(SamsungMessages.key(code, SamsungKeyCommand.Press), current)
        }
        KeyAction.Up -> {
            if (current.heldKey != key) return
            mutateSession(current.generation) { it.heldKey = null }
            holdJob?.cancel()
            holdJob = null
            send(SamsungMessages.key(code, SamsungKeyCommand.Release), current)
        }
    }
}

/**
 * KEY_POWER switches a TV off, toggles Art Mode on The Frame and wakes a set in network standby.
 * Recorded before sending: the TV may drop the socket before the send returns.
 */
private fun SamsungTizenController.notePowerKey(current: SamsungSession) {
    mutateSession(current.generation) { entry ->
        if (entry.info.powerState == SamsungDeviceInfo.PowerState.Standby) {
            entry.info = entry.info.copy(powerState = SamsungDeviceInfo.PowerState.On)
        } else if (entry.info.isFrameTv != true) {
            entry.expectsPowerOff = true
        }
    }
}

/** A Press without its Release ends after [SamsungTiming.MAXIMUM_HOLD]. */
private fun SamsungTizenController.startHoldTimer(key: RemoteKey, generation: Int) {
    holdJob?.cancel()
    holdJob = scope.launch {
        delay(SamsungTiming.MAXIMUM_HOLD)
        releaseHeldKey(key, generation)
    }
}

private suspend fun SamsungTizenController.releaseHeldKey(key: RemoteKey, generation: Int) {
    val current = session?.takeIf { it.generation == generation && it.heldKey == key } ?: return
    val code = SamsungKeys.code(key) ?: return
    current.heldKey = null
    try {
        send(SamsungMessages.key(code, SamsungKeyCommand.Release), current)
    } catch (_: TVError) {
        // The session ends on its own when the socket is gone.
    }
}

/** Digits 300 ms apart, then Enter (docs §4.3). */
private suspend fun SamsungTizenController.openChannel(id: String) {
    if (id.length !in 1..4 || !id.all { it in '0'..'9' }) throw TVError.Unsupported
    val current = connectedSession()
    for (digit in id) {
        send(SamsungMessages.key("KEY_$digit", SamsungKeyCommand.Click), current)
        delay(SamsungTiming.SEQUENCE_GAP)
    }
    send(SamsungMessages.key(SamsungKeys.ENTER, SamsungKeyCommand.Click), current)
}

// endregion

// region Text

/** Text goes to the field the TV reports as focused, so it needs `isTextInputFocused`. */
private suspend fun SamsungTizenController.insertText(text: String) {
    val current = connectedSession()
    if (!current.isTextFocused) throw TVError.Unsupported
    val updated = current.text + text
    if (SamsungText.characterCount(updated) > Command.Limits.MAXIMUM_TEXT_LENGTH) throw TVError.Unsupported
    replaceText(updated, current)
}

private suspend fun SamsungTizenController.deleteBackward(characters: Int) {
    val current = connectedSession()
    if (!current.isTextFocused) throw TVError.Unsupported
    if (characters <= 0 || current.text.isEmpty()) return
    replaceText(SamsungText.dropLast(current.text, characters), current)
}

private suspend fun SamsungTizenController.submitText() {
    val current = connectedSession()
    if (!current.isTextFocused) throw TVError.Unsupported
    send(SamsungMessages.inputEnd(), current)
}

/** SendInputString replaces the whole field, so the full text goes out every time. */
private suspend fun SamsungTizenController.replaceText(text: String, current: SamsungSession) {
    val announce = !current.announcedText
    mutateSession(current.generation) {
        it.text = text
        it.announcedText = true
    }
    if (announce) send(SamsungMessages.textReceived(), current)
    send(SamsungMessages.inputString(text), current)
}

// endregion

// region Pointer

/** Only while the TV accepts pointer input (`Pointer`). */
private suspend fun SamsungTizenController.movePointer(dx: Double, dy: Double) {
    val current = connectedSession()
    val x = pointerDelta(dx)
    val y = pointerDelta(dy)
    if (!current.isTouchEnabled || x == null || y == null) throw TVError.Unsupported
    if (x == 0 && y == 0) return
    send(SamsungMessages.pointerMove(x, y), current)
}

private suspend fun SamsungTizenController.clickPointer() {
    val current = connectedSession()
    if (!current.isTouchEnabled) throw TVError.Unsupported
    send(SamsungMessages.pointerClick(), current)
}

/**
 * Whole TV pixels, clamped to `Command.Limits.MAXIMUM_POINTER_DELTA`, rounded half away from zero
 * (as Swift's `rounded()`).
 */
internal fun pointerDelta(value: Double): Int? {
    if (!value.isFinite()) return null
    val limit = Command.Limits.MAXIMUM_POINTER_DELTA
    val clamped = value.coerceIn(-limit, limit)
    val whole = truncate(clamped)
    return (if (abs(clamped - whole) >= 0.5) whole + sign(clamped) else whole).toInt()
}

// endregion

// region Apps

/** `ed.apps.launch` with the launch type from the app list (`DEEP_LINK` for apps not in it). */
private suspend fun SamsungTizenController.launchApp(id: String, deepLink: String?) {
    if (id.length !in 1..SamsungEvent.MAXIMUM_APP_ID_LENGTH) throw TVError.Unsupported
    if (deepLink != null && deepLink.length > Command.Limits.MAXIMUM_IDENTIFIER_LENGTH) throw TVError.Unsupported
    val current = connectedSession()
    val type = installedApps?.firstOrNull { it.id == id }?.launchType ?: SamsungLaunchType.DeepLink
    val frame = SamsungMessages.launch(id, type, deepLink ?: "")
    val reply = try {
        replies.request(SamsungEvent.LAUNCH_EVENT, SamsungTiming.LAUNCH_ACKNOWLEDGEMENT) { send(frame, current) }
    } catch (error: TVError) {
        // Newer TVs never acknowledge: the launch counts as sent (docs §4.4).
        if (error != TVError.TimedOut) throw error
        return
    }
    // Any other answer (404) means the app is not installed.
    if (reply != SamsungEvent.LaunchResult(true)) throw TVError.Unsupported
}

// endregion

// region Power

private suspend fun SamsungTizenController.powerOff() {
    val current = connectedSession()
    if (current.info.powerState == SamsungDeviceInfo.PowerState.Standby) return
    mutateSession(current.generation) { it.expectsPowerOff = true }
    if (current.info.isFrameTv != true) {
        send(SamsungMessages.key(SamsungKeys.POWER, SamsungKeyCommand.Click), current)
        return
    }
    // A Click only toggles Art Mode on The Frame; a long press switches it off (docs §6).
    try {
        repeat(SamsungTiming.FRAME_POWER_PRESSES) {
            send(SamsungMessages.key(SamsungKeys.POWER, SamsungKeyCommand.Press), current)
            delay(SamsungTiming.FRAME_POWER_INTERVAL)
        }
        send(SamsungMessages.key(SamsungKeys.POWER, SamsungKeyCommand.Release), current)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: TVError) {
        // The Frame may switch off, dropping the socket, before the last Press went out.
        if (session?.generation != current.generation) return
        throw error
    }
}

/** Network standby: KEY_POWER over the channel. Off or unknown: Wake-on-LAN (docs §6). */
private suspend fun SamsungTizenController.powerOn() {
    val current = session
    if (current != null && current.isConnected) {
        if (current.info.powerState == SamsungDeviceInfo.PowerState.Standby) {
            notePowerKey(current)
            send(SamsungMessages.key(SamsungKeys.POWER, SamsungKeyCommand.Click), current)
        }
        return
    }
    val info = try {
        fetchDeviceInfo(attempts = 1)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }
    // 2016-2019 sets have no PowerState and keep answering for a while after switching off.
    if (info?.powerState == SamsungDeviceInfo.PowerState.On) return
    if (info?.powerState == SamsungDeviceInfo.PowerState.Standby && wakeFromStandby()) return
    sendWakeOnLan()
}

private suspend fun SamsungTizenController.wakeFromStandby(): Boolean = try {
    connect(pairing = null, allowingStandby = true)
    val current = connectedSession()
    notePowerKey(current)
    send(SamsungMessages.key(SamsungKeys.POWER, SamsungKeyCommand.Click), current)
    true
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (_: Exception) {
    false
}

/**
 * The magic packet to the TV's address (ports 9 and 7, plus the subnet's directed broadcast when
 * the app may send one), three rounds 100 ms apart (docs §6).
 */
private suspend fun SamsungTizenController.sendWakeOnLan() {
    if (wakeOnLanAddress == null) {
        try {
            loadCredentials()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // No stored address either: Wake-on-LAN is unsupported below.
        }
    }
    val address = wakeOnLanAddress ?: throw TVError.Unsupported
    val sender = WakeOnLanSender(dependencies.datagrams, rounds = 1)
    repeat(SamsungWakeOnLan.REPEAT_COUNT) { round ->
        if (round > 0) delay(SamsungWakeOnLan.INTERVAL)
        mapTVErrors { sender.wake(address, device.host) }
    }
}

// endregion
