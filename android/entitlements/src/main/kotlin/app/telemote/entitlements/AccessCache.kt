package app.telemote.entitlements

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * What the access service keeps between launches for one account, so that the first frame after a cold
 * start (and every launch without internet) already knows the access state.
 */
@Serializable
data class AccessSnapshot(
    /** The backend user id the values belong to. */
    @SerialName("userID") val userId: String,
    val freeWindow: FreeWindow? = null,
    val premium: PremiumStatus? = null,
    val serverClock: ServerClock = ServerClock(),
)

/**
 * Keeps the last [AccessSnapshot]. Calls are synchronous (read at launch without waiting) and must be
 * safe from any thread. The snapshot holds no secrets: an email, token or code never goes into it.
 */
interface AccessCacheStoring {
    /** The stored snapshot, or null when there is none. Throws when the stored one cannot be read. */
    fun load(): AccessSnapshot?

    /** Replaces the stored snapshot. */
    fun save(snapshot: AccessSnapshot)

    /** Removes the stored snapshot (no error when there is none). */
    fun clear()
}

/** An access cache in memory, for tests, previews and screenshots. */
class InMemoryAccessCache(snapshot: AccessSnapshot? = null) : AccessCacheStoring {
    private val storage = AtomicReference(snapshot)

    override fun load(): AccessSnapshot? = storage.get()

    override fun save(snapshot: AccessSnapshot) {
        storage.set(snapshot)
    }

    override fun clear() {
        storage.set(null)
    }
}

/**
 * An access cache in one JSON file. The app chooses the location (its no-backup files folder); the
 * folder is created when needed and every write replaces the file atomically.
 */
class FileAccessCache(val file: File) : AccessCacheStoring {
    private val lock = Any()

    override fun load(): AccessSnapshot? = synchronized(lock) {
        if (!file.exists()) return null
        if (file.length() > AccessSnapshotCoding.MAXIMUM_SIZE) throw SerializationException("Access snapshot too large")
        AccessSnapshotCoding.decode(file.readBytes())
    }

    override fun save(snapshot: AccessSnapshot) {
        val data = AccessSnapshotCoding.encode(snapshot)
        synchronized(lock) {
            val folder = file.absoluteFile.parentFile ?: throw IOException("The access cache has no folder")
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create the access cache folder")
            val temporary = File(folder, "${file.name}.tmp")
            temporary.writeBytes(data)
            try {
                Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (unsupported: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    override fun clear() {
        synchronized(lock) {
            Files.deleteIfExists(file.toPath())
        }
    }
}

/** How snapshots are serialized: JSON, instants as seconds since 1970 (as on iOS). */
internal object AccessSnapshotCoding {
    /** Snapshots larger than this are rejected as corrupt. */
    const val MAXIMUM_SIZE: Int = 64 * 1_024

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(snapshot: AccessSnapshot): ByteArray =
        json.encodeToString(AccessSnapshot.serializer(), snapshot).encodeToByteArray()

    /** Throws [SerializationException] (or `IllegalArgumentException`) for anything but a valid snapshot. */
    fun decode(data: ByteArray): AccessSnapshot {
        if (data.size > MAXIMUM_SIZE) throw SerializationException("Access snapshot too large")
        return json.decodeFromString(AccessSnapshot.serializer(), data.decodeToString())
    }
}
