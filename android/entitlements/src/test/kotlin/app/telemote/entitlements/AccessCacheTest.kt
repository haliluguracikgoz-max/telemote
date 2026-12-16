package app.telemote.entitlements

import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.days
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Port of the iOS suite `AccessCacheTests`: the access snapshot kept between launches. */
class AccessCacheTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val snapshot = AccessSnapshot(
        userId = "user-1",
        freeWindow = Fixtures.standardWindow,
        premium = Fixtures.activePremium,
    )

    /** A cache file in a folder of its own that does not exist yet; the rule deletes it after the test. */
    private fun makeFileCache(): FileAccessCache =
        FileAccessCache(File(folder.root, "entitlements-tests/Access/access.json"))

    @Test
    fun fileCacheRoundTripsAndClears() {
        val cache = makeFileCache()

        assertNull(cache.load())
        cache.save(snapshot)
        assertEquals(snapshot, cache.load())

        val changed = snapshot.copy(premium = PremiumStatus.inactive(checkedAt = TestTime.after(1.days)))
        cache.save(changed)
        assertEquals(changed, cache.load())

        cache.clear()
        assertNull(cache.load())
        cache.clear()
    }

    @Test
    fun corruptFileFailsToLoad() {
        val cache = makeFileCache()
        Files.createDirectories(cache.file.toPath().parent)
        cache.file.writeText("not json")
        // Any decoding failure: kotlinx.serialization's SerializationException is an IllegalArgumentException.
        assertThrows(IllegalArgumentException::class.java) { cache.load() }
    }

    @Test
    fun oversizedSnapshotIsRejected() {
        val data = ByteArray(AccessSnapshotCoding.MAXIMUM_SIZE + 1) { 0x20 }
        assertThrows(SerializationException::class.java) { AccessSnapshotCoding.decode(data) }

        // A valid snapshot padded past the limit is refused too, so the size alone rejects it; the file cache
        // refuses such a file before reading it.
        val padded = AccessSnapshotCoding.encode(snapshot) + ByteArray(AccessSnapshotCoding.MAXIMUM_SIZE) { 0x20 }
        assertThrows(SerializationException::class.java) { AccessSnapshotCoding.decode(padded) }
        val cache = makeFileCache()
        Files.createDirectories(cache.file.toPath().parent)
        cache.file.writeBytes(padded)
        assertThrows(SerializationException::class.java) { cache.load() }
    }

    @Test
    fun inMemoryCache() {
        val cache = InMemoryAccessCache()
        assertNull(cache.load())
        cache.save(snapshot)
        assertEquals(snapshot, cache.load())
        cache.clear()
        assertNull(cache.load())
    }

    @Test
    fun snapshotHoldsNoPersonalData() {
        val json = AccessSnapshotCoding.encode(snapshot).decodeToString()
        assertFalse(json, json.contains("@"))
        assertTrue(json, json.contains("user-1"))
    }
}
