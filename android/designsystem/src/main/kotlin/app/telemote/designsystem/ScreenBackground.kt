package app.telemote.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo

/**
 * The screen background color (`TelemoteTheme.colors.background`) behind the content, like iOS's
 * `screenBackground()`. Put it on a screen's root, before any insets padding, so the color also runs
 * under the system bars: `Modifier.fillMaxSize().screenBackground()`. It follows the light or dark
 * theme. Inside the app's Scaffold the container already has this color.
 */
fun Modifier.screenBackground(): Modifier = this then ScreenBackgroundElement

private object ScreenBackgroundElement : ModifierNodeElement<ScreenBackgroundNode>() {
    override fun create(): ScreenBackgroundNode = ScreenBackgroundNode()

    override fun update(node: ScreenBackgroundNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "screenBackground"
    }

    override fun hashCode(): Int = System.identityHashCode(this)

    override fun equals(other: Any?): Boolean = other === this
}

// Reading the theme in draw: a theme change redraws the node without recreating it.
private class ScreenBackgroundNode : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    override fun ContentDrawScope.draw() {
        drawRect(currentValueOf(LocalTelemoteColors).background)
        drawContent()
    }
}
