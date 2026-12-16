package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.CodeFormat
import app.telemote.core.TVError
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class PairingSecretTest {
    @Test
    fun everyVectorGivesTheFixtureSecret() {
        val file = AndroidTvFixtures.secretVectors()
        assertEquals(4, file.vectors.size)
        for (vector in file.vectors) {
            val normalized = assertNotNull(CodeFormat.SIX_HEX.normalized(vector.code))
            val code = PairingCode.parse(normalized)
            val secret = PairingSecret.secret(code, vector.clientCertificate, vector.serverCertificate)
            assertEquals(vector.secretHex, secret.hex(), vector.id)
            assertEquals(vector.secretFrameHex, Framing.frame(PoloOuterMessage.secret(secret).serialized()).hex(), vector.id)
        }
    }

    @Test
    fun invalidCodesFailWithTheFixtureErrors() {
        val file = AndroidTvFixtures.secretVectors()
        val vector = AndroidTvFixtures.vector("telemote_client__shield_style_tv")
        for (invalid in file.invalidCodes) {
            try {
                val code = PairingCode.parse(invalid.code)
                PairingSecret.secret(code, vector.clientCertificate, vector.serverCertificate)
                fail("${invalid.code} was accepted")
            } catch (error: PairingCodeException) {
                assertEquals(invalid.error, error.error.code, invalid.code)
            }
        }
    }

    @Test
    fun codesSplitIntoCheckByteAndNonce() {
        val code = PairingCode.parse("fcA1b2")
        assertEquals(0xFC, code.checkByte)
        assertEquals(Bytes.of(0xA1, 0xB2), code.nonce)
        val fullWidth = assertFailsWith<PairingCodeException> { PairingCode.parse("ＦCA1B2") }
        assertEquals(PairingCodeError.NotHex, fullWidth.error)
        assertEquals("FCA1B2", CodeFormat.SIX_HEX.normalized(" fc-a1 b2 "))
    }

    @Test
    fun codesAreNeverPrinted() {
        assertEquals("PairingCode(<redacted>)", PairingCode.parse("FCA1B2").toString())
    }

    @Test
    fun malformedCertificatesAreProtocolViolations() {
        val vector = AndroidTvFixtures.vector("telemote_client__shield_style_tv")
        val truncated = vector.serverCertificate.copyOfRange(0, 100)
        val error = assertFailsWith<TVError> {
            PairingSecret.alpha(vector.clientCertificate, truncated, Bytes.of(1, 2))
        }
        assertEquals(TVError.ProtocolViolation("Unsupported certificate"), error)
    }
}

class PairingHandshakeTest {
    private fun message(id: String): PoloOuterMessage = PoloOuterMessage.decode(AndroidTvFixtures.pairingMessage(id).payload)

    @Test
    fun theFixtureConversationPairs() {
        val handshake = PairingHandshake()
        assertEquals(PairingHandshake.Next.Send(PoloOuterMessage.options()), handshake.receive(message("tv2c_pairing_request_ack")))
        assertEquals(PairingHandshake.Next.Send(PoloOuterMessage.configuration()), handshake.receive(message("tv2c_options")))
        assertEquals(PairingHandshake.Next.EnterCode, handshake.receive(message("tv2c_configuration_ack")))
        assertEquals(PairingHandshake.Step.AwaitingCode, handshake.step)
        handshake.secret(Bytes.wrap(ByteArray(32) { 0xAB.toByte() }))
        assertEquals(PairingHandshake.Next.Paired, handshake.receive(message("tv2c_secret_ack")))
    }

    @Test
    fun statusesMapToErrors() {
        val expected = listOf(
            "tv2c_status_error" to TVError.PairingRejected,
            "tv2c_status_bad_configuration" to TVError.ProtocolViolation("Pairing configuration rejected"),
            "tv2c_status_bad_secret" to TVError.InvalidPairingCode,
        )
        for ((id, error) in expected) {
            val message = message(id)
            assertEquals(error, assertFailsWith<TVError>(id) { PairingHandshake().receive(message) }, id)
        }
    }

    @Test
    fun messagesOutOfOrderAreProtocolViolations() {
        val message = message("tv2c_secret_ack")
        val error = assertFailsWith<TVError> { PairingHandshake().receive(message) }
        assertEquals(TVError.ProtocolViolation("Unexpected pairing message"), error)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MessageInboxTest {
    @Test
    fun messagesComeOutInOrderEvenAfterClose() = runTest {
        val inbox = MessageInbox<Int>()
        inbox.deliver(1)
        inbox.deliver(2)
        inbox.close(TVError.Unreachable)
        inbox.deliver(3)
        assertEquals(1, inbox.next(timeout = null))
        assertEquals(2, inbox.next(timeout = 1.seconds))
        assertEquals(TVError.Unreachable, assertFailsWith<TVError> { inbox.next(timeout = null) })
    }

    @Test
    fun aWaitingReaderGetsTheNextMessage() = runTest {
        val inbox = MessageInbox<String>()
        val reader = async { inbox.next(timeout = null) }
        runCurrent()
        inbox.deliver("hello")
        assertEquals("hello", reader.await())
    }

    @Test
    fun waitingTimesOut() = runTest {
        val inbox = MessageInbox<Int>()
        assertEquals(TVError.TimedOut, assertFailsWith<TVError> { inbox.next(timeout = 10.seconds) })
        assertEquals(10_000, testScheduler.currentTime)
        inbox.deliver(5)
        assertEquals(5, inbox.next(timeout = null))
    }

    /** A cancelled read throws the caller's `CancellationException` (iOS: `TVError.cancelled`). */
    @Test
    fun cancellingAReadKeepsTheMessageForTheNextOne() = runTest {
        val inbox = MessageInbox<Int>()
        val reader = async { inbox.next(timeout = null) }
        runCurrent()
        reader.cancel()
        assertFailsWith<CancellationException> { reader.await() }
        inbox.deliver(9)
        assertEquals(9, inbox.next(timeout = null))
    }

    @Test
    fun tooManyBufferedMessagesCloseTheInbox() = runTest {
        val inbox = MessageInbox<Int>()
        for (value in 0..MessageInbox.MAXIMUM_BUFFERED_MESSAGES) inbox.deliver(value)
        for (value in 0 until MessageInbox.MAXIMUM_BUFFERED_MESSAGES) {
            assertEquals(value, inbox.next(timeout = null))
        }
        val error = assertFailsWith<TVError> { inbox.next(timeout = null) }
        assertEquals(TVError.ProtocolViolation("Too many messages"), error)
    }
}
