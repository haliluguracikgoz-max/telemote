// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/RandomInputTests.swift (the "Random input"
// suite; typedAddressesInAnyScriptKeepTheirGuarantees lives in ManualAddressTest).
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.core.TVProtocol
import app.telemote.transport.HttpResponse
import app.telemote.transport.testing.Fixtures
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Random input built from the pieces each parser looks for, so it reaches the deeper paths: whatever
 * a parser accepts keeps its guarantees. Every iteration yields.
 */
class RandomInputTest {
    @Test
    fun ssdpAnswersFromHeaderPiecesKeepTheirGuarantees() = runTest {
        val random = SeededGenerator(0x5EED_0101)
        var accepted = 0
        repeat(5_000) {
            yield()
            val answer = SsdpParser.advertisement(RandomAnswers.ssdpDatagram(random), SENDER) ?: return@repeat
            accepted += 1
            assertTrue(answer.host == SENDER && answer.location.host == SENDER)
            assertTrue(answer.location.scheme?.lowercase() == "http" && answer.location.rawUserInfo == null)
            assertTrue(answer.port in 1..65_535 && answer.target.isNotEmpty())
            assertTrue(answer.server?.let { Guarantees.isDisplaySafe(it, maximumLength = 200) } ?: true)
            assertTrue(answer.lgDeviceName?.let { Guarantees.isDisplaySafe(it) } ?: true)
            assertTrue(answer.maxAgeSeconds?.let { it in 0..9_999_999 } ?: true)
            assertTrue(answer.wakeup?.timeoutSeconds?.let { it in 1..3_600 } ?: true)
            assertTrue(answer.rokuSerial?.let { it.length in 1..32 } ?: true)
            assertTrue(answer.deviceUuid?.let(Guarantees::isCanonicalUuid) ?: true)
        }
        assertTrue("accepted $accepted", accepted > 50)
        repeat(2_000) {
            yield()
            assertNull(SsdpParser.advertisement(Mutator.randomBytes(1_500, random), SENDER))
        }
    }

    @Test
    fun jsonAnswersFromAnswerPiecesKeepTheirGuarantees() = runTest {
        val random = SeededGenerator(0x5EED_0102)
        var samsungIdentified = 0
        var lgIdentified = 0
        for (iteration in 0 until 3_000) {
            yield()
            var samsung = RandomAnswers.samsungAnswer(random)
            var hello = RandomAnswers.lgHello(random).toByteArray()
            if (iteration % 3 == 0) {
                samsung = Mutator.mutate(samsung, random)
                hello = Mutator.mutate(hello, random)
            }
            SamsungDeviceInfo.parse(samsung)?.let { info ->
                samsungIdentified += 1
                assertTrue(info.toString(), Guarantees.keepsGuarantees(info))
            }
            LgHandshake.parseHello(Utf8.decode(hello) ?: "")?.let { parsed ->
                lgIdentified += 1
                assertTrue(parsed.deviceUuid?.let(Guarantees::isCanonicalUuid) ?: true)
                assertTrue(parsed.osVersion?.let { Guarantees.isDisplaySafe(it, maximumLength = 32) } ?: true)
            }
            val model = LgHandshake.modelName(RandomAnswers.lgSystemInfo(random))
            assertTrue(model?.let { Guarantees.isDisplaySafe(it, maximumLength = 40) } ?: true)
        }
        assertTrue("samsung $samsungIdentified", samsungIdentified > 500)
        assertTrue("lg $lgIdentified", lgIdentified > 500)
    }

    @Test
    fun mdnsServicesOfAnyShapeGiveSafeClues() = runTest {
        val random = SeededGenerator(0x5EED_0103)
        var clues = 0
        repeat(4_000) {
            yield()
            when (val clue = MdnsClassifier.clue(RandomAnswers.mdnsService(random))) {
                is MdnsClue.AndroidTv -> {
                    clues += 1
                    assertTrue(Guarantees.isSafeName(clue.name))
                }
                is MdnsClue.Samsung -> {
                    clues += 1
                    assertTrue(clue.deviceUuid?.let(Guarantees::isCanonicalUuid) ?: true)
                    assertTrue(clue.infoHost?.let { IPv4Host.parse(it)?.isLocalNetwork == true } ?: true)
                }
                is MdnsClue.Receiver -> {
                    clues += 1
                    assertTrue(clue.brands.isNotEmpty() && Guarantees.isSafeName(clue.hint.name))
                    assertTrue(clue.hint.model?.let { Guarantees.isDisplaySafe(it) } ?: true)
                    assertFalse(clue.hint.manufacturer?.lowercase()?.startsWith("apple") == true)
                    assertTrue(clue.hint.hardwareIds.all(Guarantees::isHardwareId))
                }
                null -> Unit
            }
        }
        assertTrue("clues $clues", clues > 1_000)
    }

    @Test
    fun identifiersAndHeaderValuesStayCanonical() = runTest {
        val random = SeededGenerator(0x5EED_0104)
        val prefixes = listOf("", "uuid:", "UUID: ", "max-age=", "Max-Age : ", "MAC=", "Timeout=", "http://192.168.1.", "_tcp.")
        val alphabet = "0123456789abcdefABCDEF-:;=., %xX\u0000‮".toList()
        repeat(5_000) {
            yield()
            val text = buildString {
                append(prefixes.pick(random))
                repeat(random.nextInt(41)) { append(alphabet.pick(random)) }
            }
            assertTrue(text, HardwareId.uuidValue(text)?.let(Guarantees::isCanonicalUuid) ?: true)
            assertTrue(text, SsdpParser.maxAge(text)?.let { it in 0..9_999_999 } ?: true)
            assertTrue(text, SsdpParser.wakeup(text)?.timeoutSeconds?.let { it in 1..3_600 } ?: true)
            assertTrue(text, MdnsClassifier.infoHost(text)?.let { IPv4Host.parse(it)?.isLocalNetwork == true } ?: true)
            assertFalse(text, MdnsClassifier.normalizedType(text).endsWith("."))
            assertTrue(text, RokuDeviceInfo.flag(text) == null || text.lowercase() in setOf("true", "false"))
        }
    }

    /**
     * Most random masks are wider than a /22, so most plans hold 1,021 hosts, each checked: 80
     * rounds keep the suite light, with a yield per plan.
     */
    @Test
    fun subnetPlansStayInsideTheirSubnet() = runTest {
        val random = SeededGenerator(0x5EED_0106)
        repeat(80) {
            yield()
            val interfaces = List(random.nextInt(1, 5)) { RandomAnswers.networkInterface(random) }
            SubnetPlanner.preferredInterface(interfaces)?.let { chosen ->
                assertTrue(chosen.isUp && !chosen.isLoopback && IPv4Host.parse(chosen.address)?.isLocalNetwork == true)
                assertTrue(listOf("en", "eth", "wl").any { chosen.name.lowercase().startsWith(it) })
            }
            for (candidate in interfaces) {
                yield()
                val hosts = SubnetPlanner.sweepHosts(candidate)
                assertTrue(hosts.size <= 1_022 && hosts.toSet().size == hosts.size)
                assertFalse(candidate.address in hosts)
                val address = IPv4Host.parse(candidate.address)
                if (address == null) {
                    assertTrue(hosts.isEmpty())
                    continue
                }
                val mask = IPv4Host.parse(candidate.netmask)
                assertTrue(candidate.toString(), hosts.all { Guarantees.isSweepable(it, address, mask) })
            }
        }
    }

    @Test
    fun rokuAnswersOfAnyShapeGiveSafeCandidates() = runTest {
        val random = SeededGenerator(0x5EED_0107)
        val body = fixtureBytes(FixtureFiles.rokuBody("bodies/device-info-tv.xml"))
        val statuses = listOf(200, 200, 401, 403, 404, 500, 302)
        val servers = listOf("Roku/16.1.0 UPnP/1.0 Roku/16.1.0", "roku", "nginx", "", null)
        repeat(1_500) {
            yield()
            val headers = servers.pick(random)?.let { mapOf("server" to it) }.orEmpty()
            val isMutated = random.nextBoolean()
            val noise = Mutator.randomBytes(300, random)
            val answer = if (isMutated) Mutator.mutate(body, random) else noise
            val response = HttpResponse(status = statuses.pick(random), headers = headers, body = Bytes.wrap(answer))
            val candidate = BrandProber.rokuCandidate(response, SENDER) ?: return@repeat
            assertTrue(candidate.tvProtocol == TVProtocol.RokuEcp && candidate.host == SENDER)
            assertTrue(response.status in setOf(200, 401, 403))
            assertTrue(Guarantees.isSafeName(candidate.name))
            assertTrue(candidate.room?.let { Guarantees.isDisplaySafe(it) } ?: true)
            assertTrue(candidate.hardwareIds.all(Guarantees::isHardwareId))
        }
    }

    /** The Roku fixture's answers stay identifiable through the same checks. */
    @Test
    fun theRecordedRokuAnswerKeepsItsGuarantees() {
        val body = Fixtures.bytes(FixtureFiles.rokuBody("bodies/device-info-tv.xml"))
        val candidate = required(BrandProber.rokuCandidate(HttpResponse(status = 200, body = body), SENDER))
        assertEquals(TVSupport.Supported, candidate.support)
        assertTrue(candidate.hardwareIds.all(Guarantees::isHardwareId))
    }

    private companion object {
        const val SENDER = "192.168.1.134"
    }
}
