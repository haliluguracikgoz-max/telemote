package app.telemote

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import app.telemote.approot.AppRoot

/**
 * The app's one activity. The launcher shows `Theme.Telemote.Starting` (the splash: the icon on
 * the background color, the system splash screen from Android 12) until the first frame; then the
 * app's theme and the Compose root take over, edge to edge. It is an AppCompat activity so that
 * the language picked for the app applies below Android 13 too (AppLocalesMetadataHolderService).
 */
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Telemote)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppRoot() }
    }
}
