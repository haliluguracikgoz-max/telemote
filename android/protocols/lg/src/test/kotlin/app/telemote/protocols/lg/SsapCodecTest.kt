// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/SSAPCodecTests.swift.
package app.telemote.protocols.lg

import app.telemote.core.TVError
import app.telemote.protocols.support.JsonValue
import app.telemote.transport.testing.FixtureJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class SsapCodecTest {
    @Test
    fun decodesEveryTVFrameInTheFixtures() {
        val frames = mainFrames("tv")
        assertTrue(frames.size >= 120)
        for ((label, frame) in frames) {
            val inbound = SsapCodec.decode(frame.jsonText)
            assertEquals(frame["type"]?.stringValue, kind(inbound), label)
            assertEquals(idText(frame["id"]), inbound.testId, label)
        }
    }

    @Test
    fun encodesHelloAndRegisterLikeTheFixtures() {
        val hello = FixtureJson.parse(SsapCodec.hello(LgLink.HELLO_ID))
        assertEquals(LgFixtures.request("handshake.json", "hello.webos26"), hello)
        val prompt = FixtureJson.parse(SsapCodec.register(LgLink.REGISTER_ID, clientKey = null))
        assertEquals(LgFixtures.request("handshake.json", "register.prompt-accepted"), prompt)
        val reuse = FixtureJson.parse(SsapCodec.register(LgLink.REGISTER_ID, LgFixtures.CLIENT_KEY))
        assertEquals(LgFixtures.request("handshake.json", "register.client-key-reuse"), reuse)
    }

    @Test
    fun registersWithTheUnsignedManifest() {
        val manifest = LgFixtures.file("manifest.json")["manifest"] ?: fail("a manifest")
        val frame = FixtureJson.parse(SsapCodec.register(LgLink.REGISTER_ID, clientKey = null)) ?: fail("a frame")
        assertEquals(manifest, frame["payload"]?.get("manifest"))
        assertNull(manifest["signed"])
        assertNull(manifest["signatures"])
    }

    @Test
    fun encodesEveryFixtureRequest() {
        val requests = mainFrames("client").filter { it.second["type"]?.stringValue in setOf("request", "subscribe") }
        assertTrue(requests.size >= 70)
        for ((label, frame) in requests) {
            // Captures from other clients have numeric ids; ours are always text.
            val id = idText(frame["id"]) ?: fail(label)
            val uri = frame["uri"]?.stringValue ?: fail(label)
            val payload = frame.payloadObject()
            val text = if (frame["type"]?.stringValue == "subscribe") {
                SsapCodec.subscribe(id, uri, payload)
            } else {
                SsapCodec.request(id, uri, payload)
            }
            val encoded = FixtureJson.parse(text) ?: fail(label)
            assertEquals(frame.removing("id"), encoded.removing("id"), label)
            assertEquals(id, encoded["id"]?.stringValue, label)
        }
    }

    @Test
    fun encodesUnsubscribeWithoutPayload() {
        val fixture = LgFixtures.frames("subscriptions.json", "volume.updates", "client")
            .firstOrNull { it["type"]?.stringValue == "unsubscribe" } ?: fail("an unsubscribe frame")
        assertEquals(fixture, FixtureJson.parse(SsapCodec.unsubscribe("90", LgUri.GET_VOLUME)))
    }

    @Test
    fun readsTheHelloOfEachProfile() {
        val webOs26 = LgHelloInfo.from(LgFixtures.replyPayload("handshake.json", "hello.webos26"))
        assertEquals(LgFixtures.DEVICE_UUID, webOs26.deviceUuid)
        assertEquals(11, webOs26.releaseMajor)
        assertEquals(6, LgHelloInfo.from(LgFixtures.replyPayload("handshake.json", "hello.webos6")).releaseMajor)
        assertEquals(4, LgHelloInfo.from(LgFixtures.replyPayload("handshake.json", "hello.legacy")).releaseMajor)
        assertEquals(LgHelloInfo.from(emptyMap()), LgHelloInfo.from(payload("""{"deviceOSReleaseVersion":"beta"}""")))
    }

    @Test
    fun splitsErrorStrings() {
        val prevent = error("400.prevent-registering")
        assertEquals(400, prevent.code)
        assertEquals("prevent registering your device with TV", prevent.message)
        val permissions = error("401.insufficient-permissions")
        assertEquals(401, permissions.code)
        assertFalse(permissions.isNotRegistered)
        assertEquals(TVError.Unsupported, permissions.requestFailure)
        val notRegistered = error("401.not-registered")
        assertTrue(notRegistered.isNotRegistered)
        assertEquals(TVError.Unreachable, notRegistered.requestFailure)
        assertEquals("cancelled", error("403.cancelled").message)
        assertEquals(403, error("403.blacklisted").code)
        assertEquals(TVError.Unsupported, error("404.no-such-service").requestFailure)
        val details = error("500.application-error.details")
        assertEquals(500, details.code)
        assertEquals("-102", details.serviceErrorCode)
        assertEquals(TVError.ProtocolViolation("SSAP request failed"), details.requestFailure)
        assertEquals("-1", error("500.application-error.numeric-code").serviceErrorCode)
        assertNull(SsapError.parse("").code)
        assertEquals("cancelled", SsapError.parse("cancelled").message)
        assertNull(SsapError.parse("999 odd").code)
        assertEquals(256, SsapError.parse("x".repeat(1_000)).message.length)
    }

    @Test
    fun numericIdsBecomeText() {
        val notRegistered = SsapCodec.decode(LgFixtures.reply("errors.json", "401.not-registered").jsonText)
        assertEquals("0", notRegistered.testId)
        val push = LgFixtures.reply("ssap-audio.json", "getVolume.setVolume-push-capture")
        assertEquals("5", SsapCodec.decode(push.jsonText).testId)
        assertThrows<TVError> { SsapCodec.decode("""{"type":"response","id":1.5,"payload":{}}""") }
        val long = "7".repeat(65)
        assertThrows<TVError> { SsapCodec.decode("""{"type":"response","id":"$long","payload":{}}""") }
    }

    @Test
    fun outcomesFollowReturnValue() {
        val failed = SsapCodec.decode(LgFixtures.reply("errors.json", "response.returnValue-false").jsonText)
        val failure = failed.outcome as? SsapOutcome.Failure ?: fail("returnValue false is a failure")
        assertEquals(JsonValue.Str("example failure"), failure.error.payload["errorText"])
        val ok = SsapCodec.decode("""{"type":"response","id":"3","payload":{"returnValue":true}}""")
        assertEquals(SsapOutcome.Success(mapOf("returnValue" to JsonValue.Bool(true))), ok.outcome)
        val reuse = LgFixtures.reply("handshake.json", "register.client-key-reuse")
        val registered = SsapCodec.decode(reuse.jsonText)
        assertEquals(SsapOutcome.Success(mapOf("client-key" to JsonValue.Str(LgFixtures.CLIENT_KEY))), registered.outcome)
        val withoutId = SsapCodec.decode(LgFixtures.reply("errors.json", "error.without-id").jsonText)
        assertNull(withoutId.testId)
        assertEquals("error", kind(withoutId))
        assertEquals(SsapInbound.Ignored, SsapCodec.decode("""{"type":"response","payload":{}}"""))
        assertEquals(SsapInbound.Ignored, SsapCodec.decode("""{"type":"pong","id":"1"}"""))
    }

    private fun error(name: String): SsapError {
        val inbound = SsapCodec.decode(LgFixtures.reply("errors.json", name).jsonText)
        return (inbound as? SsapInbound.Error)?.error ?: fail("$name is not an error frame")
    }

    companion object {
        /** Fixture files with frames on the main socket. */
        val FRAME_FILES = listOf(
            "handshake.json",
            "ssap-apps.json",
            "ssap-audio.json",
            "ssap-ime.json",
            "ssap-power.json",
            "ssap-system.json",
            "ssap-tv.json",
            "pointer.json",
            "subscriptions.json",
            "errors.json",
        )

        /** Every frame one side sent on the main socket in the fixtures, labelled with its case. */
        fun mainFrames(side: String): List<Pair<String, FixtureJson>> = FRAME_FILES.flatMap { file ->
            LgFixtures.cases(file).flatMap { fixtureCase ->
                val name = fixtureCase["name"]?.stringValue ?: "?"
                fixtureCase["steps"]?.arrayValue.orEmpty().mapNotNull { step ->
                    val frame = step["json"]
                    val onMain = (step["on"]?.stringValue ?: "main") == "main"
                    if (step["from"]?.stringValue == side && onMain && frame != null) "$file: $name" to frame else null
                }
            }
        }

        fun kind(inbound: SsapInbound): String = when (inbound) {
            is SsapInbound.Hello -> "hello"
            is SsapInbound.Response -> "response"
            is SsapInbound.Registered -> "registered"
            is SsapInbound.Error -> "error"
            is SsapInbound.Invalid -> "invalid"
            SsapInbound.Ignored -> "ignored"
        }

        /** A fixture id as the codec reports it: numbers become their decimal text. */
        fun idText(value: FixtureJson?): String? = value?.stringValue ?: value?.intValue?.toString()
    }
}
