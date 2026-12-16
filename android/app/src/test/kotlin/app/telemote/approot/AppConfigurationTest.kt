package app.telemote.approot

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A port of the iOS `AppConfigurationTests`, plus the Google Play links. */
class AppConfigurationTest {
    private fun configuration(
        apiBaseUrl: String = "https://api.telemote.help",
        supportEmail: String = "support@telemote.help",
        revenueCatApiKey: String = "",
        applicationId: String = "app.telemote",
        appVersion: String = "0.1.0",
        buildNumber: String = "7",
    ) = AppConfiguration.fromBuildValues(
        apiBaseUrl = apiBaseUrl,
        supportEmail = supportEmail,
        privacyUrl = "https://www.telemote.help/privacy/",
        termsUrl = "https://www.telemote.help/terms/",
        revenueCatApiKey = revenueCatApiKey,
        applicationId = applicationId,
        appName = "Telemote",
        appVersion = appVersion,
        buildNumber = buildNumber,
    )

    @Test
    fun readsTheBuildValues() {
        val configuration = configuration()
        assertEquals(URI("https://api.telemote.help"), configuration.apiBaseUrl)
        assertEquals(URI("https://www.telemote.help/privacy/"), configuration.privacyUrl)
        assertEquals(URI("https://www.telemote.help/terms/"), configuration.termsUrl)
        assertEquals(URI("mailto:support@telemote.help"), configuration.supportMailUri)
        assertEquals("0.1.0", configuration.appVersion)
        assertEquals("7", configuration.buildNumber)
    }

    @Test
    fun aMissingRevenueCatKeyMeansNoPurchases() {
        assertNull(configuration(revenueCatApiKey = "").revenueCatApiKey)
        assertNull(configuration(revenueCatApiKey = "   ").revenueCatApiKey)
        assertNull(configuration(revenueCatApiKey = "goog key with spaces").revenueCatApiKey)
        assertEquals("goog_AbCdEf123456", configuration(revenueCatApiKey = " goog_AbCdEf123456 ").revenueCatApiKey)
    }

    @Test
    fun onlyHttpsReachesTheBackend() {
        assertNull(configuration(apiBaseUrl = "http://api.telemote.help").apiBaseUrl)
        assertNull(configuration(apiBaseUrl = "ftp://api.telemote.help").apiBaseUrl)
        assertNull(configuration(apiBaseUrl = "api.telemote.help").apiBaseUrl)
        assertNull(configuration(apiBaseUrl = "").apiBaseUrl)
        assertNull(configuration(apiBaseUrl = "https://").apiBaseUrl)
        assertNull(configuration(apiBaseUrl = "https://exa mple.com").apiBaseUrl)
    }

    @Test
    fun plainHttpIsAllowedOnlyForALoopbackBackend() {
        assertEquals(URI("http://localhost:3000"), AppConfiguration.webUrl("http://localhost:3000"))
        assertEquals(URI("http://127.0.0.1:3000"), AppConfiguration.webUrl("http://127.0.0.1:3000"))
        assertNull(AppConfiguration.webUrl("http://192.168.1.10:3000"))
        assertNull(AppConfiguration.webUrl("http://10.0.2.2:3000"))
    }

    @Test
    fun onlyAPlainAddressBecomesAMailLink() {
        assertTrue(AppConfiguration.isPlainEmailAddress("support@telemote.help"))
        assertFalse(AppConfiguration.isPlainEmailAddress("support@telemote"))
        assertFalse(AppConfiguration.isPlainEmailAddress("@telemote.help"))
        assertFalse(AppConfiguration.isPlainEmailAddress("a@b@telemote.help"))
        assertFalse(AppConfiguration.isPlainEmailAddress("support@telemote.help."))
        assertFalse(AppConfiguration.isPlainEmailAddress("support@.telemote.help"))
        assertFalse(AppConfiguration.isPlainEmailAddress("sup port@telemote.help"))
        assertFalse(AppConfiguration.isPlainEmailAddress("support@telemote.help?subject=x"))
        assertNull(configuration(supportEmail = "not an address").supportMailUri)
        assertNull(configuration(supportEmail = "").supportMailUri)
    }

    @Test
    fun theGooglePlayLinksNameThePackage() {
        val configuration = configuration()
        assertEquals(URI("https://play.google.com/store/apps/details?id=app.telemote"), configuration.playListingUrl)
        assertEquals(URI("market://details?id=app.telemote"), configuration.playStoreAppUri)
    }

    @Test
    fun anOddApplicationIdHasNoPlayLinks() {
        val configuration = configuration(applicationId = "app telemote&x=1")
        assertNull(configuration.playListingUrl)
        assertNull(configuration.playStoreAppUri)
        assertFalse(AppConfiguration.isPackageName("telemote"))
        assertTrue(AppConfiguration.isPackageName("app.telemote"))
    }

    @Test
    fun missingVersionsReadAsZero() {
        val configuration = configuration(appVersion = " ", buildNumber = "")
        assertEquals("0", configuration.appVersion)
        assertEquals("0", configuration.buildNumber)
    }
}
