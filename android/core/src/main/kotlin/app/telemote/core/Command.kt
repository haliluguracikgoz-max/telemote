// CEO contract (ADR 0005), ported from ios/Packages/RemoteCore/Sources/RemoteCore/Command.swift.
// Propose changes through the CEO session.
package app.telemote.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * One thing to tell a TV. Remote buttons, macros, widgets, shortcuts and the AI assistant all
 * produce commands; adapters execute them with [TVController.perform]. Serialized with a `type`
 * discriminator, as on iOS. Construction enforces [Limits], so a damaged macro or sync record
 * cannot flood a TV (decoding such a record fails).
 */
@Serializable
sealed interface Command {
    @Serializable
    @SerialName("key")
    data class Key(val key: RemoteKey, val action: KeyAction = KeyAction.Tap) : Command

    /** Inserts text into the TV's focused field. */
    @Serializable
    @SerialName("text")
    data class Text(val text: String) : Command {
        init {
            require(text.codePointCount(0, text.length) <= Limits.MAXIMUM_TEXT_LENGTH) { "Text too long" }
        }
    }

    /** Deletes characters before the cursor. */
    @Serializable
    @SerialName("deleteBackward")
    data class DeleteBackward(val count: Int) : Command {
        init {
            require(count in 1..Limits.MAXIMUM_DELETE_COUNT) { "Bad count" }
        }
    }

    /** Submits the TV's focused field (Enter / Done). */
    @Serializable
    @SerialName("submitText")
    data object SubmitText : Command

    /** Sets the volume level, 0..100. */
    @Serializable
    @SerialName("setVolume")
    data class SetVolume(val level: Int) : Command {
        init {
            require(level in 0..100) { "Bad level" }
        }
    }

    @Serializable
    @SerialName("setMute")
    data class SetMute(val muted: Boolean) : Command

    /** Launches an app, optionally with a deep link or content id the app understands. */
    @Serializable
    @SerialName("launchApp")
    data class LaunchApp(val id: String, val deepLink: String? = null) : Command {
        init {
            requireIdentifier(id)
            require(deepLink == null || deepLink.length <= Limits.MAXIMUM_IDENTIFIER_LENGTH) { "Bad link" }
        }
    }

    @Serializable
    @SerialName("switchInput")
    data class SwitchInput(val id: String) : Command {
        init {
            requireIdentifier(id)
        }
    }

    @Serializable
    @SerialName("openChannel")
    data class OpenChannel(val id: String) : Command {
        init {
            requireIdentifier(id)
        }
    }

    @Serializable
    @SerialName("powerOn")
    data object PowerOn : Command

    @Serializable
    @SerialName("powerOff")
    data object PowerOff : Command

    @Serializable
    @SerialName("screenOff")
    data object ScreenOff : Command

    /** Moves the pointer by a relative amount in points (LG pointer socket). */
    @Serializable
    @SerialName("pointerMove")
    data class PointerMove(val dx: Double, val dy: Double) : Command {
        init {
            requireDelta(dx)
            requireDelta(dy)
        }
    }

    @Serializable
    @SerialName("pointerClick")
    data object PointerClick : Command

    @Serializable
    @SerialName("pointerScroll")
    data class PointerScroll(val dx: Double, val dy: Double) : Command {
        init {
            requireDelta(dx)
            requireDelta(dy)
        }
    }

    /** Limits enforced at construction (and so when decoding). */
    object Limits {
        const val MAXIMUM_TEXT_LENGTH: Int = 1_000
        const val MAXIMUM_DELETE_COUNT: Int = 1_000
        const val MAXIMUM_IDENTIFIER_LENGTH: Int = 2_048
        const val MAXIMUM_POINTER_DELTA: Double = 10_000.0
    }
}

private fun requireIdentifier(id: String) {
    require(id.isNotEmpty() && id.length <= Command.Limits.MAXIMUM_IDENTIFIER_LENGTH) { "Bad identifier" }
}

private fun requireDelta(value: Double) {
    require(value.isFinite() && kotlin.math.abs(value) <= Command.Limits.MAXIMUM_POINTER_DELTA) { "Bad delta" }
}

/**
 * A macro (scene): commands run in order with optional pauses, such as "Movie night": power on,
 * HDMI 2, volume 15, launch an app.
 */
@Serializable
data class CommandPlan(val steps: List<Step>) {
    init {
        require(steps.size <= MAXIMUM_STEPS) { "Too many steps" }
    }

    @Serializable
    data class Step(
        val command: Command,
        /** Pause after this step, in milliseconds. */
        val delayAfterMilliseconds: Int = 0,
    ) {
        init {
            require(delayAfterMilliseconds in 0..MAXIMUM_DELAY_MILLISECONDS) { "Bad delay" }
        }
    }

    companion object {
        const val MAXIMUM_STEPS: Int = 50
        const val MAXIMUM_DELAY_MILLISECONDS: Int = 60_000
    }
}
