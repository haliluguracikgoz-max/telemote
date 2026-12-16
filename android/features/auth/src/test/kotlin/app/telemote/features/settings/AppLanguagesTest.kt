package app.telemote.features.settings

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppLanguagesTest {
    @Test
    fun theAppSpeaksTheFirstSupportedLanguage() {
        assertEquals("tr", AppLanguages.resolved(listOf(Locale.forLanguageTag("tr-TR"))))
        assertEquals("fr", AppLanguages.resolved(listOf(Locale.GERMANY, Locale.forLanguageTag("fr-CA"), Locale.US)))
        assertEquals("ar", AppLanguages.resolved(listOf(Locale.forLanguageTag("ar-EG"))))
        assertEquals("en", AppLanguages.resolved(listOf(Locale.JAPAN)))
        assertEquals("en", AppLanguages.resolved(emptyList()))
    }

    @Test
    fun theAppsOwnChoiceComesBeforeThePhonesLanguages() {
        val phone = listOf(Locale.forLanguageTag("fr-FR"), Locale.US)

        assertEquals("fr", AppLanguages.shown(FakeLanguages(choice = null), phone))
        assertEquals("ar", AppLanguages.shown(FakeLanguages(choice = "ar"), phone))
        assertEquals("en", AppLanguages.shown(FakeLanguages(choice = null), listOf(Locale.GERMANY)))
    }

    @Test
    fun onlyTranslatedLanguagesAreChoices() {
        assertEquals("es", AppLanguages.supportedOrNull("ES"))
        assertNull(AppLanguages.supportedOrNull("de"))
        assertNull(AppLanguages.supportedOrNull(""))
    }

    @Test
    fun eachLanguageIsNamedInItself() {
        assertEquals("English", AppLanguages.endonym("en"))
        assertEquals("Français", AppLanguages.endonym("fr"))
        assertEquals("Español", AppLanguages.endonym("es"))
        assertEquals("Türkçe", AppLanguages.endonym("tr"))
        assertEquals("العربية", AppLanguages.endonym("ar"))
    }
}
