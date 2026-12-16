package app.telemote.designsystem

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher

/** Records the press changes and activations of the actions it makes, in order. */
internal class PressLog {
    val events = mutableListOf<String>()

    fun action(name: String, identifier: String? = null, label: String? = name): RemoteControlAction =
        RemoteControlAction(
            label = label,
            identifier = identifier,
            onPressChange = { isPressed -> events += if (isPressed) "$name:down" else "$name:up" },
            onActivate = { events += "$name:activate" },
        )

    /** The events of one complete tap on [name]. */
    fun tap(name: String): List<String> = listOf("$name:down", "$name:activate", "$name:up")
}

internal val isButton: SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
