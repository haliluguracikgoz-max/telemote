package app.telemote.core

/**
 * The TVs the user saved, the one they used last, and removed TVs whose secrets are still to be
 * deleted.
 */
data class SavedDevices(
    /** Saved TVs, oldest first. */
    val devices: List<TVDevice> = emptyList(),
    /** The TV the user picked last; the app connects to it at launch. */
    val lastUsedId: DeviceId? = null,
    /**
     * Removed TVs whose credentials and client identities are not deleted yet. The repository
     * retries at the next load or change; the app can ignore this list.
     */
    val pendingRemovals: List<DeviceId> = emptyList(),
) {
    /** The TV the user picked last, if it is still saved. */
    val lastUsed: TVDevice? get() = lastUsedId?.let(::device)

    /** The saved TV with this id. */
    fun device(id: DeviceId): TVDevice? = devices.firstOrNull { it.id == id }

    /** Takes the TV out of the list and queues the deletion of its secrets. */
    internal fun removing(id: DeviceId): SavedDevices = SavedDevices(
        devices = devices.filter { it.id != id },
        lastUsedId = lastUsedId.takeIf { it != id },
        pendingRemovals = if (id in pendingRemovals) pendingRemovals else pendingRemovals + id,
    )
}

/**
 * Where the saved TVs live. The app keeps them in DataStore (core-android); tests and previews use
 * [InMemoryDeviceStore].
 */
interface DeviceStore {
    /**
     * The stored TVs; empty when nothing is saved yet. Damaged data loads as an empty list instead of
     * failing. Throws only when the storage cannot be read.
     */
    suspend fun load(): SavedDevices

    /** Replaces the stored TVs. */
    suspend fun save(devices: SavedDevices)
}

/** Saved TVs kept in memory: tests, previews and the Demo TV. */
class InMemoryDeviceStore(initial: SavedDevices = SavedDevices()) : DeviceStore {
    @Volatile
    private var stored: SavedDevices = initial

    override suspend fun load(): SavedDevices = stored

    override suspend fun save(devices: SavedDevices) {
        stored = devices
    }
}
