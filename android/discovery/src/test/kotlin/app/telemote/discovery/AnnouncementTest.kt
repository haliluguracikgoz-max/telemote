// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/AnnouncementTests.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.core.encodeUtf8
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TVs that announce themselves on the network (issue #28). Announcements come from anybody there, so
 * only a whole and consistent one counts.
 */
class AnnouncementTest {
    @Test
    fun readsWhatATvAnnounces() {
        for (type in listOf("alive", "up", "down")) {
            val expected = SamsungAnnouncement(Announcement.TV_HOST, Announcement.UUID, isGoodbye = type == "down")
            assertEquals(expected, SamsungAnnouncement.parse(Announcement.samsung(type), TestInterfaces.HOME_WIFI))
        }
    }

    /** Every combination of good and bad parts: one bad part spoils the message. */
    @Test
    fun everyPartHasToBeRight() {
        val types = mapOf("\"alive\"" to true, "\"up\"" to true, "\"discover\"" to false, "\"ALIVE\"" to false, "1" to false)
        val ids = mapOf(
            "\"uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee\"" to true,
            "\"687C3C28-B68E-4A1D-9E6B-53F30B319FEE\"" to true,
            "\"uuid:Den TV\"" to false,
            "\"\"" to false,
            "null" to false,
        )
        val locations = mapOf(
            "\"http://192.168.1.20:8001/api/v2/\"" to true,
            "\"http://192.168.1.20/\"" to true,
            "\"http://192.168.1.21:8001/api/v2/\"" to false,
            "\"https://192.168.1.20:8002/api/v2/\"" to false,
            "\"http://user@192.168.1.20:8001/\"" to false,
            "\"http://example.com/\"" to false,
            "\"\"" to false,
            "7" to false,
        )
        for ((type, isTypeRight) in types) {
            for ((id, isIdRight) in ids) {
                for ((location, isLocationRight) in locations) {
                    val json = """{"data":{"v2":{"uri":$location}},"sid":$id,"type":$type}"""
                    assertEquals(json, isTypeRight && isIdRight && isLocationRight, read(json.encodeUtf8()) != null)
                }
            }
        }
    }

    /** A TV that goes off has no service to point at any more. One that does must still point at itself. */
    @Test
    fun aGoodbyeNeedsNoAddress() {
        val id = """"sid":"uuid:${Announcement.UUID}""""
        assertTrue(read("""{$id,"type":"down"}""".encodeUtf8())?.isGoodbye == true)
        assertNull(read("""{$id,"type":"alive"}""".encodeUtf8()))
        val elsewhere = """"data":{"v2":{"uri":"http://192.168.1.21:8001/api/v2/"}}"""
        assertNull(read("""{$elsewhere,$id,"type":"down"}""".encodeUtf8()))
    }

    @Test
    fun onlyTheOwnNetworkCounts() {
        for (host in listOf("192.168.2.20", "10.0.0.20", "8.8.8.8", "127.0.0.1", "", "fe80::1")) {
            assertNull(host, SamsungAnnouncement.parse(Announcement.samsung(host = host), TestInterfaces.HOME_WIFI))
        }
    }

    @Test
    fun sizeAndDepthAreLimited() {
        val fitting = PAYLOAD + ByteArray(SamsungAnnouncement.MAXIMUM_DATAGRAM_BYTES - PAYLOAD.size) { ' '.code.toByte() }
        assertNotNull(read(Bytes.wrap(fitting)))
        assertNull(read(Bytes.wrap(fitting + ' '.code.toByte())))
        assertNull(read(Bytes.wrap(ByteArray(65_507) { '{'.code.toByte() })))
        assertNotNull(read(nested(7)))
        assertNull(read(nested(8)))
    }

    @Test
    fun aCutAnnouncementIsNone() {
        for (size in PAYLOAD.indices) {
            assertNull("$size bytes", read(Bytes.wrap(PAYLOAD.copyOf(size))))
        }
    }

    /** Whatever is read from changed and random bytes names its sender and a plain UUID. */
    @Test
    fun anyInputKeepsTheGuarantees() = runTest {
        val random = SeededGenerator(0x5EED_0201)
        var accepted = 0
        repeat(3_000) {
            yield()
            val announcement = read(Bytes.wrap(Mutator.mutate(PAYLOAD, random))) ?: return@repeat
            accepted += 1
            assertEquals(Announcement.TV_HOST, announcement.host)
            assertTrue(announcement.uuid, Guarantees.isCanonicalUuid(announcement.uuid))
        }
        assertTrue("accepted $accepted", accepted > 0)
        repeat(1_000) {
            yield()
            assertNull(read(Bytes.wrap(Mutator.randomBytes(300, random))))
        }
    }

    /**
     * A saved TV is known by its UUID, whatever its address is now. Only one that was saved without a
     * UUID is known by its address.
     */
    @Test
    fun knowsASavedTvAgain() {
        val host = Announcement.TV_HOST
        val saved = tv(host = "192.168.1.30", id = HardwareId.uuid(Announcement.UUID))
        assertTrue(saved.isAnnounced(Announcement.UUID, host))
        assertFalse(tv(id = "uuid:0000-0001").isAnnounced(Announcement.UUID, host))
        val bare = tv(id = "mac:02:00:00:00:00:01")
        assertTrue(bare.isAnnounced(Announcement.UUID, host))
        assertFalse(bare.isAnnounced(Announcement.UUID, "192.168.1.30"))
        assertFalse(tv(TVProtocol.RokuEcp).isAnnounced(Announcement.UUID, host))
    }

    private companion object {
        val PAYLOAD = Announcement.samsung().payload.toByteArray()

        fun read(payload: Bytes): SamsungAnnouncement? =
            SamsungAnnouncement.parse(ReceivedDatagram(payload, Announcement.TV_HOST, 8001), TestInterfaces.HOME_WIFI)

        /** An announcement with one more member: [depth] arrays inside each other. */
        fun nested(depth: Int): Bytes {
            val arrays = "[".repeat(depth) + "]".repeat(depth)
            return Bytes.wrap("""{"x":$arrays,""".toByteArray() + PAYLOAD.drop(1))
        }

        fun tv(
            tvProtocol: TVProtocol = TVProtocol.SamsungTizen,
            host: String = Announcement.TV_HOST,
            id: String? = null,
        ) = TVDevice(tvProtocol = tvProtocol, name = "Den", host = host, hardwareIds = setOfNotNull(id))
    }
}

/** Which TVs announce themselves, and since when. */
class AnnouncedTvsTest {
    private val start = TestTimeSource().markNow()

    @Test
    fun aTvIsPresentFromItsFirstAnnouncementUntilItFallsSilent() {
        val tvs = AnnouncedTvs(lifetime = 8.seconds)
        for (second in listOf(0, 2, 4, 6)) {
            tvs.hear(announcement(), start + second.seconds)
        }
        assertEquals(emptyList<String>(), tvs.presentAfter(5_900))
        assertEquals(listOf(Announcement.UUID), tvs.presentAfter(6_000))
        assertEquals(listOf(Announcement.UUID), tvs.presentAfter(14_000))
        assertEquals(emptyList<String>(), tvs.presentAfter(14_100))
    }

    @Test
    fun aLongBreakStartsItsTimeOver() {
        val tvs = AnnouncedTvs(lifetime = 8.seconds)
        for (second in listOf(0, 9, 11, 13, 15)) {
            tvs.hear(announcement(), start + second.seconds)
        }
        assertEquals(emptyList<String>(), tvs.presentAfter(14_900))
        assertEquals(listOf(Announcement.UUID), tvs.presentAfter(15_000))
    }

    @Test
    fun aGoodbyeCountsFromTheTvOnly() {
        val tvs = AnnouncedTvs(lifetime = 60.seconds)
        tvs.hear(announcement(), start)
        tvs.hear(announcement(type = "down", host = "192.168.1.21"), start + 1.seconds)
        assertEquals(listOf(Announcement.UUID), tvs.presentAfter(6_000))
        tvs.hear(announcement(type = "down"), start + 7.seconds)
        assertEquals(emptyList<String>(), tvs.presentAfter(8_000))
        // It may be back at this address after a restart.
        assertEquals(setOf(Announcement.TV_HOST), tvs.hosts)
    }

    @Test
    fun aNewAddressStartsItsTimeOver() {
        val tvs = AnnouncedTvs(lifetime = 60.seconds)
        tvs.hear(announcement(), start)
        tvs.hear(announcement(host = "192.168.1.30"), start + 5.seconds)
        assertEquals(emptyList<String>(), tvs.presentAfter(10_000))
        assertEquals(listOf("192.168.1.30"), tvs.present(WAIT, start + 11.seconds).map { it.host })
        assertEquals(setOf(Announcement.TV_HOST, "192.168.1.30"), tvs.hosts)
    }

    @Test
    fun theTimeCanStartOver() {
        val tvs = AnnouncedTvs(lifetime = 60.seconds)
        tvs.hear(announcement(), start)
        tvs.startOver(start + 5.seconds)
        assertEquals(emptyList<String>(), tvs.presentAfter(10_000))
        assertEquals(listOf(Announcement.UUID), tvs.presentAfter(11_000))
    }

    /** Somebody who invents TVs neither fills the memory nor pushes out a real one. */
    @Test
    fun theNumberOfTvsIsLimited() {
        val tvs = AnnouncedTvs(lifetime = 60.seconds)
        tvs.hear(announcement(), start)
        for (number in 100 until 200) {
            tvs.hear(announcement(uuid = "00000$number-0000-4000-8000-000000000000", host = "192.168.1.$number"), start)
        }
        val uuids = tvs.presentAfter(6_000)
        assertEquals(AnnouncedTvs.MAXIMUM_COUNT, uuids.size)
        assertEquals(Announcement.UUID, uuids.first())
        assertEquals(AnnouncedTvs.MAXIMUM_COUNT, tvs.hosts.size)
    }

    /** The TVs that have announced themselves for 6 s, [milliseconds] after the start. */
    private fun AnnouncedTvs.presentAfter(milliseconds: Int): List<String> =
        present(WAIT, start + milliseconds.milliseconds).map { it.uuid }

    private companion object {
        val WAIT = 6.seconds

        fun announcement(
            type: String = "alive",
            uuid: String = Announcement.UUID,
            host: String = Announcement.TV_HOST,
        ): SamsungAnnouncement {
            val datagram = Announcement.samsung(type, uuid, host)
            return required(SamsungAnnouncement.parse(datagram, TestInterfaces.HOME_WIFI), "the announcement")
        }
    }
}
