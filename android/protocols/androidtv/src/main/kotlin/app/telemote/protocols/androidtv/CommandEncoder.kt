package app.telemote.protocols.androidtv

import app.telemote.core.Command
import app.telemote.core.KeyAction
import app.telemote.core.TVError

/**
 * Turns a [Command] into the control messages to send, from what the session negotiated
 * (§7.4-§7.7). Pure: the controller sends the result. Anything the TV cannot do throws
 * [TVError.Unsupported].
 */
internal object CommandEncoder {
    /** The longest text sent in one edit, in UTF-8 bytes (one frame stays far below the limit). */
    const val MAXIMUM_TEXT_BYTES: Int = 16_384

    /**
     * False for commands Remote v2 has no message for, whatever the TV: absolute volume, inputs,
     * channels, screen off, the pointer, and keys outside `TvKeys.h`.
     */
    fun isEverSupported(command: Command): Boolean = when (command) {
        is Command.Key -> AndroidKeyCode.code(command.key) != null
        is Command.Text, is Command.DeleteBackward, Command.SubmitText, is Command.SetMute,
        is Command.LaunchApp, Command.PowerOn, Command.PowerOff,
        -> true
        is Command.SetVolume, is Command.SwitchInput, is Command.OpenChannel, Command.ScreenOff,
        is Command.PointerMove, Command.PointerClick, is Command.PointerScroll,
        -> false
    }

    fun messages(command: Command, session: RemoteSession): List<RemoteMessage> {
        val features = session.negotiated
        return when (command) {
            is Command.Key -> {
                requireFeature(RemoteFeatures.KEY, features)
                val code = AndroidKeyCode.code(command.key) ?: throw TVError.Unsupported
                listOf(keyInject(code, direction(command.action)))
            }
            is Command.Text -> {
                requireFeature(RemoteFeatures.IME, features)
                textEdit(command.text, session.ime)
            }
            is Command.DeleteBackward -> {
                requireFeature(RemoteFeatures.KEY, features)
                val presses = command.count.coerceIn(0, Command.Limits.MAXIMUM_DELETE_COUNT)
                List(presses) { keyInject(AndroidKeyCode.DELETE, RemoteDirection.Short) }
            }
            Command.SubmitText -> {
                requireFeature(RemoteFeatures.KEY, features)
                listOf(keyInject(AndroidKeyCode.ENTER, RemoteDirection.Short))
            }
            is Command.SetMute -> {
                requireFeature(RemoteFeatures.KEY, features)
                val isMuted = session.volume?.isMuted ?: throw TVError.Unsupported
                if (isMuted == command.muted) emptyList() else listOf(keyInject(AndroidKeyCode.VOLUME_MUTE, RemoteDirection.Short))
            }
            is Command.LaunchApp -> {
                requireFeature(RemoteFeatures.APP_LINK, features)
                listOf(appLink(command.id, command.deepLink))
            }
            Command.PowerOn, Command.PowerOff -> {
                requireFeature(RemoteFeatures.KEY, features)
                val isOn = session.isPoweredOn ?: throw TVError.Unsupported
                if (isOn == (command == Command.PowerOn)) emptyList() else listOf(keyInject(AndroidKeyCode.POWER, RemoteDirection.Short))
            }
            is Command.SetVolume, is Command.SwitchInput, is Command.OpenChannel, Command.ScreenOff,
            is Command.PointerMove, Command.PointerClick, is Command.PointerScroll,
            -> throw TVError.Unsupported
        }
    }

    /** SHORT for a tap; START_LONG and END_LONG for a native long press (§7.4). */
    fun direction(action: KeyAction): RemoteDirection = when (action) {
        KeyAction.Tap -> RemoteDirection.Short
        KeyAction.Down -> RemoteDirection.StartLong
        KeyAction.Up -> RemoteDirection.EndLong
    }

    fun keyInject(code: Int, direction: RemoteDirection): RemoteMessage =
        RemoteMessage(keyInject = RemoteKeyInject(code, direction.raw))

    /**
     * One batch edit that inserts [text] at the cursor (§7.5). `start` and `end` are the text's
     * length in UTF-16 code units, the unit of Android's text fields (and of a Kotlin `String`).
     */
    fun textEdit(text: String, counters: ImeCounters): List<RemoteMessage> {
        val length = text.codePointCount(0, text.length)
        if (length > Command.Limits.MAXIMUM_TEXT_LENGTH || text.toByteArray(Charsets.UTF_8).size > MAXIMUM_TEXT_BYTES) {
            throw TVError.Unsupported
        }
        if (text.isEmpty()) return emptyList()
        val cursor = text.length
        val edit = RemoteEditInfo(insert = 1, textFieldStatus = RemoteImeObject(start = cursor, end = cursor, value = text))
        val batch = RemoteImeBatchEdit(
            imeCounter = counters.imeCounter,
            fieldCounter = counters.fieldCounter,
            editInfo = mutableListOf(edit),
        )
        return listOf(RemoteMessage(imeBatchEdit = batch))
    }

    /**
     * The deep link when there is one; else the id when it is a link itself; else the Play Store
     * launch link for a package name, which many apps ignore since a 2026 Play change (§7.6).
     */
    fun appLink(id: String, deepLink: String?): RemoteMessage {
        val link = when {
            deepLink != null -> deepLink
            id.contains("://") -> id
            id.isEmpty() -> throw TVError.Unsupported
            else -> "market://launch?id=$id"
        }
        if (link.isEmpty() || link.toByteArray(Charsets.UTF_8).size > Command.Limits.MAXIMUM_IDENTIFIER_LENGTH) {
            throw TVError.Unsupported
        }
        return RemoteMessage(appLinkLaunchRequest = RemoteAppLinkLaunchRequest(link))
    }

    private fun requireFeature(feature: RemoteFeatures, features: RemoteFeatures) {
        if (feature !in features) throw TVError.Unsupported
    }
}
