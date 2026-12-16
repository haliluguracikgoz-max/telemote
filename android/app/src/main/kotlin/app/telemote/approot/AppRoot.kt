package app.telemote.approot

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.telemote.designsystem.generated.Tokens

/**
 * The app's root: the screen of the current route, edge to edge on the app background. The
 * screens join as the feature modules land (sign-in, onboarding, pairing, the remote, the paywall).
 */
@Composable
fun AppRoot(modifier: Modifier = Modifier) {
    val background = Tokens.Color.background
    val color = Color(if (isSystemInDarkTheme()) background.dark else background.light)
    Box(modifier.fillMaxSize().background(color))
}
