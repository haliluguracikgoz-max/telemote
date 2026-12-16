// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGTestSupport.swift.
package app.telemote.protocols.lg

import app.telemote.core.Bytes
import app.telemote.core.CodeFormat
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.DeviceCredentials
import app.telemote.core.DeviceId
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.MacAddress
import app.telemote.core.PairingInteraction
import app.telemote.core.PairingPrompt
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.JsonValue
import app.telemote.transport.PeerCertificate
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketConnection
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.WebSocketRequest
import app.telemote.transport.testing.FakeClientIdentityProvider
import app.telemote.transport.testing.FakeDatagramSender
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnection
import app.telemote.transport.testing.FakeWebSocketConnector
import app.telemote.transport.testing.FixtureJson
import app.telemote.transport.testing.Fixtures
import java.net.URI
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.fail

/** Fixture files of this brand, under `shared/protocol-fixtures/lg/`. */
internal object LgFixtures {
    const val DIRECTORY = "shared/protocol-fixtures/lg/"
    const val TV_HOST = "192.168.1.50"
    const val DEVICE_UUID = "c0ffee00-0000-4000-8000-000000000001"

    /** The key the fixtures' TV issued to the test client. */
    const val CLIENT_KEY = "00112233445566778899aabbccddeeff"

    /** A key the TV does not know. */
    const val UNKNOWN_KEY = "ffeeddccbbaa99887766554433221100"
    const val WIRED_MAC = "00:00:5E:00:53:01"
    const val WIFI_MAC = "00:00:5E:00:53:02"

    /** Parsed fixture files: every fake TV replays dozens of cases. */
    private val parsedFiles = ConcurrentHashMap<String, FixtureJson>()

    fun file(name: String): FixtureJson = parsedFiles.getOrPut(name) { Fixtures.json(DIRECTORY + name) }

    fun cases(file: String): List<FixtureJson> = file(file)["cases"]?.arrayValue ?: fail("$file has cases")

    fun fixtureCase(file: String, name: String): FixtureJson =
        cases(file).firstOrNull { it["name"]?.stringValue == name } ?: fail("$file: $name")

    fun steps(file: String, name: String): List<FixtureJson> = fixtureCase(file, name)["steps"]?.arrayValue.orEmpty()

    /** The JSON frames one side sent on the main socket, in order. */
    fun frames(file: String, name: String, side: String): List<FixtureJson> = steps(file, name).mapNotNull { step ->
        val onMain = (step["on"]?.stringValue ?: "main") == "main"
        if (step["from"]?.stringValue == side && onMain) step["json"] else null
    }

    /** The text frames one side sent on a channel (pointer messages), in order. */
    fun texts(file: String, name: String, side: String, channel: String): List<String> =
        steps(file, name).mapNotNull { step ->
            if (step["from"]?.stringValue == side && step["on"]?.stringValue == channel) step["text"]?.stringValue else null
        }

    /** The first frame the TV sent in a case: the reply to the case's request. */
    fun reply(file: String, name: String): FixtureJson =
        frames(file, name, "tv").firstOrNull() ?: fail("$file: $name has a TV frame")

    /** The first frame the client sent in a case. */
    fun request(file: String, name: String): FixtureJson =
        frames(file, name, "client").firstOrNull() ?: fail("$file: $name has a client frame")

    /** The payload of [reply], as the adapter decodes it. */
    fun replyPayload(file: String, name: String): Map<String, JsonValue> =
        SsapCodec.decode(reply(file, name).jsonText).testPayload ?: fail("$file: $name")
}

/** A copy of this object with [key] set to [value]. */
internal fun FixtureJson.setting(key: String, value: FixtureJson): FixtureJson {
    val fields = objectValue ?: return this
    return FixtureJson.Obj(fields + (key to value))
}

/** A copy of this object without [key]. */
internal fun FixtureJson.removing(key: String): FixtureJson {
    val fields = objectValue ?: return this
    return FixtureJson.Obj(fields - key)
}

/** This object, parsed as the adapter parses what the TV sends. */
internal fun FixtureJson.jsonObject(): Map<String, JsonValue> =
    JsonValue.parse(jsonText, SsapCodec.LIMITS).objectValue ?: fail("an object")

/** The `payload` of this frame (an empty object when it has none), parsed as the adapter does. */
internal fun FixtureJson.payloadObject(): Map<String, JsonValue> =
    (this["payload"] ?: FixtureJson.Obj(emptyMap())).jsonObject()

/** A JSON value from Kotlin values, as `FixtureJson.of` builds it. */
internal fun json(value: Any?): FixtureJson = FixtureJson.of(value)

/** An object from Kotlin values. */
internal fun obj(vararg fields: Pair<String, Any?>): FixtureJson = FixtureJson.obj(*fields)

/** Parses an adapter payload from JSON text. */
internal fun payload(text: String): Map<String, JsonValue> =
    JsonValue.parse(text, SsapCodec.LIMITS).objectValue ?: fail("an object: $text")

/** The frame's id, for tests. */
internal val SsapInbound.testId: String?
    get() = when (this) {
        is SsapInbound.Response -> id
        is SsapInbound.Invalid -> id
        is SsapInbound.Registered -> id
        is SsapInbound.Error -> id
        is SsapInbound.Hello, SsapInbound.Ignored -> null
    }

/** The frame's payload, for tests. */
internal val SsapInbound.testPayload: Map<String, JsonValue>?
    get() = when (this) {
        is SsapInbound.Hello -> payload
        is SsapInbound.Response -> payload
        is SsapInbound.Registered -> payload
        is SsapInbound.Error -> error.payload
        is SsapInbound.Invalid, SsapInbound.Ignored -> null
    }

/** SplitMix64: a small deterministic generator, so fuzz runs repeat exactly. */
internal class SplitMix64(seed: Long) {
    private var state = seed

    fun next(): Long {
        state += -0x61c8864680b583ebL
        var mixed = state
        mixed = (mixed xor (mixed ushr 30)) * -0x40a7b892e31b1a47L
        mixed = (mixed xor (mixed ushr 27)) * -0x6b2fb644ecceee15L
        return mixed xor (mixed ushr 31)
    }

    /** A number in `0 until bound` (bound > 0). */
    fun nextInt(bound: Int): Int = java.lang.Long.remainderUnsigned(next(), bound.toLong()).toInt()

    fun nextBoolean(): Boolean = next() < 0

    fun <T> pick(values: List<T>): T = values[nextInt(values.size)]
}

/** Records what the controller asks of the pairing screen. */
internal class RecordingPairing : PairingInteraction {
    private val lock = Any()
    private val log = ArrayList<String>()
    private val shown = ArrayList<PairingPrompt>()

    /** `show`, `code` and `finish`, in order. */
    val events: List<String> get() = synchronized(lock) { log.toList() }

    /** Every prompt shown, in order. */
    val prompts: List<PairingPrompt> get() = synchronized(lock) { shown.toList() }

    override suspend fun show(prompt: PairingPrompt) {
        synchronized(lock) {
            log.add("show")
            shown.add(prompt)
        }
    }

    override suspend fun requestCode(format: CodeFormat, attempt: Int): String {
        synchronized(lock) { log.add("code") }
        throw TVError.Cancelled
    }

    override suspend fun finish() {
        synchronized(lock) { log.add("finish") }
    }
}

/** Waits until the controller publishes a state that satisfies [condition]. */
internal suspend fun LgController.waitForState(condition: (ControllerState) -> Boolean): ControllerState =
    state.first(condition)

/** Waits on virtual time until [condition] holds; fails after [timeout]. */
internal suspend fun waitUntil(timeout: Duration = 10.seconds, condition: () -> Boolean) {
    withTimeout(timeout) {
        while (!condition()) {
            delay(1.milliseconds)
        }
    }
}

/**
 * Every connection state the controller publishes from now on, in order: the collector runs
 * unconfined, so no state is skipped. The list grows while the test runs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun LgController.recordConnections(test: TestScope): List<ConnectionState> {
    val seen = Collections.synchronizedList(ArrayList<ConnectionState>())
    test.backgroundScope.launch(UnconfinedTestDispatcher(test.testScheduler)) {
        state.collect { seen.add(it.connection) }
    }
    return seen
}

/**
 * An LG TV played from the fixtures behind [FakeWebSocketConnection]s: requests get the reply of a
 * fixture case (with the request's id), `register` follows [Options], and every frame is kept.
 */
internal class FakeLgTv(options: Options? = null, credentials: DeviceCredentials? = null) {
    enum class PromptAnswer {
        Accept,
        Decline,

        /** The test answers with `answerPrompt(accepting)`. */
        Later,
    }

    data class Options(
        var knownKeys: Set<String> = setOf(LgFixtures.CLIENT_KEY),
        var promptAnswer: PromptAnswer = PromptAnswer.Accept,
        /** Registrations answered with `400 prevent registering` first. */
        var booting: Int = 0,
        /** Keys answered with `401 … (not registered)` at `register` (seen with the signed manifest). */
        var refusedKeys: Set<String> = emptySet(),
        /** `register` gets no answer at all. */
        var ignoresRegister: Boolean = false,
        /**
         * SSAP frame types (`hello`, `register`) whose send fails with `TimedOut`, as `PendingReplies`
         * reports a send that does not complete in time.
         */
        var sendTimesOut: Set<String> = emptySet(),
        var refusesSecurePort: Boolean = false,
        var certificateSha256: Bytes = PIN,
        /** URIs the TV records but never answers. */
        var silentUris: Set<String> = emptySet(),
        var hello: FixtureJson,
        var replies: Map<String, FixtureJson>,
    ) {
        companion object {
            /** Requests and the fixture case whose TV frame answers them. */
            val REPLY_CASES: List<Pair<String, String>> = listOf(
                "ssap-system.json" to "getServiceList",
                "handshake.json" to "getSystemInfo.before-register",
                "ssap-power.json" to "getPowerState",
                "ssap-apps.json" to "getForegroundAppInfo",
                "ssap-audio.json" to "getVolume.webos5",
                "ssap-tv.json" to "getExternalInputList",
                "ssap-apps.json" to "listLaunchPoints",
                "pointer.json" to "getPointerInputSocket.wss",
                "ssap-system.json" to "getinfo",
                "ssap-audio.json" to "volumeUp",
                "ssap-audio.json" to "volumeDown",
                "ssap-audio.json" to "setVolume",
                "ssap-audio.json" to "setMute",
                "ssap-apps.json" to "launch",
                "ssap-tv.json" to "channelUp",
                "ssap-tv.json" to "channelDown",
                "ssap-tv.json" to "openChannel.by-id",
                "ssap-tv.json" to "switchInput",
                "ssap-tv.json" to "getChannelList",
                "ssap-ime.json" to "registerRemoteKeyboard",
                "ssap-ime.json" to "insertText",
                "ssap-ime.json" to "deleteCharacters",
                "ssap-ime.json" to "sendEnterKey",
                "ssap-power.json" to "turnOff",
                "ssap-power.json" to "turnOffScreen",
                "ssap-power.json" to "turnOnScreen",
                "ssap-system.json" to "media.controls.play",
                "ssap-system.json" to "media.controls.pause",
                "ssap-system.json" to "media.controls.stop",
                "ssap-system.json" to "media.controls.rewind",
                "ssap-system.json" to "media.controls.fastForward",
            )

            /** A webOS 26 TV as the fixtures describe it. */
            fun webOs26(): Options {
                val hello = LgFixtures.reply("handshake.json", "hello.webos26")
                val replies = LinkedHashMap<String, FixtureJson>()
                for ((file, name) in REPLY_CASES) {
                    val uri = LgFixtures.request(file, name)["uri"]?.stringValue ?: fail("$file: $name has a uri")
                    replies[uri] = LgFixtures.reply(file, name)
                }
                return Options(hello = hello["payload"] ?: obj(), replies = replies)
            }
        }
    }

    val core: FakeLgTvCore = FakeLgTvCore(options ?: Options.webOs26())
    val connector: FakeWebSocketConnector = FakeWebSocketConnector { request -> core.connect(request) }
    val datagrams: FakeDatagramSender = FakeDatagramSender()
    val store: InMemoryCredentialStore =
        InMemoryCredentialStore(if (credentials == null) emptyMap() else mapOf(DEVICE_ID to credentials))

    fun dependencies(test: TestScope): AdapterDependencies = AdapterDependencies(
        webSockets = connector,
        http = FakeHttpClient { throw TransportError.UnsupportedOnThisPlatform },
        streams = FakeStreamConnector { throw TransportError.UnsupportedOnThisPlatform },
        datagrams = datagrams,
        clientIdentities = FakeClientIdentityProvider { _, _ -> throw TransportError.UnsupportedOnThisPlatform },
        credentials = store,
        clientName = "Telemote (Test)",
        dispatcher = StandardTestDispatcher(test.testScheduler),
        timeSource = test.testScheduler.timeSource,
    )

    /** A controller on the test's virtual time; the end of the test stops what still runs. */
    fun controller(test: TestScope, device: TVDevice = device(), timing: LgTiming = LgTiming.STANDARD): LgController =
        LgController(device, dependencies(test), timing, parent = test.backgroundScope.coroutineContext.job)

    suspend fun credentials(): DeviceCredentials? = store.credentials(DEVICE_ID)

    companion object {
        /** The key the TV issues when the user accepts the prompt. */
        const val ISSUED_KEY = "0123456789abcdef0123456789abcdef"
        val DEVICE_ID: DeviceId = DeviceId("lg-test-tv")
        val PIN: Bytes = Bytes.wrap(ByteArray(32) { 0xAB.toByte() })

        /** Credentials of a TV paired before, over TLS. */
        fun paired(key: String = LgFixtures.CLIENT_KEY): DeviceCredentials = DeviceCredentials(
            clientKey = key,
            pinnedCertificateSha256 = PIN,
            extras = mapOf(LgCredentialKey.TRANSPORT to "wss", LgCredentialKey.DEVICE_UUID to LgFixtures.DEVICE_UUID),
        )

        /** [paired] after the TV refused that key on a connect without a pairing screen. */
        fun refused(key: String = LgFixtures.CLIENT_KEY): DeviceCredentials {
            val credentials = paired(key)
            return credentials.copy(extras = credentials.extras + (LgCredentialKey.KEY_REFUSED to "1"))
        }

        fun device(host: String = LgFixtures.TV_HOST, port: Int? = 3_001, macAddress: String? = null): TVDevice =
            TVDevice(
                id = DEVICE_ID,
                tvProtocol = TVProtocol.LgWebOs,
                manufacturer = "LG",
                name = "LG TV",
                host = host,
                port = port,
                macAddress = macAddress?.let { MacAddress.parse(it) },
            )

        /** A TV paired before and a controller connected to it. */
        suspend fun connected(
            test: TestScope,
            options: Options? = null,
            device: TVDevice = device(),
            timing: LgTiming = LgTiming.STANDARD,
        ): Pair<FakeLgTv, LgController> {
            val tv = FakeLgTv(options, paired())
            val controller = tv.controller(test, device, timing)
            controller.connect(null)
            return tv to controller
        }
    }
}

/** The TV side of [FakeLgTv]: decides every reply under one lock. */
internal class FakeLgTvCore(options: FakeLgTv.Options) {
    private val lock = Any()
    private var options = options.copy()
    private var bootingLeft = options.booting
    private val mains = ArrayList<FakeWebSocketConnection>()
    private val pointers = ArrayList<FakeWebSocketConnection>()
    private val connectedUrls = ArrayList<URI>()
    private var registered = false

    /** Subscription ids by URI, on the latest main socket. */
    private var subscriptions = HashMap<String, String>()
    private var promptId: FixtureJson? = null
    private val receivedFrames = ArrayList<FixtureJson>()

    /** Every URL the controller connected to, refused attempts included, in order. */
    val urls: List<URI> get() = synchronized(lock) { connectedUrls.toList() }

    /** Every frame the controller sent on main sockets, in order. */
    val received: List<FixtureJson> get() = synchronized(lock) { receivedFrames.toList() }

    /** Requests and subscriptions for [uri], in order. */
    fun requests(uri: String): List<FixtureJson> = received.filter { it["uri"]?.stringValue == uri }

    /** Frames of one type (`register`, `request`, ...), in order. */
    fun frames(type: String): List<FixtureJson> = received.filter { it["type"]?.stringValue == type }

    val mainCount: Int get() = synchronized(lock) { mains.size }

    val pointerCount: Int get() = synchronized(lock) { pointers.size }

    /** Text the controller sent on every pointer socket, in order. */
    val pointerTexts: List<String> get() = synchronized(lock) { pointers.toList() }.flatMap { it.sentText }

    val latestMain: FakeWebSocketConnection? get() = synchronized(lock) { mains.lastOrNull() }

    val latestPointer: FakeWebSocketConnection? get() = synchronized(lock) { pointers.lastOrNull() }

    fun update(change: (FakeLgTv.Options) -> Unit) {
        synchronized(lock) { change(options) }
    }

    fun connect(request: WebSocketRequest): WebSocketConnection {
        val url = request.url
        if (url.path.orEmpty().endsWith("netinput.pointer.sock")) {
            val pointer = FakeWebSocketConnection()
            synchronized(lock) {
                connectedUrls.add(url)
                pointers.add(pointer)
            }
            return pointer
        }
        val secure = url.scheme == "wss"
        val (refused, fingerprint) = synchronized(lock) {
            connectedUrls.add(url)
            (secure && options.refusesSecurePort) to options.certificateSha256
        }
        if (refused) throw TransportError.ConnectionRefused
        val certificate = if (secure) PeerCertificate(der = Bytes.of(0x30, 0x00), sha256 = fingerprint) else null
        val main = FakeWebSocketConnection(certificate) { message -> answer(message) }
        val timingOut = synchronized(lock) {
            mains.add(main)
            registered = false
            subscriptions = HashMap()
            options.sendTimesOut
        }
        return if (timingOut.isEmpty()) main else TimingOutSendConnection(main, timingOut)
    }

    /** Ends a prompt shown with `Later`: the user accepts or declines on the TV. */
    fun answerPrompt(accepting: Boolean) {
        val (connection, frame) = synchronized(lock) {
            val id = promptId ?: FixtureJson.Null
            promptId = null
            if (accepting) {
                registered = true
                options.knownKeys = options.knownKeys + FakeLgTv.ISSUED_KEY
                mains.lastOrNull() to registered(id, FakeLgTv.ISSUED_KEY)
            } else {
                mains.lastOrNull() to error(id, "403 cancelled")
            }
        }
        connection?.receive(WebSocketMessage.Text(frame.jsonText))
    }

    /** A subscription update, with the id the controller subscribed with. */
    fun push(uri: String, payload: FixtureJson) {
        val (connection, id) = synchronized(lock) {
            val id = subscriptions[uri]
            val main = mains.lastOrNull()
            if (id == null || main == null) null else main to id
        } ?: fail("No subscription to $uri")
        val frame = obj("type" to "response", "id" to id, "payload" to payload)
        connection.receive(WebSocketMessage.Text(frame.jsonText))
    }

    /** A raw text frame on the latest main socket. */
    fun send(text: String) {
        latestMain?.receive(WebSocketMessage.Text(text))
    }

    /** The latest main socket drops. */
    fun drop() {
        latestMain?.fail(TransportError.Closed)
    }

    private fun answer(message: WebSocketMessage): List<WebSocketMessage> {
        val text = (message as? WebSocketMessage.Text)?.text ?: return emptyList()
        val frame = FixtureJson.parse(text) ?: return emptyList()
        val replies = synchronized(lock) {
            receivedFrames.add(frame)
            replies(frame)
        }
        return replies.map { WebSocketMessage.Text(it.jsonText) }
    }

    /** Called under [lock]. */
    private fun replies(frame: FixtureJson): List<FixtureJson> {
        val id = frame["id"] ?: FixtureJson.Null
        val type = frame["type"]?.stringValue.orEmpty()
        return when (type) {
            "hello" -> listOf(obj("type" to "hello", "payload" to options.hello))
            "register" -> register(frame, id)
            "request", "subscribe" -> {
                if (!registered) return listOf(error(id, "401 insufficient permissions (not registered)"))
                val uri = frame["uri"]?.stringValue.orEmpty()
                if (type == "subscribe") {
                    id.stringValue?.let { subscriptions[uri] = it }
                }
                if (uri in options.silentUris) return emptyList()
                val reply = options.replies[uri] ?: return listOf(error(id, "404 no such service or method"))
                listOf(reply.setting("id", id))
            }
            else -> emptyList()
        }
    }

    /** Called under [lock]. */
    private fun register(frame: FixtureJson, id: FixtureJson): List<FixtureJson> {
        if (bootingLeft > 0) {
            bootingLeft -= 1
            return listOf(error(id, "400 prevent registering your device with TV"))
        }
        if (options.ignoresRegister) return emptyList()
        val key = frame["payload"]?.get("client-key")?.stringValue
        if (key != null && key in options.refusedKeys) {
            return listOf(error(id, "401 insufficient permissions (not registered)"))
        }
        if (key != null && key in options.knownKeys) {
            registered = true
            return listOf(registered(id, key))
        }
        val acknowledgement = obj(
            "type" to "response",
            "id" to id,
            "payload" to obj("pairingType" to "PROMPT", "returnValue" to true),
        )
        return when (options.promptAnswer) {
            FakeLgTv.PromptAnswer.Accept -> {
                registered = true
                options.knownKeys = options.knownKeys + FakeLgTv.ISSUED_KEY
                listOf(acknowledgement, registered(id, FakeLgTv.ISSUED_KEY))
            }
            FakeLgTv.PromptAnswer.Decline -> listOf(acknowledgement, error(id, "403 cancelled"))
            FakeLgTv.PromptAnswer.Later -> {
                promptId = id
                listOf(acknowledgement)
            }
        }
    }

    private companion object {
        fun registered(id: FixtureJson, key: String): FixtureJson =
            obj("type" to "registered", "id" to id, "payload" to obj("client-key" to key))

        fun error(id: FixtureJson, text: String): FixtureJson =
            obj("type" to "error", "id" to id, "error" to text, "payload" to obj())
    }
}

/**
 * A main socket whose sends of some SSAP frame types fail with `TimedOut`, the way `PendingReplies`
 * reports a send that does not complete in time.
 */
internal class TimingOutSendConnection(
    private val base: FakeWebSocketConnection,
    private val frameTypes: Set<String>,
) : WebSocketConnection {
    override val peerCertificate: PeerCertificate? get() = base.peerCertificate

    override val messages: Flow<WebSocketMessage> get() = base.messages

    override suspend fun send(message: WebSocketMessage) {
        val type = (message as? WebSocketMessage.Text)?.let { FixtureJson.parse(it.text)?.get("type")?.stringValue }
        if (type != null && type in frameTypes) throw TVError.TimedOut
        base.send(message)
    }

    override suspend fun close() {
        base.close()
    }
}
