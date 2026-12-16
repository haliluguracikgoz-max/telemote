package app.telemote.core.testing

import kotlin.math.min
import kotlin.random.Random

/** The JSON characters a mutation may insert. */
private val STRUCTURAL: ByteArray = "[]{}\",:\\".toByteArray(Charsets.UTF_8)

/**
 * One to four random edits of [data]: a changed, flipped, deleted, duplicated or inserted byte, a
 * structural JSON character, or a cut. The twin of `DecoderFuzzTests.mutate` on iOS, for the fuzz
 * tests of any parser; [random] is seeded, so a failure always reproduces.
 */
fun mutate(data: ByteArray, random: Random): ByteArray {
    val bytes = data.toMutableList()
    repeat(random.nextInt(1, 5)) {
        if (bytes.isEmpty()) return bytes.toByteArray()
        val index = random.nextInt(bytes.size)
        when (random.nextInt(6)) {
            0 -> bytes[index] = random.nextInt(256).toByte()
            1 -> bytes[index] = (bytes[index].toInt() xor (1 shl random.nextInt(8))).toByte()
            2 -> bytes.subList(index, min(bytes.size, index + random.nextInt(1, 17))).clear()
            3 -> {
                val end = min(bytes.size, index + random.nextInt(1, 65))
                bytes.addAll(index, bytes.subList(index, end).toList())
            }
            4 -> bytes.add(index, STRUCTURAL[random.nextInt(STRUCTURAL.size)])
            else -> bytes.subList(index, bytes.size).clear()
        }
    }
    return bytes.toByteArray()
}
