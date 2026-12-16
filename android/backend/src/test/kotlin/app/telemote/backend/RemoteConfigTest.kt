package app.telemote.backend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteConfigTest {
    /** The documented shape, plus retired (`freeTier`, `paywall`) and unknown keys. */
    private val document = """{"minimumAppVersion":"0.1.0","freeWindowHours":24,"freeTier":{"maxTVs":1},""" +
        """"paywall":{"placement":"after_first_session"},""" +
        """"killSwitches":{"samsung":false,"lg":true,"newBrand":false},""" +
        """"features":{"aiAssistant":true,"casting":false,"mirroring":"yes"},"future":{"x":1}}"""

    @Test
    fun decodesLenientlyAndRevalidatesWithTheEtag() = backendTest {
        FakeServer { request ->
            if (request.headers["If-None-Match"] == "\"v1\"") {
                Fixture.response(304, headers = mapOf("ETag" to "\"v1\""))
            } else {
                Fixture.response(200, document, mapOf("ETag" to "\"v1\""))
            }
        }.use { server ->
            val client = server.client()

            val first = client.remoteConfig()

            assertEquals("\"v1\"", first.etag)
            assertEquals("0.1.0", first.config.minimumAppVersion)
            assertEquals(24, first.config.freeWindowHours)
            assertTrue(first.config.isKillSwitchOn("lg"))
            assertFalse(first.config.isKillSwitchOn("samsung"))
            assertFalse(first.config.isKillSwitchOn("unknown"))
            assertTrue(first.config.isFeatureEnabled("aiAssistant"))
            assertFalse(first.config.isFeatureEnabled("mirroring"))
            val request = server.requests.first()
            assertEquals("GET", request.method)
            assertEquals("/v1/config", request.url.encodedPath)
            assertEquals(listOf("platform", "appVersion"), request.url.queryParameterNames.toList())
            assertEquals("android", request.url.queryParameter("platform"))
            assertEquals("1.2.3", request.url.queryParameter("appVersion"))
            assertNull(request.headers["Authorization"])
            assertNull(request.headers["If-None-Match"])

            val second = client.remoteConfig(previous = first)

            assertEquals(first, second)
            assertEquals("\"v1\"", server.requests.last().headers["If-None-Match"])
        }
    }

    @Test
    fun notModifiedWithoutASnapshotIsAServerError() = backendTest {
        FakeServer { Fixture.response(304) }.use { server ->
            assertEquals(BackendError.Server(status = 304), backendError { server.client().remoteConfig() })
        }
    }

    @Test
    fun aConfigThatIsNotAnObjectIsAnInvalidResponse() = backendTest {
        for (body in listOf("[]", "", "<html>", "\"text\"")) {
            FakeServer { Fixture.response(200, body) }.use { server ->
                assertEquals(body, BackendError.InvalidResponse, backendError { server.client().remoteConfig() })
            }
        }
    }

    @Test
    fun aMissingDocumentFallsBackToDefaults() {
        val config = checkNotNull(RemoteConfig.fromJson("{}"))

        assertEquals(RemoteConfig(), config)
        assertFalse(config.requiresUpdate("0.1.0"))
        assertNull(RemoteConfig.fromJson("[]"))
        assertNull(RemoteConfig.fromJson("{"))
    }

    @Test
    fun valuesOfTheWrongTypeAreSkipped() {
        val json = """{"minimumAppVersion":2,"killSwitches":{"lg":"true","roku":1,"samsung":true},"features":[true]}"""

        val config = checkNotNull(RemoteConfig.fromJson(json))

        assertEquals("0", config.minimumAppVersion)
        assertEquals(mapOf("samsung" to true), config.killSwitches)
        assertEquals(emptyMap<String, Boolean>(), config.features)
    }

    @Test
    fun anInvalidFreeWindowIsDropped() {
        val invalidHours = listOf(
            """{"freeWindowHours":721}""",
            """{"freeWindowHours":-1}""",
            """{"freeWindowHours":"24"}""",
            """{"freeWindowHours":24.5}""",
            """{"freeWindowHours":null}""",
            """{"freeWindowHours":99999999999}""",
        )
        for (json in invalidHours) {
            assertNull(json, checkNotNull(RemoteConfig.fromJson(json)).freeWindowHours)
        }
    }

    @Test
    fun theFreeWindowRangeIsInclusive() {
        assertEquals(0, RemoteConfig.fromJson("""{"freeWindowHours":0}""")?.freeWindowHours)
        assertEquals(720, RemoteConfig.fromJson("""{"freeWindowHours":720}""")?.freeWindowHours)
    }

    @Test
    fun snapshotsRoundTripThroughJson() {
        val config = RemoteConfig(
            minimumAppVersion = "0.2.0",
            freeWindowHours = 24,
            killSwitches = mapOf("lg" to true, "samsung" to false),
            features = mapOf("casting" to true),
        )
        for (snapshot in listOf(RemoteConfigSnapshot(config, "abc"), RemoteConfigSnapshot(RemoteConfig(), null))) {
            assertEquals(snapshot, RemoteConfigSnapshot.fromJson(snapshot.toJson()))
        }
        assertEquals(config, RemoteConfig.fromJson(config.toJson()))
        assertNull(RemoteConfigSnapshot.fromJson("""{"etag":"abc"}"""))
        assertNull(RemoteConfigSnapshot.fromJson("garbage"))
    }

    @Test
    fun appVersionsCompareNumerically() {
        assertEquals(AppVersion.parse("0.1.0"), AppVersion.parse("0.1"))
        assertEquals(AppVersion.parse("1"), AppVersion.parse("1.0.0"))
        val older = checkNotNull(AppVersion.parse("0.9.9"))
        val newer = checkNotNull(AppVersion.parse("0.10"))
        assertTrue(older < newer)
        for (text in listOf("1.a", "1.2.3.4", "", "1..2", "-1", "1.2.", "1234567890", "١.٢", "+1")) {
            assertNull(text, AppVersion.parse(text))
        }
        assertEquals("999999999.0.0", AppVersion.parse("999999999").toString())
        assertTrue(RemoteConfig(minimumAppVersion = "0.2.0").requiresUpdate("0.1.9"))
        assertFalse(RemoteConfig(minimumAppVersion = "0.2.0").requiresUpdate("0.2"))
        assertFalse(RemoteConfig(minimumAppVersion = "garbage").requiresUpdate("0.1"))
        assertFalse(RemoteConfig(minimumAppVersion = "0.2.0").requiresUpdate("garbage"))
    }
}
