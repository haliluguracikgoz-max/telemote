package app.telemote.backend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ConfigurationTest {
    @Test
    fun readsTheBuildConfig() {
        val configuration = checkNotNull(BackendConfiguration.fromBuild(" https://api-production.example.app ", "0.1.0", "7"))

        assertEquals("https://api-production.example.app", configuration.baseUrl)
        assertEquals("0.1.0", configuration.appVersion)
        assertEquals("7", configuration.build)
        assertEquals("android", configuration.platform)
    }

    @Test
    fun aMissingVersionIsZero() {
        val configuration = checkNotNull(BackendConfiguration.fromBuild("https://api.example.app", " ", null))

        assertEquals("0", configuration.appVersion)
        assertEquals("0", configuration.build)
    }

    @Test
    fun rejectsUnsafeBaseUrls() {
        val unsafe = listOf(
            "\$(API_BASE_URL)", "", " ", "http://api.example.app", "ftp://api.example.app", "https://",
            "https://a.app/?x=1", "https://a.app/#top", "api.example.app", "http://10.0.2.2:3000",
        )
        for (text in unsafe) {
            assertNull(text, BackendConfiguration.fromBuild(text, "0.1.0", "7"))
        }
        assertNull(BackendConfiguration.fromBuild(null, "0.1.0", "7"))
    }

    @Test
    fun allowsPlainHttpOnlyToThisMachine() {
        for (text in listOf("http://localhost:3000", "http://127.0.0.1:3000", "http://[::1]:3000", "https://a.app/prefix/")) {
            assertNotNull(text, BackendConfiguration.fromBuild(text, "0.1.0", "7"))
        }
    }

    @Test
    fun anUnsafeBaseUrlFailsEveryRequest() = backendTest {
        val configuration = BackendConfiguration("http://api.example.app", "1.2.3", "45")
        val client = BackendClient(configuration, InMemoryTokenStore(Fixture.session()), Fixture.clock)

        assertEquals(BackendError.InvalidConfiguration, backendError { client.startEmailSignIn("a@b.co", null) })
        assertEquals(BackendError.InvalidConfiguration, backendError { client.remoteConfig() })
        assertEquals(BackendError.InvalidConfiguration, backendError { client.currentUser() })
    }
}
