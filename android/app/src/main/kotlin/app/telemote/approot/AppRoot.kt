package app.telemote.approot

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.TelemoteTheme

/**
 * The app's root, edge to edge in the Telemote theme: the update screen while this build is below
 * the server's minimum version, otherwise the screen of the current route (the routes join as the
 * feature modules land: sign-in, onboarding, pairing, the remote, the paywall).
 */
@Composable
fun AppRoot(model: AppModel, environment: AppEnvironment, modifier: Modifier = Modifier) {
    val state by model.state.collectAsStateWithLifecycle()
    TelemoteTheme {
        Box(modifier.fillMaxSize().background(TelemoteTheme.colors.background)) {
            if (state.requiresUpdate) {
                UpdateRequiredScreen(onUpdate = environment.openPlayListing)
            }
        }
    }
}
