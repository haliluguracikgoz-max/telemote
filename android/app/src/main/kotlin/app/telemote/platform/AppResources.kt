package app.telemote.platform

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate

/** The app's resources in the language the user sees, for text made outside a screen. */
object AppResources {
    /**
     * [context]'s resources in the language chosen for the app (per-app languages), or the phone's
     * when none is chosen. The application context keeps the phone's language below Android 13, so
     * text it reads (the Demo TV's name) would not follow a language picked in the app.
     */
    fun localized(context: Context): Resources {
        val chosen = AppCompatDelegate.getApplicationLocales()
        if (chosen.isEmpty) return context.resources
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocales(LocaleList.forLanguageTags(chosen.toLanguageTags()))
        return context.createConfigurationContext(configuration).resources
    }
}
