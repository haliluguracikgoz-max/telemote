// Ported from ios/Packages/Protocols/Sources/RokuECP/RokuECPController+Commands.swift.
// Commands (docs/protocols/roku.md sections 5.10, 5.11, 6 and 7). Each one checks the capability it
// needs first, so an unsupported command throws TVError.Unsupported without a request. They run on
// the controller's serial view, inside its command gate.
package app.telemote.protocols.roku

import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.core.VolumeState
import kotlinx.coroutines.flow.update

internal suspend fun RokuEcpController.execute(command: Command, ticket: Int) {
    when (command) {
        is Command.Key -> press(command.key, command.action)
        is Command.Text -> enterText(command.text, ticket)
        is Command.DeleteBackward -> deleteBackward(command.count, ticket)
        Command.SubmitText -> {
            requireCapability(Capability.Keyboard)
            post(EcpTarget.key("Enter", KeyAction.Tap))
        }
        is Command.SetMute -> setMute(command.muted)
        is Command.LaunchApp -> launch(command.id, command.deepLink)
        is Command.SwitchInput -> switchInput(command.id)
        is Command.OpenChannel -> openChannel(command.id)
        Command.PowerOn -> setPower(on = true)
        Command.PowerOff -> setPower(on = false)
        // ECP has no volume level, screen-off or pointer command.
        is Command.SetVolume, Command.ScreenOff, is Command.PointerMove, Command.PointerClick, is Command.PointerScroll ->
            throw TVError.Unsupported
    }
}

internal fun RokuEcpController.requireCapability(capability: Capability) {
    if (capability !in state.value.capabilities) {
        throw TVError.Unsupported
    }
}

/**
 * `keypress` for a tap, `keydown` / `keyup` for a hold. The power key toggles: `PowerOff` when the
 * TV is on, `PowerOn` otherwise (section 7).
 */
private suspend fun RokuEcpController.press(key: RemoteKey, action: KeyAction) {
    val current = state.value
    if (key !in current.supportedKeys || (action != KeyAction.Tap && key !in current.holdableKeys)) {
        throw TVError.Unsupported
    }
    if (key == RemoteKey.Power) {
        togglePower()
        return
    }
    val name = EcpKeyMap.name(key) ?: throw TVError.Unsupported
    trackHold(name, action)
    try {
        post(EcpTarget.key(name, action))
    } catch (_: TVError.Unsupported) {
        // 404: this device does not know the key after all; stop offering it.
        mutableState.update { it.copy(supportedKeys = it.supportedKeys - key, holdableKeys = it.holdableKeys - key) }
        throw TVError.Unsupported
    }
    keyDidSucceed(key, action)
}

/** Remembers held keys before sending, so they are released even if the `keydown` failed. */
private fun RokuEcpController.trackHold(name: String, action: KeyAction) {
    when (action) {
        KeyAction.Down -> heldKeys.add(name)
        KeyAction.Up -> heldKeys.remove(name)
        KeyAction.Tap -> Unit
    }
}

private suspend fun RokuEcpController.keyDidSucceed(key: RemoteKey, action: KeyAction) {
    when (key) {
        RemoteKey.PowerOn -> isPoweredOn = true
        RemoteKey.PowerOff -> isPoweredOn = false
        RemoteKey.Home -> noteForeground(null)
        RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute -> if (action != KeyAction.Down) {
            refreshVolume()
        }
        else -> Unit
    }
}

/** Reads `power-mode` first: the TV may have been switched with its own remote since. */
private suspend fun RokuEcpController.togglePower() {
    val info = try {
        EcpParser.deviceInfo(query(EcpTarget.DEVICE_INFO))
    } catch (_: TVError) {
        null
    }
    setPower(on = !(info?.isPoweredOn ?: isPoweredOn))
}

private suspend fun RokuEcpController.setPower(on: Boolean) {
    requireCapability(if (on) Capability.PowerOn else Capability.Power)
    post(EcpTarget.key(if (on) "PowerOn" else "PowerOff", KeyAction.Tap))
    isPoweredOn = on
}

/**
 * One `Lit_` keypress per character, in order (works while the TV shows a keyboard). [Command.Text]
 * already holds at most [Command.Limits.MAXIMUM_TEXT_LENGTH] characters.
 */
private suspend fun RokuEcpController.enterText(text: String, ticket: Int) {
    requireCapability(Capability.Keyboard)
    for (target in EcpTarget.literals(text)) {
        ensureCurrent(ticket)
        post(target)
    }
}

/** [Command.DeleteBackward] already holds a count in 1..[Command.Limits.MAXIMUM_DELETE_COUNT]. */
private suspend fun RokuEcpController.deleteBackward(count: Int, ticket: Int) {
    requireCapability(Capability.Keyboard)
    repeat(count) {
        ensureCurrent(ticket)
        post(EcpTarget.key("Backspace", KeyAction.Tap))
    }
}

/** Roku only toggles mute, so this needs the current state from `query/audio-device`. */
private suspend fun RokuEcpController.setMute(muted: Boolean) {
    requireCapability(Capability.Mute)
    val isMuted = state.value.volume?.isMuted ?: throw TVError.Unsupported
    if (isMuted == muted) {
        return
    }
    post(EcpTarget.key("VolumeMute", KeyAction.Tap))
    mutableState.update { it.copy(volume = it.volume?.copy(isMuted = muted)) }
    refreshVolume()
}

/**
 * `POST /launch/<id>`, with the deep link's parameters (see [EcpTarget.launchParameters]). An app
 * that is not installed answers 404, thrown as [TVError.Unsupported].
 */
private suspend fun RokuEcpController.launch(id: String, deepLink: String?) {
    requireCapability(Capability.AppLaunch)
    val parameters = EcpTarget.launchParameters(deepLink)
    if (!RokuEcpController.isUsableIdentifier(id) || parameters == null) {
        throw TVError.Unsupported
    }
    post(EcpTarget.launch(id, parameters))
    noteForeground(id)
}

/** Inputs are `tvinput.*` ids from the app list, launched like apps. */
private suspend fun RokuEcpController.switchInput(id: String) {
    requireCapability(Capability.InputSwitch)
    if (!id.startsWith(EcpFeatures.INPUT_PREFIX) || !RokuEcpController.isUsableIdentifier(id)) {
        throw TVError.Unsupported
    }
    post(EcpTarget.launch(id))
    noteForeground(id)
}

/** Tunes the Live TV input to a channel number from `channels()` (`tvinput.dtv?ch=7.1`). */
private suspend fun RokuEcpController.openChannel(id: String) {
    requireCapability(Capability.ChannelList)
    if (!RokuEcpController.isUsableIdentifier(id)) {
        throw TVError.Unsupported
    }
    post(EcpTarget.launch(EcpFeatures.TUNER_ID, listOf(EcpParameter("ch", id))))
    noteForeground(EcpFeatures.TUNER_ID)
}

/** Reads the volume again (Roku OS 16.1+); a failure keeps the old value. */
private suspend fun RokuEcpController.refreshVolume() {
    if (!hasAudioDevice) {
        return
    }
    val audio = try {
        EcpParser.audioDevice(query(EcpTarget.AUDIO_DEVICE))
    } catch (_: TVError) {
        return
    }
    mutableState.update { it.copy(volume = VolumeState(audio.volume, audio.muted)) }
}
