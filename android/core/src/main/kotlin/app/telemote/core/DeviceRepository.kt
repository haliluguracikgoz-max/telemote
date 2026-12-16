package app.telemote.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The saved TVs: added or updated after discovery and pairing, renamed, placed in rooms, the last
 * used one remembered, removed. Changes run one at a time in call order (a fair lock), and each one
 * is written through the [DeviceStore] before it is published. Removing a TV deletes its credentials
 * and its identity and calls [onRemove], so adapters delete their client identities; a removal that
 * fails is retried at the next load or change. Every saved TV keeps an identity ([DeviceIdentity])
 * in the [DeviceIdentityIndex] (see [rememberedId]). Safe to call from any coroutine.
 *
 * @param onRemove Deletes what adapters keep per TV outside the [CredentialStore] (client
 *   identities). It must not call the repository, and it may run again for a TV it already cleaned
 *   up.
 * @param wallClock The time identities are stamped with, in milliseconds since the Unix epoch.
 */
class DeviceRepository(
    private val store: DeviceStore,
    private val credentials: CredentialStore,
    private val identities: DeviceIdentityIndex = InMemoryDeviceIdentityIndex(),
    private val onRemove: suspend (DeviceId) -> Unit = {},
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private val turns = Mutex()
    private val lock = Any()
    private val mutableSaved = MutableStateFlow(SavedDevices())

    @Volatile
    private var contents: SavedDevices? = null

    /** The kept identities by TV id, read on first use. The repository is their only writer. */
    private var knownIdentities: MutableMap<DeviceId, DeviceIdentity>? = null

    /** True once every saved TV has an identity (see [load]). */
    @Volatile
    private var savedTVsHaveIdentities = false

    /** The saved TVs as last loaded or changed: empty before the first [load]. Collect it for every change. */
    val saved: StateFlow<SavedDevices> = mutableSaved.asStateFlow()

    /**
     * Reads the saved TVs from the store, also again later. Call it at launch; the other methods load
     * on first use. It also finishes removals that failed earlier and, once per repository, gives
     * every saved TV its identity.
     */
    suspend fun load(): SavedDevices {
        val loaded = turns.withLock {
            store.load().also(::publish)
        }
        finishRemovals()
        rememberSavedTVs()
        return contents ?: loaded
    }

    /**
     * The saved TV that is the same TV as [device] (a discovery result or a manual entry): the same
     * id, else the same protocol and MAC address, hardware id or host. Connect with its id, so the
     * TV's stored credentials are used.
     */
    suspend fun deviceMatching(device: TVDevice): TVDevice? = turns.withLock {
        val current = loadedContents()
        DeviceMatching.bestMatch(device, current.devices)?.let { current.devices[it] }
    }

    /**
     * Adds [device], or updates the saved TV that is the same TV (see [deviceMatching]). Fresh data
     * wins, but the user's name and room, a known MAC address, port and capabilities and all hardware
     * ids are kept. When the saved TV had another id, `device.id` replaces it (its credentials are the
     * newest) and the old id's credentials are deleted; its identity moves to the new id. The saved
     * TV's identity becomes the newest (it was just paired).
     *
     * @return The TV as saved.
     */
    suspend fun save(device: TVDevice): TVDevice {
        var result = DeviceMatching.normalized(device)
        change { saved ->
            val draft = saved.copy(pendingRemovals = saved.pendingRemovals.filter { it != device.id })
            val index = DeviceMatching.bestMatch(device, draft.devices)
                ?: return@change draft.copy(devices = draft.devices + result)
            val previous = draft.devices[index]
            result = DeviceMatching.merge(device, previous)
            var next = draft.copy(devices = draft.devices.toMutableList().also { it[index] = result })
            if (previous.id != device.id) {
                val wasLastUsed = next.lastUsedId == previous.id
                // The entry at `index` has the new id now, so only the old id goes.
                next = next.removing(previous.id)
                if (wasLastUsed) next = next.copy(lastUsedId = device.id)
            }
            next
        }
        rememberIdentity(result.id, isNewest = true)
        return result
    }

    /**
     * Saves what a TV reported about itself while connecting (see [TVController.refreshedDevice]):
     * its own name, manufacturer, model, MAC address, capabilities, supported keys and hardware ids.
     * The user's name and room, the address and the order stay. A TV that is not saved is not added;
     * nothing is written when nothing changes. Its identity takes the hardware ids and MAC address it
     * reported.
     *
     * @return The TV as saved, or null when it is not saved.
     */
    suspend fun refresh(reported: TVDevice): TVDevice? {
        val result = updateSaved(reported.id) { DeviceMatching.refreshed(it, reported) }
        if (result != null) rememberIdentity(result.id, isNewest = false)
        return result
    }

    /**
     * Saves the keys a TV reported at a successful connection ([ControllerState.supportedKeys]), so
     * its remote can show them at the next launch before it connects. An empty set never replaces
     * saved keys, and nothing is written when the keys are the same. A TV that is not saved is not
     * added.
     *
     * @return The TV as saved, or null when it is not saved.
     */
    suspend fun saveSupportedKeys(keys: Set<RemoteKey>, id: DeviceId): TVDevice? =
        updateSaved(id) { device -> if (keys.isEmpty()) device else device.copy(supportedKeys = keys) }

    /** Remembers the TV the user picked last. Unknown ids are ignored. */
    suspend fun markUsed(id: DeviceId) {
        change { saved -> if (saved.device(id) != null) saved.copy(lastUsedId = id) else saved }
    }

    /**
     * Sets the user's own name for a TV. Null, an empty name or the TV's own name shows the TV's
     * name again. Names are trimmed and cut to [MAXIMUM_NAME_LENGTH]. Unknown ids are ignored.
     */
    suspend fun rename(id: DeviceId, name: String?) {
        change { saved ->
            saved.replacing(id) { it.copy(customName = DeviceMatching.customName(name, it)) }
        }
    }

    /** Sets the room of a TV; null or an empty name clears it. Unknown ids are ignored. */
    suspend fun setRoom(room: String?, id: DeviceId) {
        change { saved -> saved.replacing(id) { it.copy(room = DeviceMatching.cleanName(room)) } }
    }

    /**
     * Removes a TV, deletes its credentials and its identity, and calls [onRemove]. Unknown ids are
     * ignored.
     */
    suspend fun remove(id: DeviceId) {
        change { saved -> if (saved.device(id) != null) saved.removing(id) else saved }
    }

    /** Removes every saved TV, deletes their credentials and forgets every identity (resetting the app). */
    suspend fun removeAll() {
        change { saved -> saved.devices.fold(saved) { next, device -> next.removing(device.id) } }
        turns.withLock {
            identities.removeAll()
            synchronized(lock) { knownIdentities = HashMap() }
        }
    }

    // Identities

    /**
     * The id the same TV had before its saved entry was lost. [device] is a TV found by discovery or
     * typed in; paired under that id, it uses the secrets still stored there and does not ask again.
     * It returns null when:
     * - a saved TV is the same TV (discovery gives a found TV the saved TV's id);
     * - no identity shares a key with [device]: the same protocol and a hardware id or MAC address,
     *   never the host;
     * - no matching TV has credentials left.
     *
     * The newest identity wins, and the id of a saved TV, or of one being removed, is never returned.
     * It writes nothing.
     */
    suspend fun rememberedId(device: TVDevice): DeviceId? {
        val keys = DeviceIdentity.keys(device)
        if (keys.isEmpty()) return null
        val candidates = turns.withLock {
            val current = loadedContents()
            if (DeviceMatching.bestMatch(device, current.devices) != null) return null
            val taken = current.devices.mapTo(HashSet()) { it.id } + current.pendingRemovals
            identitiesById().values.filter { identity -> identity.id !in taken && identity.keys.any { it in keys } }
        }
        for (identity in candidates.sortedWith(DeviceIdentity.NEWEST_FIRST)) {
            if (credentials.credentials(identity.id) != null) return identity.id
        }
        return null
    }

    // Changes

    /**
     * Applies [body] to the saved TVs and writes the result when it changed, then finishes pending
     * removals. Nothing changes when the write fails.
     */
    private suspend fun change(body: (SavedDevices) -> SavedDevices) {
        turns.withLock {
            val current = loadedContents()
            val next = body(current)
            if (next != current) {
                store.save(next)
                publish(next)
            }
        }
        finishRemovals()
    }

    /** Replaces the saved TV [id] with [transform] of it; written only when that changes it. */
    private suspend fun updateSaved(id: DeviceId, transform: (TVDevice) -> TVDevice): TVDevice? {
        var result: TVDevice? = null
        change { saved ->
            saved.replacing(id) { device -> transform(device).also { result = it } }
        }
        return result
    }

    /** The saved TVs, loaded on first use. Call only during a turn. */
    private suspend fun loadedContents(): SavedDevices {
        contents?.let { return it }
        return store.load().also(::publish)
    }

    private fun publish(next: SavedDevices) {
        contents = next
        mutableSaved.value = next
    }

    /**
     * Deletes the credentials and the identity of removed TVs and calls [onRemove] for each. It runs
     * outside a turn, so a slow hook never blocks other changes; whatever fails stays pending.
     */
    private suspend fun finishRemovals() {
        for (id in contents?.pendingRemovals.orEmpty()) {
            try {
                credentials.setCredentials(null, id)
                identities.remove(id)
                synchronized(lock) { knownIdentities?.remove(id) }
                onRemove(id)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                continue
            }
            dropPendingRemoval(id)
        }
    }

    /**
     * Forgets a finished removal. When the write fails it stays pending, which only repeats the
     * cleanup later.
     */
    private suspend fun dropPendingRemoval(id: DeviceId) {
        turns.withLock {
            val current = contents ?: return
            val index = current.pendingRemovals.indexOf(id)
            if (index < 0) return
            val next = current.copy(pendingRemovals = current.pendingRemovals.filterIndexed { i, _ -> i != index })
            try {
                store.save(next)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                return
            }
            publish(next)
        }
    }

    /**
     * Keeps the identity of the saved TV [id] in step with it; [isNewest] makes it the newest. Best
     * effort: a failure never fails the change that called this, and the next save, refresh or load
     * tries again.
     */
    private suspend fun rememberIdentity(id: DeviceId, isNewest: Boolean) {
        turns.withLock {
            val device = contents?.device(id) ?: return
            try {
                storeIdentity(device, isNewest)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Tried again at the next change.
            }
        }
    }

    /** Gives every saved TV its identity, once per repository. A failure leaves it to the next load. */
    private suspend fun rememberSavedTVs() {
        if (savedTVsHaveIdentities) return
        turns.withLock {
            try {
                for (device in contents?.devices.orEmpty()) {
                    storeIdentity(device, isNewest = false)
                }
                savedTVsHaveIdentities = true
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Tried again at the next load.
            }
        }
    }

    /** Writes the identity of [device] when its keys changed, and always when [isNewest]. Call only during a turn. */
    private suspend fun storeIdentity(device: TVDevice, isNewest: Boolean) {
        val identity = DeviceIdentity.of(device, wallClock()) ?: return
        val known = identitiesById()
        if (!isNewest && known[device.id]?.keys == identity.keys) return
        identities.save(identity)
        synchronized(lock) { knownIdentities?.put(device.id, identity) }
    }

    /** The kept identities by TV id, read on first use. Call only during a turn. */
    private suspend fun identitiesById(): Map<DeviceId, DeviceIdentity> {
        synchronized(lock) { knownIdentities?.let { return it.toMap() } }
        val read = identities.identities()
        val byId = LinkedHashMap<DeviceId, DeviceIdentity>()
        for (identity in read) {
            byId.putIfAbsent(identity.id, identity)
        }
        synchronized(lock) { knownIdentities = byId }
        return byId.toMap()
    }

    companion object {
        /** The longest custom name or room kept, in characters. */
        const val MAXIMUM_NAME_LENGTH: Int = 64
    }
}

/** [this] with the saved TV [id] replaced by [transform] of it; unchanged when [id] is not saved. */
private inline fun SavedDevices.replacing(id: DeviceId, transform: (TVDevice) -> TVDevice): SavedDevices {
    val index = devices.indexOfFirst { it.id == id }
    if (index < 0) return this
    return copy(devices = devices.toMutableList().also { it[index] = transform(it[index]) })
}
