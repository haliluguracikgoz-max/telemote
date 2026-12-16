package app.telemote.approot

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.telemote.BuildConfig
import app.telemote.appEnvironment
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

/** The composition root of the running app. */
@RunWith(AndroidJUnit4::class)
class AppEnvironmentTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun readsTheConfigurationFromTheBuild() {
        val configuration = AppEnvironment.live(context).configuration
        assertEquals(URI("https://api.telemote.help"), configuration.apiBaseUrl)
        assertEquals(URI("https://www.telemote.help/privacy/"), configuration.privacyUrl)
        assertEquals(URI("https://www.telemote.help/terms/"), configuration.termsUrl)
        assertEquals(URI("mailto:support@telemote.help"), configuration.supportMailUri)
        assertEquals("app.telemote", configuration.applicationId)
        assertEquals("Telemote", configuration.appName)
        assertEquals(BuildConfig.VERSION_NAME, configuration.appVersion)
        assertEquals(URI("market://details?id=app.telemote"), configuration.playStoreAppUri)
        if (BuildConfig.REVENUECAT_API_KEY.isEmpty()) {
            // A build without the key (local, CI) still starts; purchases are unavailable.
            assertNull(configuration.revenueCatApiKey)
        }
    }

    @Test
    fun theProcessHasOneEnvironment() {
        assertSame(context.appEnvironment, context.appEnvironment)
    }
}
