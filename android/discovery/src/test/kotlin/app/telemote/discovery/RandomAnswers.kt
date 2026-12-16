// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/RandomAnswers.swift and the Mutator of
// FuzzTests.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.transport.WebSocketMessage
import kotlin.random.Random

/** Random edits of a seed input: bit flips, insertions, deletions, duplications and truncation. */
object Mutator {
    private val INTERESTING: List<Int> =
        "<>&;\"'=/:!?[]-#x\r\n\t 0".map { it.code } + listOf(0x00, 0x7F, 0x80, 0xC3, 0xE2, 0xEF, 0xBB, 0xBF, 0xFF)

    fun mutate(seed: ByteArray, random: Random): ByteArray {
        val bytes = seed.toMutableList()
        repeat(random.nextInt(1, 9)) {
            val position = if (bytes.isEmpty()) 0 else random.nextInt(bytes.size)
            when (random.nextInt(5)) {
                0 -> if (bytes.isNotEmpty()) {
                    bytes[position] = (bytes[position].toInt() xor (1 shl random.nextInt(8))).toByte()
                }
                1 -> bytes.add(position, interestingByte(random))
                2 -> if (bytes.isNotEmpty()) bytes.removeAt(position)
                3 -> if (bytes.isNotEmpty()) {
                    val end = minOf(bytes.size, position + random.nextInt(1, 33))
                    bytes.addAll(position, bytes.subList(position, end).toList())
                }
                else -> bytes.subList(position, bytes.size).clear()
            }
        }
        return bytes.toByteArray()
    }

    fun randomBytes(maximumCount: Int, random: Random): ByteArray = ByteArray(random.nextInt(maximumCount + 1)) {
        random.nextInt(256).toByte()
    }

    private fun interestingByte(random: Random): Byte =
        if (random.nextBoolean()) INTERESTING.pick(random).toByte() else random.nextInt(256).toByte()
}

/**
 * Seeded builders of random answers from the pieces each parser looks for: valid and invalid values
 * for every field, repeated and missing fields, and odd spellings.
 */
object RandomAnswers {
    // region SSDP

    private val START_LINES = listOf(
        "HTTP/1.1 200 OK", "HTTP/1.1 200 OK", "http/1.0 200 ok", "HTTP/1.1 200", "NOTIFY * HTTP/1.1",
        "HTTP/1.1 404 Not Found", "M-SEARCH * HTTP/1.1", "NOTIFY *", "",
    )
    private val LOCATIONS = listOf(
        "http://192.168.1.134:8060/", "http://192.168.1.134/", "HTTP://192.168.1.134:1/dial.xml",
        "http://192.168.1.134:65535/a?b#c", "http://192.168.1.135:8060/", "http://10.0.0.1:8060/",
        "https://192.168.1.134:8060/", "http://user:pw@192.168.1.134/", "http://192.168.1.134:0/",
        "http://192.168.1.134:65536/", "http://[fe80::1]:8060/", "http://192.168.001.134/", "//192.168.1.134/",
        "", "%",
    )
    private val TARGETS = listOf("roku:ecp", "upnp:rootdevice", "urn:dial-multiscreen-org:service:dial:1", "", " ")
    private val TEXTS = listOf(
        "Roku/16.1.0 UPnP/1.0", "", "   ", "\u202Eevil", "\u65E5\u672C", "\u007F", "s".repeat(300),
    )
    private val HEADERS: List<Pair<String, List<String>>> = listOf(
        "NTS" to listOf("ssdp:alive", "SSDP:ALIVE", "ssdp:byebye", ""),
        "USN" to listOf("uuid:roku:ecp:X01900ABC123", "uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee::urn:x", "uuid:", "x"),
        "CACHE-CONTROL" to listOf("max-age=1800", "max-age:60", "MAX-AGE = 5", "max-age=", "max-age=12345678", "no-cache"),
        "WAKEUP" to listOf("MAC=02-1a-2b-3c-4d-5e;Timeout=10", "MAC=02:1A:2B:3C:4D:5E", "MAC=zz;Timeout=0", "Timeout=3601"),
        "DLNADeviceName.lge.com" to listOf("%5BLG%5D%20webOS%20TV", "%", "%E2%80%AE%41", "%00", "Plain"),
        "SERVER" to TEXTS,
        "ST" to TARGETS,
        "NT" to TARGETS,
        "LOCATION" to LOCATIONS,
        "X-Other" to TEXTS,
    )

    fun ssdpDatagram(random: Random): ByteArray {
        val lines = ArrayList<String>()
        if (random.nextInt(5) > 0) lines.add("LOCATION: " + LOCATIONS.pick(random))
        if (random.nextInt(5) > 0) lines.add(listOf("ST: ", "ST: ", "ST: ", "NT: ").pick(random) + TARGETS.pick(random))
        repeat(random.nextInt(9)) {
            val (headerName, values) = HEADERS.pick(random)
            val name = if (random.nextBoolean()) headerName else headerName.lowercase()
            lines.add(name + listOf(": ", ":", " : ").pick(random) + values.pick(random))
        }
        lines.shuffle(random)
        val ending = listOf("\r\n", "\r\n", "\n").pick(random)
        return (listOf(START_LINES.pick(random)) + lines + listOf("", "")).joinToString(ending).toByteArray()
    }

    // endregion

    // region JSON

    private val JSON_LITERALS = listOf(
        "null", "true", "false", "0", "-1", "2016", "1e999", "\"\"", "\" \"", "\"tv\"", "\"webOS\"", "\"WEBOS\"",
        "\"true\"", "\"FALSE\"", "\"Samsung SmartTV\"", "\"[TV] Example\"", "\"\\u0000\\u001b\u202E x\"",
        "\"uuid:c0ffee00-0000-4000-8000-000000000001\"", "\"C0FFEE00-0000-4000-8000-000000000001::urn:x\"",
        "\"02:00:00:12:34:56\"", "\"02-00-00-12-34-56\"", "\"zz:zz\"", "\"15_HAWKM_UHD_2D\"", "\"20_NIKEM_UHD\"",
        "\"QE55J6200\"", "\"9_\"", "\"{\\\"remote_touchPad\\\":\\\"true\\\"}\"", "\"{\\\"remote_touchPad\\\":1}\"",
        "\"[[[[\"", "[]", "{}", "[1,2]", "{\"a\":{}}", "\"\\ud800\"", "\"\u65E5\u672C\"",
        "\"telemote-system-info\"", "\"response\"", "\"hello\"",
    )
    val JSON_VALUES: List<String> = JSON_LITERALS + ("\"" + "x".repeat(300) + "\"")
    private val SAMSUNG_FIELDS = listOf(
        "name", "modelName", "model", "id", "duid", "udn", "wifiMac", "TokenAuthSupport", "PowerState", "FrameTVSupport",
    )
    private val LG_HELLO_FIELDS = listOf("deviceOS", "deviceUUID", "deviceOSVersion", "deviceOSVersion")

    /** A JSON object with the [fixed] members and a random value for most of [fields], in any order. */
    fun jsonObject(fixed: List<String>, fields: List<String>, random: Random): String {
        val members = ArrayList(fixed)
        for (field in fields) {
            if (random.nextInt(4) == 0) continue
            members.add("\"$field\":" + JSON_VALUES.pick(random))
        }
        members.shuffle(random)
        return "{" + members.joinToString(",") + "}"
    }

    fun samsungAnswer(random: Random): ByteArray {
        val device = jsonObject(listOf("\"type\":\"Samsung SmartTV\""), SAMSUNG_FIELDS, random)
        val isSupport = JSON_VALUES.pick(random)
        return ("{\"device\":$device,\"isSupport\":$isSupport}").toByteArray()
    }

    fun lgHello(random: Random): String {
        val payload = jsonObject(listOf("\"deviceType\":\"tv\""), LG_HELLO_FIELDS, random)
        return "{\"type\":\"hello\",\"payload\":$payload}"
    }

    fun lgSystemInfo(random: Random): String {
        val payload = jsonObject(emptyList(), listOf("modelName", "modelName"), random)
        return "{\"id\":\"telemote-system-info\",\"type\":\"response\",\"payload\":$payload}"
    }

    /** Eight TV messages: binary junk, the seeds as they are, or mutated seeds. */
    fun lgBatch(seeds: List<ByteArray>, random: Random): List<WebSocketMessage> = List(8) {
        val seed = seeds.pick(random)
        when (random.nextInt(4)) {
            0 -> WebSocketMessage.Binary(Bytes.wrap(Mutator.randomBytes(64, random)))
            1 -> WebSocketMessage.Text(Utf8.decode(seed) ?: "")
            else -> WebSocketMessage.Text(Utf8.decode(Mutator.mutate(seed, random)) ?: "{}")
        }
    }

    // endregion

    // region mDNS

    private val SERVICE_TYPES = MdnsServiceType.ALL + listOf(
        "_androidtvremote2._tcp.", "_SAMSUNGMSF._TCP", "_googlecast._tcp..", "_airplay._udp", "_http._tcp", "",
    )
    private val SERVICE_NAMES = listOf(
        "Living Room TV", "uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee", "687C3C28-B68E-4A1D-9E6B-53F30B319FEE", "",
        " ", "\u0000\u001B[31m", "\u202EVT", "\u30C6\u30EC\u30D3", "n".repeat(300),
    )
    private val TXT_KEYS = listOf("bt", "se", "fn", "md", "id", "manufacturer", "model", "BT", "Fn", "x")
    private val TXT_VALUES = listOf(
        "02:1A:2B:3C:4D:5E", "02-1a-2b-3c-4d-5e", "zz", "http://192.168.1.20:8001/api/v2/", "https://10.0.0.5/",
        "HTTP://169.254.3.4:8001/", "http://8.8.8.8/", "ftp://192.168.1.20/", "http://[fe80::1]/",
        "http://user@192.168.1.20/", "http://192.168.1.20:99999/", "Samsung", "LG Electronics", "Apple Inc.",
        "apple", "Roku", "", " ", "\u0000\u001B", "\u202ETV", "c0ffee00-0000-4000-8000-000000000001",
        "uuid:C0FFEE00-0000-4000-8000-000000000001", "y".repeat(400),
    )

    fun mdnsService(random: Random): MdnsService {
        val entries = LinkedHashMap<String, String>()
        repeat(random.nextInt(7)) {
            entries[TXT_KEYS.pick(random)] = TXT_VALUES.pick(random)
        }
        val name = SERVICE_NAMES.pick(random)
        return MdnsService(name = name, type = SERVICE_TYPES.pick(random), txt = TxtRecord.of(entries))
    }

    // endregion

    // region Interfaces

    private val INTERFACE_NAMES = listOf("wlan0", "en0", "en1", "eth0", "enp3s0", "rmnet0", "pdp_ip0", "tun0", "lo", "WLAN0", "")
    private val PRIVATE_NETWORKS = listOf(0xC0A8_0000L, 0x0A00_0000L, 0xAC10_0000L, 0xA9FE_0000L)

    fun networkInterface(random: Random): NetworkInterface = NetworkInterface(
        name = INTERFACE_NAMES.pick(random),
        address = ipv4Text(random),
        netmask = netmaskText(random),
        isUp = random.nextInt(4) > 0,
        isLoopback = random.nextInt(4) == 0,
    )

    /** Mostly private and link-local addresses, sometimes any address or no address at all. */
    private fun ipv4Text(random: Random): String = when (random.nextInt(4)) {
        0 -> IPv4Host(random.nextLong(0L, 0x1_0000_0000L)).toString()
        1 -> listOf("", "junk", "1.2.3", "256.1.1.1", "::1").pick(random)
        else -> IPv4Host(PRIVATE_NETWORKS.pick(random) or random.nextLong(0L, 0x1_0000L)).toString()
    }

    /** Mostly prefix masks of any length, sometimes non-contiguous masks or no mask at all. */
    private fun netmaskText(random: Random): String = when (random.nextInt(4)) {
        0 -> IPv4Host(random.nextLong(0L, 0x1_0000_0000L)).toString()
        1 -> listOf("", "255.255.255", "junk").pick(random)
        else -> {
            val prefixLength = random.nextInt(33)
            val mask = if (prefixLength == 0) 0L else (0xFFFF_FFFFL shl (32 - prefixLength)) and 0xFFFF_FFFFL
            IPv4Host(mask).toString()
        }
    }

    // endregion
}
