package app.telemote.approot

import app.telemote.backend.RemoteConfigSnapshot
import app.telemote.core.KillSwitchProvider
import app.telemote.core.TVProtocol
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The remote configuration (`GET /v1/config?platform=android`): the minimum app version, the
 * length of the free window and the per-brand kill switches. The last answer is kept in [file], so
 * a kill switch holds offline and from the first frame of the next launch. The Demo TV is never
 * switched off: it never touches the network. A port of the iOS `RemoteConfigStore`.
 *
 * @param file the cache; null keeps the answer in memory only (tests, previews).
 */
class RemoteConfigStore(
    private val file: File?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : KillSwitchProvider {
    private val snapshot = MutableStateFlow<RemoteConfigSnapshot?>(null)

    /** One refresh or load at a time, so an older answer never overwrites a newer one. */
    private val mutex = Mutex()

    /** The last configuration the server sent (this launch or an earlier one); null before any. */
    val current: StateFlow<RemoteConfigSnapshot?> = snapshot.asStateFlow()

    /**
     * Reads the answer an earlier launch kept. A missing or unreadable cache counts as none: nothing
     * is switched off and no update is required until the server answers.
     */
    suspend fun load() {
        val file = file ?: return
        mutex.withLock {
            if (snapshot.value != null) return
            val cached = withContext(io) {
                try {
                    if (file.isFile) RemoteConfigSnapshot.fromJson(file.readText()) else null
                } catch (_: IOException) {
                    null
                }
            }
            if (cached != null) snapshot.value = cached
        }
    }

    /**
     * Asks the server through [fetch] (which gets the current answer, to revalidate it by its ETag)
     * and keeps the result. On a failure the answer already held stays. Returns whether the server
     * answered.
     */
    suspend fun refresh(fetch: suspend (RemoteConfigSnapshot?) -> RemoteConfigSnapshot): Boolean = mutex.withLock {
        val fresh = try {
            fetch(snapshot.value)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withLock false
        }
        if (fresh != snapshot.value) {
            snapshot.value = fresh
            save(fresh)
        }
        true
    }

    override suspend fun isDisabled(tvProtocol: TVProtocol): Boolean = isDisabledNow(tvProtocol)

    /** Whether the server switched [tvProtocol] off (a firmware update broke it). Never the Demo TV. */
    fun isDisabledNow(tvProtocol: TVProtocol): Boolean =
        tvProtocol != TVProtocol.Demo && snapshot.value?.config?.isKillSwitchOn(tvProtocol.rawValue) == true

    /**
     * The free window the first-run notice states, in hours: the server's, else 24 (ADR 0002).
     * 0 means there is none, and the notice hides itself.
     */
    val freeWindowHours: Int
        get() = snapshot.value?.config?.freeWindowHours ?: DEFAULT_FREE_WINDOW_HOURS

    /** Whether the server's minimum version is newer than [appVersion]. False before any answer. */
    fun requiresUpdate(appVersion: String): Boolean = snapshot.value?.config?.requiresUpdate(appVersion) ?: false

    private suspend fun save(fresh: RemoteConfigSnapshot) {
        val file = file ?: return
        withContext(io) {
            try {
                file.parentFile?.mkdirs()
                val partial = File(file.path + ".partial")
                partial.writeText(fresh.toJson())
                Files.move(
                    partial.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: IOException) {
                // The answer still applies to this launch; the next launch asks the server again.
            }
        }
    }

    companion object {
        /** The free window before the server says otherwise (ADR 0002). */
        const val DEFAULT_FREE_WINDOW_HOURS: Int = 24
    }
}
