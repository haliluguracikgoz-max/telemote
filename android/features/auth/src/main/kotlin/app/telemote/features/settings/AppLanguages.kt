package app.telemote.features.settings

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

/**
 * The app's own language (per-app languages), as the settings screen's language list changes it.
 * The app passes [AppCompatLanguages]; tests use a fake.
 */
interface AppLanguageSetting {
    /** The chosen language ([AppLanguages.supported]), or null while the app follows the phone's language. */
    fun current(): String?

    /** Sets the app's language; null follows the phone's language again. */
    fun choose(language: String?)
}

/**
 * Per-app languages through AppCompat: Android 13 and later keep the choice in the system (it also
 * shows on the system's App languages page); earlier versions keep it in AppCompat's own storage
 * (the app's manifest turns on `autoStoreLocales`). The activity restarts in the new language.
 */
class AppCompatLanguages : AppLanguageSetting {
    override fun current(): String? {
        val locales = AppCompatDelegate.getApplicationLocales()
        if (locales.isEmpty) return null
        return locales[0]?.language?.let(AppLanguages::supportedOrNull)
    }

    override fun choose(language: String?) {
        val locales = language?.let(LocaleListCompat::forLanguageTags) ?: LocaleListCompat.getEmptyLocaleList()
        AppCompatDelegate.setApplicationLocales(locales)
    }
}

/** The languages Telemote is translated into, and their names. */
object AppLanguages {
    /** Language codes in the order the list shows them (`android/l10n`'s `locales_config.xml`). */
    val supported: List<String> = listOf("en", "fr", "es", "tr", "ar")

    /** [code] when the app is translated into it, else null. */
    fun supportedOrNull(code: String): String? = code.lowercase(Locale.ROOT).takeIf { it in supported }

    /**
     * The language the app shows its text in for the phone's [locales] (most preferred first): the
     * first one it is translated into, else English. Android picks resources the same way. This is
     * also the language of the sign-in email.
     */
    fun resolved(locales: List<Locale>): String =
        locales.firstNotNullOfOrNull { supportedOrNull(it.language) } ?: supported.first()

    /**
     * The language the app shows its text in now: the one chosen in the app ([setting]), else the
     * first of the phone's languages ([system], most preferred first) the app is translated into.
     */
    fun shown(setting: AppLanguageSetting, system: List<Locale> = defaultLocales()): String =
        setting.current() ?: resolved(system)

    /** The phone's languages, most preferred first. */
    private fun defaultLocales(): List<Locale> {
        val locales = LocaleListCompat.getDefault()
        return (0 until locales.size()).mapNotNull { locales[it] }
    }

    /** A language's own name, capitalized as that language does: "Français", "Türkçe", "العربية". */
    fun endonym(code: String): String {
        val locale = Locale.forLanguageTag(code)
        val name = locale.getDisplayLanguage(locale).ifEmpty { code }
        return name.replaceFirstChar { it.titlecase(locale) }
    }
}
