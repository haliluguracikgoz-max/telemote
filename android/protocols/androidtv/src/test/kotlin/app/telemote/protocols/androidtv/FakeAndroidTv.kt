package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.CodeFormat
import app.telemote.core.PairingInteraction
import app.telemote.core.PairingPrompt
import app.telemote.transport.PeerCertificate
import app.telemote.transport.ServerTrust
import app.telemote.transport.StreamConnection
import app.telemote.transport.StreamRequest
import app.telemote.transport.TofuFailure
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeStreamConnection
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

/**
 * How a [FakeAndroidTv]'s control port turns away a client it does not know. Only the TLS alerts
 * say so; the others look like a TV that is slow, restarting or dropping connections. Which one
 * real TVs use is a real-TV check (`docs/protocols/androidtv.md` §16).
 */
enum class ControlRefusal {
    /** A TLS alert during the handshake: opening the connection fails. */
    AlertInHandshake,

    /** The TV drops the connection during the handshake, without an alert. */
    ResetInHandshake,

    /** TLS 1.3 sends the alert after the handshake: the first read fails. */
    AlertAfterHandshake,

    /** The connection opens, then the TV closes it before any message. */
    CloseAfterHandshake,

    /** The connection opens, then breaks (a reset) before any message. */
    ResetAfterHandshake,
    ;

    /** A TLS alert: the only refusal that means the pairing is lost (§9). */
    val isAlert: Boolean get() = this == AlertInHandshake || this == AlertAfterHandshake
}

/**
 * A scripted Android TV on top of [FakeStreamConnection]: pairing on 6467, control on 6466. It
 * answers like the mock TV, with the certificates and code of a pairing-secret vector.
 */
internal class FakeAndroidTv(vector: SecretVector, script: Script = Script()) {
    enum class SecretReply { Accept, BadSecret }

    data class Script(
        /** Whether the control port accepts this client's certificate (it does once paired). */
        val knowsClient: Boolean = false,
        /** How the control port turns this client away while it does not know it. */
        val refusal: ControlRefusal = ControlRefusal.AlertInHandshake,
        val pairingRequestStatus: PoloStatus = PoloStatus.Ok,
        /** How each pairing connection answers a correct secret; missing entries accept. */
        val secretReplies: List<SecretReply> = emptyList(),
        /** Control connections that fail before the TV says anything. */
        val silentControlCloses: Int = 0,
        /** Control connections open, then the TV says nothing, like a TV that is slow to wake up. */
        val staysQuiet: Boolean = false,
        val features: Int = 639,
        /** The control port's certificate, when it is not the pairing port's. */
        val controlCertificate: PeerCertificate? = null,
        /** Control connections wait, like a TLS handshake that never ends, until they are cancelled. */
        val holdsControlConnect: Boolean = false,
        /** Connections read like sockets: cancelling a read does not end it, closing does. */
        val blockingReads: Boolean = false,
    )

    val certificate: PeerCertificate = PeerCertificate(der = vector.serverCertificate, sha256 = Bytes.wrap(ByteArray(32) { 0x5A }))
    private val expectedSecret = Bytes.wrap(hexBytes(vector.secretHex))
    private val lock = Any()
    private var script = script
    private val requestLog = ArrayList<StreamRequest>()
    private val pairingLog = ArrayList<FakeStreamConnection>()
    private val controlLog = ArrayList<FakeStreamConnection>()
    private val blockingLog = ArrayList<BlockingReadConnection>()

    val requests: List<StreamRequest> get() = synchronized(lock) { requestLog.toList() }
    val ports: List<Int> get() = requests.map { it.port }
    val pairingConnections: List<FakeStreamConnection> get() = synchronized(lock) { pairingLog.toList() }
    val controlConnections: List<FakeStreamConnection> get() = synchronized(lock) { controlLog.toList() }

    suspend fun connect(request: StreamRequest): StreamConnection {
        val script = synchronized(lock) {
            requestLog.add(request)
            script
        }
        val connection = when (request.port) {
            6_467 -> pairingConnection()
            6_466 -> {
                if (script.holdsControlConnect) waitUntilCancelled()
                val presented = script.controlCertificate ?: certificate
                // Like Transport: the pin is checked before the TV looks at the client certificate.
                val pin = (request.tls as? ServerTrust.TrustOnFirstUse)?.pinnedSha256
                if (pin != null && pin != presented.sha256) throw TransportError.Tls(TofuFailure.CertificateChanged)
                if (script.knowsClient) controlConnection(presented) else refuse(script.refusal, presented)
            }
            else -> throw TransportError.ConnectionRefused
        }
        if (!script.blockingReads) return connection
        return BlockingReadConnection(connection).also { synchronized(lock) { blockingLog.add(it) } }
    }

    /** Ends every read that waits in a [Script.blockingReads] connection, as closing all sockets would. */
    fun releaseBlockedReads() {
        synchronized(lock) { blockingLog.toList() }.forEach { it.release() }
    }

    /** The TV forgets this client, as when the user removes the remote in the TV's settings. */
    fun forgetClient() {
        synchronized(lock) { script = script.copy(knowsClient = false) }
    }

    /** Sends frames from the TV on the latest control connection. */
    fun send(vararg messages: RemoteMessage) {
        controlConnections.last().receive(Framing.frames(messages.map { it.serialized() }))
    }

    private fun pairingConnection(): FakeStreamConnection = synchronized(lock) {
        val index = pairingLog.size
        val connection = FakeStreamConnection(peerCertificate = certificate) { data -> answerPairing(data, index) }
        pairingLog.add(connection)
        connection
    }

    private fun answerPairing(data: Bytes, index: Int): List<Bytes> {
        val payloads = try {
            FrameDecoder().append(data)
        } catch (_: WireException) {
            return emptyList()
        }
        val script = synchronized(lock) { script }
        val replies = ArrayList<PoloOuterMessage>()
        for (payload in payloads) {
            val message = try {
                PoloOuterMessage.decode(payload)
            } catch (_: WireException) {
                continue
            }
            val reply = PoloOuterMessage(protocolVersion = 2u, status = PoloStatus.Ok)
            val secret = message.secret?.secret
            when {
                message.pairingRequest != null -> {
                    reply.status = script.pairingRequestStatus
                    reply.pairingRequestAck = if (script.pairingRequestStatus == PoloStatus.Ok) PoloPairingRequestAck() else null
                }
                message.options != null -> reply.options = PoloOptions(
                    outputEncodings = mutableListOf(PoloOuterMessage.hexadecimalCode()),
                    preferredRole = PoloRoleType.Input,
                )
                message.configuration != null -> reply.configurationAck = PoloConfigurationAck()
                secret != null -> {
                    val accepts = index >= script.secretReplies.size || script.secretReplies[index] == SecretReply.Accept
                    if (accepts && secret == expectedSecret) {
                        reply.secretAck = PoloSecretAck(secret)
                        synchronized(lock) { this.script = this.script.copy(knowsClient = true) }
                    } else {
                        reply.status = PoloStatus.BadSecret
                    }
                }
            }
            replies += reply
        }
        return replies.map { Framing.frame(it.serialized()) }
    }

    /** A control connection from a client the TV does not know. */
    private suspend fun refuse(refusal: ControlRefusal, presented: PeerCertificate): FakeStreamConnection {
        val connection = FakeStreamConnection(peerCertificate = presented)
        when (refusal) {
            ControlRefusal.AlertInHandshake -> throw TransportError.TlsHandshakeFailed
            // Transport reports a reset while opening as `Closed` (ECONNRESET).
            ControlRefusal.ResetInHandshake -> throw TransportError.Closed
            ControlRefusal.AlertAfterHandshake -> connection.fail(TransportError.TlsHandshakeFailed)
            // The incoming bytes end without an error, as after the TV's FIN.
            ControlRefusal.CloseAfterHandshake -> connection.close()
            // Transport reports a reset as `Closed` (ECONNRESET).
            ControlRefusal.ResetAfterHandshake -> connection.fail(TransportError.Closed)
        }
        synchronized(lock) { controlLog.add(connection) }
        return connection
    }

    private fun controlConnection(presented: PeerCertificate): FakeStreamConnection {
        val (script, isSilent) = synchronized(lock) {
            if (script.silentControlCloses > 0) {
                script = script.copy(silentControlCloses = script.silentControlCloses - 1)
                script to true
            } else {
                script to false
            }
        }
        if (script.staysQuiet) {
            val connection = FakeStreamConnection(peerCertificate = presented)
            synchronized(lock) { controlLog.add(connection) }
            return connection
        }
        val connection = FakeStreamConnection(peerCertificate = presented) { data -> answerControl(data) }
        synchronized(lock) { controlLog.add(connection) }
        if (isSilent) {
            connection.fail(TransportError.Closed)
        } else {
            val info = RemoteDeviceInfo(model = "Fake TV", vendor = "Telemote", unknown1 = 1, unknown2 = "1")
            val configure = RemoteMessage(configure = RemoteConfigure(code1 = script.features, deviceInfo = info))
            connection.receive(Framing.frame(configure.serialized()))
        }
        return connection
    }

    private companion object {
        /** Cancelling the wait fails it with `Closed`, as a socket does when its connect is aborted. */
        suspend fun waitUntilCancelled(): Nothing {
            try {
                awaitCancellation()
            } catch (_: CancellationException) {
                throw TransportError.Closed
            }
        }

        /** The TV's side of the handshake: set active after configure, then ready after set active. */
        fun answerControl(data: Bytes): List<Bytes> {
            val payloads = try {
                FrameDecoder().append(data)
            } catch (_: WireException) {
                return emptyList()
            }
            val replies = ArrayList<RemoteMessage>()
            for (payload in payloads) {
                val message = try {
                    RemoteMessage.decode(payload)
                } catch (_: WireException) {
                    continue
                }
                if (message.configure != null) replies += RemoteMessage(setActive = RemoteSetActive())
                if (message.setActive != null) {
                    replies += RemoteMessage(start = RemoteStart(started = true))
                    replies += RemoteMessage(setVolumeLevel = RemoteSetVolumeLevel(volumeMax = 100u, volumeLevel = 10u))
                }
            }
            return if (replies.isEmpty()) emptyList() else listOf(Framing.frames(replies.map { it.serialized() }))
        }
    }
}

/** A pairing screen where the test types the code whenever it wants. */
internal class ManualPairing : PairingInteraction {
    private class Pending(val attempt: Int, val code: CompletableDeferred<String>)

    private val lock = Any()
    private var pending: Pending? = null
    private var finishes = 0

    /** The attempt of the code request that waits for the user, if any. */
    val pendingAttempt: Int? get() = synchronized(lock) { pending?.attempt }

    val finishCount: Int get() = synchronized(lock) { finishes }

    override suspend fun show(prompt: PairingPrompt) {}

    override suspend fun finish() {
        synchronized(lock) { finishes += 1 }
    }

    fun submit(code: String) {
        val current = synchronized(lock) { pending.also { pending = null } }
        current?.code?.complete(code)
    }

    override suspend fun requestCode(format: CodeFormat, attempt: Int): String {
        val request = Pending(attempt, CompletableDeferred())
        synchronized(lock) { pending = request }
        try {
            return request.code.await()
        } finally {
            synchronized(lock) { if (pending === request) pending = null }
        }
    }
}

/**
 * Reads like a socket: cancelling the reader does not end a read that waits for data; data, an
 * error or [close] do. A [FakeStreamConnection]'s flow ends as soon as its reader is cancelled.
 */
internal class BlockingReadConnection(private val inner: FakeStreamConnection) : StreamConnection {
    private val closed = CompletableDeferred<Unit>()

    override val peerCertificate: PeerCertificate? get() = inner.peerCertificate

    override val incoming: Flow<Bytes> = channelFlow {
        val ended = CompletableDeferred<Throwable?>()
        launch {
            try {
                inner.incoming.collect { send(it) }
                ended.complete(null)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ended.complete(error)
            }
        }
        val failure = withContext(NonCancellable) {
            select {
                ended.onAwait { it }
                closed.onAwait { null }
            }
        }
        if (failure != null) throw failure
    }

    override suspend fun send(data: Bytes) = inner.send(data)

    override suspend fun close() {
        release()
        inner.close()
    }

    /** Ends a read that waits for data, without closing [inner]. */
    fun release() {
        closed.complete(Unit)
    }
}
