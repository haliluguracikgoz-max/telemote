package app.telemote.core.android

import app.telemote.core.Capability
import app.telemote.core.MacAddress
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin

internal fun sampleDevice(name: String = "Living Room", host: String = "192.168.1.20", mac: MacAddress? = null) =
    TVDevice(tvProtocol = TVProtocol.LgWebOs, name = name, host = host, macAddress = mac)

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

/**
 * A scope for one DataStore store, as the app's process scope. [close] ends it, which releases the
 * file as the end of the process does, so another store may open it.
 */
internal class StoreScope {
    private val job = Job()
    val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + job)

    suspend fun close() {
        job.cancelAndJoin()
    }
}

/** A new AES-256-GCM AEAD in memory: what the Keystore-wrapped keyset gives the app. */
internal fun newAead(): Aead {
    AeadConfig.register()
    val key = KeysetHandle.generateEntryFromParameters(PredefinedAeadParameters.AES256_GCM).withRandomId().makePrimary()
    return KeysetHandle.newBuilder().addEntry(key).build().getPrimitive(RegistryConfiguration.get(), Aead::class.java)
}

internal fun File.text(): String = readBytes().toString(Charsets.UTF_8)

/**
 * Runs [block] with a saved-TV store over [directory], then closes the store, as the end of the
 * process does, so another store may open the file.
 */
internal suspend fun <T> withDeviceStore(directory: File, block: suspend (DataStoreDeviceStore) -> T): T {
    val scope = StoreScope()
    try {
        return block(DataStoreDeviceStore.create(directory, scope.scope))
    } finally {
        scope.close()
    }
}
