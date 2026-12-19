// Ported from the announcement fakes in ios/Packages/Discovery/Tests/DiscoveryTests/DiscoveryTests.swift
// and AnnouncementTests.swift.
package app.telemote.discovery

import app.telemote.core.encodeUtf8
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope

/** What a Samsung TV announces (samsung.md §2). */
object Announcement {
    /** The TV of the 2020 fixture, as in its device info ([BrandAnswers.samsungJson]). */
    const val UUID = "687c3c28-b68e-4a1d-9e6b-53f30b319fee"
    const val TV_HOST = FreshInstallTest.TV_HOST

    fun samsung(type: String = "alive", uuid: String = UUID, host: String = TV_HOST): ReceivedDatagram {
        val service = "http://$host:8001"
        val json = """{"data":{"v1":{"uri":"$service/ms/1.0/"},"v2":{"uri":"$service/api/v2/"}},"remote":"1.0",""" +
            """"sid":"uuid:$uuid","ttl":8000,"type":"$type"}"""
        return ReceivedDatagram(json.encodeUtf8(), host, SamsungAnnouncement.PORT)
    }
}

/**
 * What the TVs announce to everyone. Each listener gets a channel of its own, and hears what is sent
 * while it listens. The first [failedOpenings] listeners get no channel.
 */
class FakeAnnouncements(failedOpenings: Int = 0) {
    private class Listener(val network: NetworkInterface, val channel: FakeDatagramChannel)

    private val listeners = ArrayList<Listener>()
    private var failuresLeft = failedOpenings

    /** The networks that somebody listens on now. */
    val networks: List<NetworkInterface>
        get() = synchronized(listeners) { listeners.filter { !it.channel.isClosed }.map { it.network } }

    /** How often somebody began to listen. */
    val openings: Int get() = synchronized(listeners) { listeners.size }

    fun open(network: NetworkInterface): DatagramChannel = synchronized(listeners) {
        if (failuresLeft > 0) {
            failuresLeft -= 1
            throw IOException("no socket")
        }
        FakeDatagramChannel().also { listeners += Listener(network, it) }
    }

    fun send(announcement: ReceivedDatagram) {
        synchronized(listeners) { listeners.toList() }.forEach { it.channel.deliver(announcement) }
    }
}

/** A TV that announces itself every [interval] until it is switched off. */
class AnnouncingTv(
    test: TestScope,
    announcement: ReceivedDatagram,
    announcements: FakeAnnouncements,
    interval: Duration = 50.milliseconds,
) {
    private val job = test.backgroundScope.launch {
        while (true) {
            announcements.send(announcement)
            delay(interval)
        }
    }

    fun switchOff() {
        job.cancel()
    }
}
