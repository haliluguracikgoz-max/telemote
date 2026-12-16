package app.telemote.core

import java.util.concurrent.atomic.AtomicBoolean

/** Ported from RemoteCoreTests/DeviceFakes.swift. */
internal class StoreFailure : Exception("store failure")

/** A device store whose writes can be made to fail. */
internal class FlakyDeviceStore : DeviceStore {
    @Volatile
    private var stored = SavedDevices()
    private val failsSaves = AtomicBoolean(false)

    override suspend fun load(): SavedDevices = stored

    override suspend fun save(devices: SavedDevices) {
        if (failsSaves.get()) throw StoreFailure()
        stored = devices
    }

    fun setFailsSaves(fails: Boolean) {
        failsSaves.set(fails)
    }
}

/** Records the removal hook's calls and fails the first [failures] of them. */
internal class RemovalLog(failures: Int = 0) {
    private val lock = Any()
    private val log = mutableListOf<DeviceId>()
    private var failuresLeft = failures

    val removed: List<DeviceId> get() = synchronized(lock) { log.toList() }

    fun record(id: DeviceId) {
        val fails = synchronized(lock) {
            log += id
            (failuresLeft > 0).also { if (it) failuresLeft -= 1 }
        }
        if (fails) throw StoreFailure()
    }
}

/** A repository over in-memory stores, for tests. */
internal fun inMemoryRepository(
    store: DeviceStore = InMemoryDeviceStore(),
    credentials: CredentialStore = InMemoryCredentialStore(),
    log: RemovalLog = RemovalLog(),
    identities: DeviceIdentityIndex = InMemoryDeviceIdentityIndex(),
    wallClock: () -> Long = System::currentTimeMillis,
) = DeviceRepository(
    store = store,
    credentials = credentials,
    identities = identities,
    onRemove = { log.record(it) },
    wallClock = wallClock,
)

/** Identities in memory that counts its writes and fails every call while [fails] is set. */
internal class RecordingIdentityIndex : DeviceIdentityIndex {
    private val lock = Any()
    private val storage = LinkedHashMap<DeviceId, DeviceIdentity>()
    private var writeCount = 0

    @Volatile
    var fails: Boolean = false

    val writes: Int get() = synchronized(lock) { writeCount }

    override suspend fun identities(): List<DeviceIdentity> {
        check()
        return synchronized(lock) { storage.values.toList() }
    }

    override suspend fun save(identity: DeviceIdentity) {
        check()
        synchronized(lock) {
            writeCount += 1
            storage[identity.id] = identity
        }
    }

    override suspend fun remove(id: DeviceId) {
        check()
        synchronized(lock) {
            writeCount += 1
            storage.remove(id)
        }
    }

    override suspend fun removeAll() {
        check()
        synchronized(lock) {
            writeCount += 1
            storage.clear()
        }
    }

    private fun check() {
        if (fails) throw StoreFailure()
    }
}

/** Credentials in memory whose deletes or reads can be made to fail. */
internal class FlakyCredentialStore : CredentialStore {
    private val lock = Any()
    private val storage = HashMap<DeviceId, DeviceCredentials>()

    @Volatile
    private var failsDeletes = false

    @Volatile
    private var failsReads = false

    fun setFailures(deletes: Boolean, reads: Boolean) {
        failsDeletes = deletes
        failsReads = reads
    }

    override suspend fun credentials(device: DeviceId): DeviceCredentials? {
        if (failsReads) throw StoreFailure()
        return synchronized(lock) { storage[device] }
    }

    override suspend fun setCredentials(credentials: DeviceCredentials?, device: DeviceId) {
        if (credentials == null && failsDeletes) throw StoreFailure()
        synchronized(lock) {
            if (credentials == null) storage.remove(device) else storage[device] = credentials
        }
    }
}

/** The REST uuid of the Samsung TV in the identity tests. */
internal const val SAMSUNG_UUID = "uuid:0f2c4e1a-7b3d-4c5e-9f60-1a2b3c4d5e6f"

/** The MAC address of the TVs in the identity tests. */
internal val IDENTITY_MAC: MacAddress = checkNotNull(MacAddress.parse("AA:BB:CC:DD:EE:01"))

/** A Samsung TV as discovery finds it: a new random id, its REST uuid and its MAC address. */
internal fun foundSamsung(
    id: DeviceId = DeviceId.random(),
    host: String = "192.168.1.20",
    uuid: String = SAMSUNG_UUID,
    mac: MacAddress? = IDENTITY_MAC,
) = TVDevice(
    id = id,
    tvProtocol = TVProtocol.SamsungTizen,
    name = "Samsung",
    host = host,
    macAddress = mac,
    hardwareIds = setOf(uuid),
)

/** A TV with every field set: DeviceStoreTests.fullDevice on iOS. */
internal val FULL_DEVICE: TVDevice = TVDevice(
    tvProtocol = TVProtocol.SamsungTizen,
    manufacturer = "Samsung",
    model = "QN90",
    name = "Samsung TV",
    customName = "Den",
    host = "192.168.1.50",
    port = 8_002,
    macAddress = MacAddress.parse("AA:BB:CC:DD:EE:03"),
    room = "Basement",
    capabilities = setOf(Capability.Dpad, Capability.Volume, Capability.Keyboard),
    lastSeenEpochMillis = 1_800_000_000_000,
    hardwareIds = setOf("uuid:x", "serial:y"),
)
