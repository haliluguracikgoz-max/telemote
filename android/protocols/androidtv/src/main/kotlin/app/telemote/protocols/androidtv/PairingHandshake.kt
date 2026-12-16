package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.TVError

/**
 * The pairing conversation on port 6467 as a pure state machine (§6.2): request, options,
 * configuration, then the secret once the user typed the code. The flow sends what it returns.
 */
internal class PairingHandshake(step: Step = Step.RequestSent) {
    enum class Step {
        RequestSent,
        OptionsSent,
        ConfigurationSent,

        /** The TV shows the code; the flow asks the user for it. */
        AwaitingCode,
        SecretSent,
        Paired,
    }

    sealed interface Next {
        data class Send(val message: PoloOuterMessage) : Next

        /** The TV now shows the code. */
        data object EnterCode : Next

        data object Paired : Next
    }

    var step: Step = step
        private set

    /** A handshake at the same step (the fuzz tests try every step). */
    fun copy(): PairingHandshake = PairingHandshake(step)

    /** Applies one TV message and returns what to do next. Throws [TVError]. */
    fun receive(message: PoloOuterMessage): Next {
        check(message.status)
        if (message.protocolVersion != PoloOuterMessage.PROTOCOL_VERSION_2) {
            throw TVError.ProtocolViolation("Unsupported pairing protocol version")
        }
        return when {
            step == Step.RequestSent && message.pairingRequestAck != null -> {
                step = Step.OptionsSent
                Next.Send(PoloOuterMessage.options())
            }
            step == Step.OptionsSent && message.options != null -> {
                step = Step.ConfigurationSent
                Next.Send(PoloOuterMessage.configuration())
            }
            step == Step.ConfigurationSent && message.configurationAck != null -> {
                step = Step.AwaitingCode
                Next.EnterCode
            }
            step == Step.SecretSent && message.secretAck != null -> {
                step = Step.Paired
                Next.Paired
            }
            else -> throw TVError.ProtocolViolation("Unexpected pairing message")
        }
    }

    /** The secret message for the code the user typed. */
    fun secret(alpha: Bytes): PoloOuterMessage {
        step = Step.SecretSent
        return PoloOuterMessage.secret(alpha)
    }

    companion object {
        /** The service name every v2 client sends. */
        const val SERVICE_NAME: String = "atvremote"

        /** The first message, with the name the TV shows in its pairing dialog. */
        fun request(clientName: String): PoloOuterMessage = PoloOuterMessage.pairingRequest(SERVICE_NAME, clientName)

        /**
         * The error for a status other than OK (§6.1). A wrong secret makes the TV end the session;
         * the flow then starts again with a new code.
         */
        fun check(status: PoloStatus?) {
            when (status) {
                PoloStatus.Ok -> return
                PoloStatus.BadSecret -> throw TVError.InvalidPairingCode
                PoloStatus.BadConfiguration -> throw TVError.ProtocolViolation("Pairing configuration rejected")
                PoloStatus.Error -> throw TVError.PairingRejected
                null -> throw TVError.ProtocolViolation("Missing pairing status")
            }
        }
    }
}
