// Ported from ios/Packages/Features/Sources/RemoteFeature/RemoteSource.swift.
package app.telemote.features.remote

import app.telemote.core.Capability
import app.telemote.core.RemoteKey
import app.telemote.core.TVInput

/**
 * What the remote's Source key does on a TV (#27), from the keys it accepts and the capabilities it
 * reports.
 */
sealed interface SourceButton {
    /**
     * Sends the TV's own Source key ([RemoteKey.Input]), and the remote stays as it is. What the TV
     * shows then is up to the TV (Samsung, by year: its source list, its connected devices, or the next
     * input); the user answers it on the TV with the D-pad and OK.
     */
    data object Key : SourceButton

    /**
     * Shows the TV's inputs to switch to ([Capability.InputList] and [Capability.InputSwitch]).
     * [hasSourceKey]: the TV also has a Source key, which the list offers to press (LG, the Demo TV).
     */
    data class InputList(val hasSourceKey: Boolean) : SourceButton

    /** Pressing the key shows the TV's inputs ([RemoteScreenState.inputPicker]). */
    val listsInputs: Boolean get() = this is InputList

    companion object {
        /**
         * The Source key of a TV with these keys and capabilities, or null when the TV can neither
         * list and switch its inputs nor take a Source key (Roku players, Android TV).
         */
        fun of(keys: Set<RemoteKey>, capabilities: Set<Capability>): SourceButton? = when {
            capabilities.containsAll(listOf(Capability.InputList, Capability.InputSwitch)) ->
                InputList(hasSourceKey = RemoteKey.Input in keys)
            RemoteKey.Input in keys -> Key
            else -> null
        }
    }
}

/** The Source list while it shows (#27): the TV's inputs to switch to. */
data class InputPicker(
    val content: Content,
    /** The TV also has a Source key: the list offers to press it, and the TV takes it from there. */
    val offersSourceKey: Boolean,
) {
    sealed interface Content {
        /** Waiting for the TV's inputs. */
        data object Loading : Content

        /** The TV's inputs in its own order; empty when it reported none. */
        data class Inputs(val inputs: List<TVInput>) : Content

        /** The inputs could not be loaded: why, then Try Again ([RemoteViewModel.reloadInputs]). */
        data class Failed(val issue: RemoteIssue) : Content
    }

    companion object {
        /**
         * The inputs worth a row: each id once, and none without an id or a name. TVs name their
         * inputs, and a nameless row could not be told apart from the others.
         */
        fun listing(inputs: List<TVInput>): List<TVInput> {
            val seen = HashSet<String>()
            return inputs.filter { input -> input.id.isNotEmpty() && input.name.isNotBlank() && seen.add(input.id) }
        }
    }
}
