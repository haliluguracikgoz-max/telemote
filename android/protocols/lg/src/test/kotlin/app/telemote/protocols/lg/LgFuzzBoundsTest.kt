// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGFuzzTests+Bounds.swift.
package app.telemote.protocols.lg

import app.telemote.core.Bytes
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.MacAddress
import app.telemote.core.RemoteKey
import app.telemote.core.TVApp
import app.telemote.core.TVChannel
import app.telemote.core.TVError
import app.telemote.core.TVInput
import app.telemote.protocols.support.JsonValue
import app.telemote.transport.WebSocketMessage
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * The bounds every parser of TV data keeps ([LgBounds.brokenBounds], used by the structural fuzzing),
 * and inputs at and past each cap: long lists and texts, frames at the 8 MiB limit, mutated icon
 * URLs, and frames the controller ignores.
 */
internal class LgFuzzBoundsTest {
    /** Lists longer than any TV sends: each parser keeps its cap and the first entries. */
    @Test
    fun longListsAreCapped() {
        val name = JsonValue.Str("N".repeat(300))
        val points = LgBounds.list(LgLaunchPoints.MAXIMUM_COUNT * 2) {
            JsonValue.Obj(mapOf("id" to JsonValue.Str("app.$it"), "title" to name))
        }
        val apps = LgLaunchPoints.apps(mapOf("launchPoints" to points), LgFixtures.TV_HOST) ?: fail("apps")
        assertEquals(LgLaunchPoints.MAXIMUM_COUNT, apps.size)
        assertEquals("app.0", apps.first().id)
        assertTrue(apps.all { LgText.characterCount(it.name) == LgText.MAXIMUM_NAME_LENGTH })

        val devices = LgBounds.list(LgInputs.MAXIMUM_COUNT * 2) {
            JsonValue.Obj(mapOf("id" to JsonValue.Str("HDMI_$it"), "label" to name))
        }
        val inputs = LgInputs.inputs(mapOf("devices" to devices)) ?: fail("inputs")
        assertEquals(LgInputs.MAXIMUM_COUNT, inputs.size)
        assertTrue(inputs.all { LgText.characterCount(it.name) == LgText.MAXIMUM_NAME_LENGTH })

        val rows = LgBounds.list(LgChannels.MAXIMUM_COUNT + 1_000) {
            JsonValue.Obj(mapOf("channelId" to JsonValue.Str("ch.$it"), "channelName" to JsonValue.Str("C$it")))
        }
        val channels = LgChannels.channels(mapOf("channelList" to rows)) ?: fail("channels")
        assertEquals(LgChannels.MAXIMUM_COUNT, channels.size)
        assertEquals("C${LgChannels.MAXIMUM_COUNT - 1}", channels.last().name)

        val services = LgBounds.list(1_000) { JsonValue.Obj(mapOf("name" to JsonValue.Str("service.$it"))) }
        assertEquals(256, LgServices.names(mapOf("services" to services)).size)
    }

    /** Texts longer than any TV sends: cut to their caps or refused. */
    @Test
    fun longTextsAreCappedOrRefused() {
        val long = "7".repeat(5_000)
        val host = LgFixtures.TV_HOST
        assertEquals(SsapError.MAXIMUM_MESSAGE_LENGTH, LgText.characterCount(SsapError.parse("500 $long").message))
        assertEquals(SsapError.MAXIMUM_MESSAGE_LENGTH, LgText.characterCount(SsapError.parse(long).message))
        assertNull(LgPowerState.parse(mapOf("state" to JsonValue.Str(long))))
        val processing = mapOf("state" to JsonValue.Str("Active"), "processing" to JsonValue.Str(long))
        assertEquals(64, LgPowerState.parse(processing)?.processing?.let { LgText.characterCount(it) })
        assertNotNull(LgText.identifier("a".repeat(LgText.MAXIMUM_IDENTIFIER_BYTES)))
        assertNull(LgText.identifier("a".repeat(LgText.MAXIMUM_IDENTIFIER_BYTES + 1)))
        assertThrows<TVError> { LgClientKey.parse(mapOf("client-key" to JsonValue.Str(long))) }
        assertNull(LgHelloInfo.majorVersion("$long.0"))
        val path = "wss://$host:3001/resources/$long/netinput.pointer.sock"
        assertNull(LgPointerSocket.url(path, host, LgFuzz.MAIN))
        assertNull(LgIcons.url("http://$host:3000/$long.png", host))
        val network = mapOf("wiredInfo" to JsonValue.Obj(mapOf("macAddress" to JsonValue.Str("a8:23:fe:01:02:03 $long"))))
        assertTrue(LgNetworkInfo.macAddresses(network).isEmpty())
    }

    /**
     * An app or input without a usable title or label is named by its id, cleaned like any name.
     * With neither a displayable title nor a displayable id it is left out.
     */
    @Test
    fun namesFromIdsAreCleaned() {
        val spoofed = "‮gnp.exe app"
        val long = "i".repeat(300)
        val points = JsonValue.Arr(
            listOf(
                JsonValue.Obj(mapOf("id" to JsonValue.Str(spoofed))),
                JsonValue.Obj(mapOf("id" to JsonValue.Str(long), "title" to JsonValue.Num(7.0))),
                JsonValue.Obj(mapOf("id" to JsonValue.Str("‮⁦"))),
            ),
        )
        val apps = LgLaunchPoints.apps(mapOf("launchPoints" to points), LgFixtures.TV_HOST) ?: fail("apps")
        assertEquals(listOf(spoofed, long), apps.map { it.id })
        assertEquals(listOf("gnp.exeapp", long.take(LgText.MAXIMUM_NAME_LENGTH)), apps.map { it.name })
        val devices = JsonValue.Arr(
            listOf(
                JsonValue.Obj(mapOf("id" to JsonValue.Str(spoofed), "label" to JsonValue.Str(""))),
                JsonValue.Obj(mapOf("id" to JsonValue.Str("⁦"))),
            ),
        )
        assertEquals(listOf(TVInput(id = spoofed, name = "gnp.exeapp")), LgInputs.inputs(mapOf("devices" to devices)))
    }

    /**
     * A frame of exactly 8 MiB, the most the app's WebSocket transport takes, is read; a byte more is
     * refused before parsing.
     */
    @Test
    fun framesUpToTheSizeLimitAreRead() {
        val head = "{\"type\":\"response\",\"id\":\"1\",\"payload\":{\"blob\":\""
        val tail = "\"}}"
        val filler = SsapCodec.LIMITS.maximumBytes - head.length - tail.length
        val largest = SsapCodec.decode(head + "A".repeat(filler) + tail)
        assertEquals(filler, largest.testPayload?.get("blob")?.stringValue?.length)
        val error = assertThrows<TVError> { SsapCodec.decode(head + "A".repeat(filler + 1) + tail) }
        assertEquals(TVError.ProtocolViolation("JSON too large"), error)
    }

    /**
     * Mutated icon URLs from the fixtures: whatever `LgIcons` accepts is on the TV, over http or
     * https, without a user or a password.
     */
    @Test
    fun iconUrlsStayOnTheTV() = runTest {
        val points = LgFixtures.replyPayload("ssap-apps.json", "listLaunchPoints")["launchPoints"]?.arrayValue.orEmpty()
        val seeds = points.flatMap { point -> listOf("icon", "largeIcon").mapNotNull { point[it]?.stringValue } }
        assertTrue(seeds.size >= 4)
        val generator = SplitMix64(0x4943_4F4E_5552_4C53)
        val escapes = ArrayList<String>()
        for (round in 0 until LgFuzz.ROUNDS) {
            if (round % LgFuzz.YIELD_INTERVAL == 0) yield()
            val raw = LgFuzz.mutate(seeds[round % seeds.size], generator)
            val url = LgIcons.url(raw, LgFixtures.TV_HOST)
            if (url != null && !LgBounds.iconStaysOnTheTV(url)) escapes.add(raw)
        }
        assertTrue(escapes.isEmpty(), "${escapes.take(5)}")
    }

    /**
     * Binary frames on the main socket, and anything on the pointer socket, where the TV sends
     * nothing: ignored, and both sockets keep working.
     */
    @Test
    fun binaryFramesAndPointerChatterAreIgnored() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val main = tv.core.latestMain ?: fail("a main socket")
        val pointer = tv.core.latestPointer ?: fail("a pointer socket")
        val junk = listOf(
            WebSocketMessage.Binary(Bytes.of()),
            WebSocketMessage.Binary(Bytes.of(0xC3, 0x28, 0x7B)),
            WebSocketMessage.Binary(Bytes.wrap(ByteArray(1 shl 20) { 0x7B })),
            WebSocketMessage.Text(""),
            WebSocketMessage.Text("type:button\nname:HOME\n\n"),
            WebSocketMessage.Text("{".repeat(100_000)),
        )
        for (message in junk) {
            pointer.receive(message)
            if (message is WebSocketMessage.Binary) main.receive(message)
        }
        controller.perform(Command.SetMute(false))
        controller.perform(Command.Key(RemoteKey.Home))
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(false, main.closed)
        assertEquals(1, tv.core.pointerCount)
        assertEquals(listOf(LgPointerMessage.Button("HOME").text), pointer.sentText)
    }
}

/** The bounds every parser of TV data promises for any input. */
internal object LgBounds {
    /** The bounds [payload] breaks, by name. */
    fun brokenBounds(payload: Map<String, JsonValue>): List<String> =
        (stateBounds(payload) + listBounds(payload) + handshakeBounds(payload)).filter { !it.second }.map { it.first }

    /** Volume, power, foreground app, keyboard focus and the outcome of a reply. */
    private fun stateBounds(payload: Map<String, JsonValue>): List<Pair<String, Boolean>> {
        val volume = LgVolumeStatus.parse(payload)
        val level = volume?.level
        val power = LgPowerState.parse(payload)
        val failed = LgFuzz.isFailure(SsapInbound.Response("1", payload))
        return listOf(
            "volume level in 0...100" to (level?.let { it in 0..100 } ?: true),
            "volume settable only with a level" to (volume?.acceptsLevel != true || level != null),
            "power state of 64 bytes at most" to (LgText.utf8Length(power?.state.orEmpty()) <= 64),
            "power processing of 64 characters at most" to (LgText.characterCount(power?.processing.orEmpty()) <= 64),
            "foreground app id" to (LgForegroundApp.appId(payload)?.let(::isIdentifier) ?: true),
            "keyboard focus only from a boolean" to
                (LgKeyboard.isFocused(payload) == payload["currentWidget"]?.get("focus")?.boolValue),
            "a reply fails only with returnValue false" to (failed == (payload["returnValue"]?.boolValue == false)),
        )
    }

    /** Apps, an app change, inputs, channels, services and MAC addresses. */
    private fun listBounds(payload: Map<String, JsonValue>): List<Pair<String, Boolean>> {
        val host = LgFixtures.TV_HOST
        val addresses = LgNetworkInfo.macAddresses(payload)
        return listOf(
            "apps" to (LgLaunchPoints.apps(payload, host)?.let(::appsAreBounded) ?: true),
            "app change" to (LgLaunchPoints.change(payload, host)?.let(::changeIsBounded) ?: true),
            "inputs" to (LgInputs.devices(payload)?.let(::inputsAreBounded) ?: true),
            "channels" to (LgChannels.channels(payload)?.let(::channelsAreBounded) ?: true),
            "services" to (LgServices.names(payload).size <= 256),
            "MAC addresses" to (addresses.size <= 2 && addresses.all(::isWakeable)),
        )
    }

    /** Hello, the client key, the model name and the pointer socket. */
    private fun handshakeBounds(payload: Map<String, JsonValue>): List<Pair<String, Boolean>> {
        val hello = LgHelloInfo.from(payload)
        val url = payload["socketPath"]?.stringValue?.let { LgPointerSocket.url(it, LgFixtures.TV_HOST, LgFuzz.MAIN) }
        return listOf(
            "hello device id" to (hello.deviceUuid?.let(::isIdentifier) ?: true),
            "hello release number" to (hello.releaseMajor?.let { it in 0..999 } ?: true),
            "client key" to (LgFuzz.clientKeyOrNull(payload)?.let(LgClientKey::isUsable) ?: true),
            "model name" to (LgText.displayName(payload["modelName"]?.stringValue)?.let(::isName) ?: true),
            "pointer socket on the TV" to (url?.let(LgFuzz::staysOnTheTV) ?: true),
        )
    }

    /** Within the cap; ids that can go back to the TV, clean names, icons on the TV. */
    fun appsAreBounded(apps: List<TVApp>): Boolean {
        val clean = apps.all { isIdentifier(it.id) && isName(it.name) }
        val iconsOnTheTV = apps.all { app -> app.iconUrl?.let(::iconStaysOnTheTV) ?: true }
        return apps.size <= LgLaunchPoints.MAXIMUM_COUNT && clean && iconsOnTheTV
    }

    fun changeIsBounded(change: LgLaunchPoints.Change): Boolean = when (change) {
        is LgLaunchPoints.Change.Upsert -> appsAreBounded(listOf(change.app))
        is LgLaunchPoints.Change.Remove -> isIdentifier(change.id)
    }

    fun inputsAreBounded(inputs: List<LgInput>): Boolean {
        val named = inputs.all { isIdentifier(it.input.id) && isName(it.input.name) }
        val apps = inputs.all { input -> input.appId?.let(::isIdentifier) ?: true }
        return named && apps && inputs.size <= LgInputs.MAXIMUM_COUNT
    }

    fun channelsAreBounded(channels: List<TVChannel>): Boolean {
        val clean = channels.all { channel ->
            isIdentifier(channel.id) && (channel.name?.let(::isName) ?: true) && (channel.number?.let(::isName) ?: true)
        }
        return channels.size <= LgChannels.MAXIMUM_COUNT && clean
    }

    /** Unicast and not all zeros: an address Wake-on-LAN can use. */
    fun isWakeable(address: MacAddress): Boolean {
        val bytes = address.bytes
        return bytes.any { it != 0.toByte() } && (bytes.first().toInt() and 0x01) == 0
    }

    /** What `LgText.identifier` promises: not empty, 512 bytes at most, no control characters. */
    fun isIdentifier(text: String): Boolean {
        val control = text.codePoints().anyMatch { Character.getType(it) == Character.CONTROL.toInt() }
        return text.isNotEmpty() && LgText.utf8Length(text) <= LgText.MAXIMUM_IDENTIFIER_BYTES && !control
    }

    /** What `LgText.displayName` promises: not empty, 128 characters at most, clean. */
    fun isName(text: String): Boolean =
        text.isNotEmpty() && LgText.characterCount(text) <= LgText.MAXIMUM_NAME_LENGTH && LgFuzz.isClean(text)

    /** The TV itself, over http or https, without a user or a password. */
    fun iconStaysOnTheTV(url: String): Boolean {
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return false
        }
        val scheme = uri.scheme?.lowercase()
        return (scheme == "http" || scheme == "https") && uri.host == LgFixtures.TV_HOST && uri.rawUserInfo == null
    }

    /** A JSON array of [count] elements made by [element]. */
    fun list(count: Int, element: (Int) -> JsonValue): JsonValue = JsonValue.Arr(List(count, element))
}
