package app.telemote.entitlements

import java.time.Instant
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.toJavaDuration
import kotlin.time.toKotlinDuration
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** [this] moved by [duration] (negative durations move it back). */
internal operator fun Instant.plus(duration: Duration): Instant = plus(duration.toJavaDuration())

/** [this] moved back by [duration]. */
internal operator fun Instant.minus(duration: Duration): Instant = minus(duration.toJavaDuration())

/** The time from [earlier] to [this]; negative when [this] is the earlier one. */
internal fun Instant.durationSince(earlier: Instant): Duration =
    java.time.Duration.between(earlier, this).toKotlinDuration()

/**
 * Instants as seconds since 1970 (a JSON number with a fraction), as the iOS app stores its access
 * cache. Instants outside ±10¹² seconds are rejected as corrupt.
 */
internal object InstantSecondsSerializer : KSerializer<Instant> {
    private const val LIMIT_SECONDS = 1e12
    private const val NANOS_PER_SECOND = 1e9

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("app.telemote.entitlements.InstantSeconds", PrimitiveKind.DOUBLE)

    override fun serialize(encoder: Encoder, value: Instant) {
        encoder.encodeDouble(value.epochSecond + value.nano / NANOS_PER_SECOND)
    }

    override fun deserialize(decoder: Decoder): Instant {
        val seconds = decoder.decodeDouble()
        if (!seconds.isFinite() || seconds > LIMIT_SECONDS || seconds < -LIMIT_SECONDS) {
            throw SerializationException("Instant out of range")
        }
        val whole = floor(seconds)
        val nanos = ((seconds - whole) * NANOS_PER_SECOND).roundToLong()
        return Instant.ofEpochSecond(whole.toLong(), nanos)
    }
}

/** Durations as seconds (a JSON number with a fraction). Durations over ±10¹² seconds are rejected. */
internal object DurationSecondsSerializer : KSerializer<Duration> {
    private const val LIMIT_SECONDS = 1e12

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("app.telemote.entitlements.DurationSeconds", PrimitiveKind.DOUBLE)

    override fun serialize(encoder: Encoder, value: Duration) {
        encoder.encodeDouble(value.toDouble(DurationUnit.SECONDS))
    }

    override fun deserialize(decoder: Decoder): Duration {
        val seconds = decoder.decodeDouble()
        if (!seconds.isFinite() || seconds > LIMIT_SECONDS || seconds < -LIMIT_SECONDS) {
            throw SerializationException("Duration out of range")
        }
        val whole = floor(seconds)
        return whole.toLong().seconds + ((seconds - whole) * 1e9).roundToLong().nanoseconds
    }
}
