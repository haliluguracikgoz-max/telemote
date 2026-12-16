package app.telemote

import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import app.telemote.approot.AppModel
import app.telemote.approot.AppRoot
import app.telemote.platform.ProcessForeground

/**
 * The app's one activity. The launcher shows `Theme.Telemote.Starting` (the splash: the icon on
 * the background color, the system splash screen from Android 12) until the state kept on this
 * device is loaded, so the first frame is already the right screen; then the Compose root draws
 * edge to edge. It is an AppCompat activity so that the language picked for the app applies below
 * Android 13 too (AppLocalesMetadataHolderService).
 */
class MainActivity : AppCompatActivity() {
    private val model: AppModel by viewModels { AppModel.factory(appEnvironment, ProcessForeground::events) }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Telemote)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        holdTheSplashScreenUntilReady()
        val environment = appEnvironment
        setContent { AppRoot(model, environment) }
    }

    /** Skips frames (the splash screen stays) until the model has loaded what this device keeps. */
    private fun holdTheSplashScreenUntilReady() {
        val content: View = findViewById(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (!model.state.value.isReady) return false
                    content.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            },
        )
    }
}
