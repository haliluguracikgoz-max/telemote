package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.CredentialStore
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.transport.ClientIdentity
import app.telemote.transport.ClientIdentityProviding
import app.telemote.transport.PrivateKeyClientIdentity
import app.telemote.transport.SocketStreamConnector
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeDatagramSender
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeWebSocketConnector
import app.telemote.transport.testing.Fixtures
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyFactory
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * The Node mock TV (`tools/mock-tvs/androidtv`, Node >= 22) for one test. It listens on two
 * consecutive free ports, as the adapter pairs on the control port + 1, and shows the code for the
 * fixed nonce [NONCE]. [close] stops it.
 */
internal class MockAndroidTv private constructor(
    private val process: Process,
    controlPort: Int,
    private val lines: LinkedBlockingQueue<String>,
) : AutoCloseable {
    val device = TVDevice(tvProtocol = TVProtocol.AndroidTvRemote, name = "Mock TV", host = HOST, port = controlPort)

    /** Transport's socket streams with [identities]; the other transports are not used. */
    fun dependencies(identities: ClientIdentityProviding, store: CredentialStore): AdapterDependencies = AdapterDependencies(
        webSockets = FakeWebSocketConnector(failingWith = TransportError.UnsupportedOnThisPlatform),
        http = FakeHttpClient { throw TransportError.UnsupportedOnThisPlatform },
        streams = SocketStreamConnector(),
        datagrams = FakeDatagramSender(),
        clientIdentities = identities,
        credentials = store,
        clientName = "Telemote",
    )

    /** The mock's `tv` state from its `status` command: power, volume, current app, text field. */
    suspend fun status(): JsonObject = withContext(Dispatchers.IO) {
        lines.clear()
        command("status")
        generateSequence { lines.poll(REPLY_SECONDS, TimeUnit.SECONDS) ?: throw IllegalStateException("no status from the mock TV") }
            .filter { it.startsWith("{") }
            .firstNotNullOf { Json.parseToJsonElement(it).jsonObject["tv"] as? JsonObject }
    }

    override fun close() {
        try {
            command("quit")
        } catch (_: IOException) {
            // Already gone.
        }
        if (!process.waitFor(REPLY_SECONDS, TimeUnit.SECONDS)) process.destroyForcibly()
    }

    private fun command(line: String) {
        val input = process.outputStream
        input.write("$line\n".toByteArray(Charsets.UTF_8))
        input.flush()
    }

    companion object {
        const val HOST = "127.0.0.1"

        /** `--nonce a1b2`: the last four digits of every code the mock shows. */
        val NONCE: Bytes = Bytes.of(0xA1, 0xB2)
        const val SERVER_CERTIFICATE = "tools/mock-tvs/androidtv/certs/server-a.cert.pem"
        private const val REPLY_SECONDS = 10L
        private const val START_SECONDS = 30L
        private const val ATTEMPTS = 5
        private val READY = Regex("""^READY \{.*"pairingPort":(\d+).*"remotePort":(\d+)""")

        fun start(): MockAndroidTv {
            var lastError: Exception? = null
            repeat(ATTEMPTS) {
                val port = consecutiveFreePorts() ?: return@repeat
                try {
                    return launch(port)
                } catch (error: Exception) {
                    // The ports were taken in between: try others.
                    lastError = error
                }
            }
            throw IllegalStateException("the mock TV did not start", lastError)
        }

        private fun launch(controlPort: Int): MockAndroidTv {
            val server = Fixtures.file("tools/mock-tvs/androidtv/server.mjs")
            val command = listOf(
                "node", server.path, "--remote-port", "$controlPort", "--pairing-port", "${controlPort + 1}",
                "--nonce", NONCE.hex(), "--quiet",
            )
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val ready = CompletableFuture<Pair<Int, Int>>()
            val lines = LinkedBlockingQueue<String>()
            // Reads the READY line, then hands every line to status() until the mock exits.
            thread(isDaemon = true, name = "androidtv-mock-output") {
                val output = StringBuilder()
                process.inputStream.bufferedReader().useLines { all ->
                    for (line in all) {
                        if (ready.isDone) {
                            lines.put(line)
                            continue
                        }
                        output.appendLine(line)
                        READY.find(line)?.let { ready.complete(it.groupValues[2].toInt() to it.groupValues[1].toInt()) }
                    }
                }
                ready.completeExceptionally(IllegalStateException("the mock TV exited:\n$output"))
            }
            try {
                val (remote, pairing) = ready.get(START_SECONDS, TimeUnit.SECONDS)
                check(remote == controlPort && pairing == controlPort + 1) { "the mock TV listens on $remote and $pairing" }
                return MockAndroidTv(process, controlPort, lines)
            } catch (error: Exception) {
                process.destroyForcibly()
                throw error
            }
        }

        /** A free port whose next port is free too, or null. */
        private fun consecutiveFreePorts(): Int? {
            val address = InetAddress.getByName(HOST)
            ServerSocket(0, 1, address).use { first ->
                val port = first.localPort
                if (port >= MAXIMUM_PORT) return null
                return try {
                    ServerSocket(port + 1, 1, address).use { port }
                } catch (_: IOException) {
                    null
                }
            }
        }

        private const val MAXIMUM_PORT = 65_535
    }
}

/** Hands out one of the mock's TEST-ONLY client identities under every label, and records deletions. */
internal class PemClientIdentityProvider(prefix: String) : ClientIdentityProviding {
    private val identity = load(prefix)
    private val lock = Any()
    private val deleted = ArrayList<String>()

    val deletedLabels: List<String> get() = synchronized(lock) { deleted.toList() }

    override suspend fun identity(label: String, commonName: String): ClientIdentity = identity

    override suspend fun deleteIdentity(label: String) {
        synchronized(lock) { deleted.add(label) }
    }

    private companion object {
        /** `<prefix>.cert.pem` and its PKCS #8 key `<prefix>.TEST-ONLY.key.pem`, relative to the repository. */
        fun load(prefix: String): PrivateKeyClientIdentity {
            val der = Fixtures.pemCertificate("$prefix.cert.pem").toByteArray()
            val certificate = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
            val keyBase64 = Fixtures.string("$prefix.TEST-ONLY.key.pem").lines().filterNot { it.startsWith("-----") }.joinToString("")
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(keyBase64)))
            return PrivateKeyClientIdentity(key, listOf(certificate))
        }
    }
}
