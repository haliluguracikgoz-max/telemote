package app.telemote.analytics

import app.telemote.backend.AnalyticsEvent
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The usage events waiting to be sent (ADR 0004), in their wire form, kept in a JSON file so they
 * survive a quit. At most [CAPACITY] events: the oldest go first. Only [UsageAnalytics] uses it, under
 * its lock, and only while the user shares usage and diagnostics. The file is read on first use.
 *
 * @param file where the events live; null keeps them in memory only (tests).
 */
class EventQueue(private val file: File?) {
    private var loaded: List<AnalyticsEvent>? = null

    /** The events waiting, oldest first. */
    val events: List<AnalyticsEvent>
        get() = loaded ?: load().also { loaded = it }

    fun append(event: AnalyticsEvent) {
        update((events + event).takeLast(CAPACITY))
    }

    /** Removes the first [count] events: a batch the server answered. */
    fun removeFirst(count: Int) {
        update(events.drop(count.coerceIn(0, events.size)))
    }

    /** Deletes every event and the file, at once, without reading the file first. */
    fun removeAll() {
        update(emptyList())
    }

    private fun update(events: List<AnalyticsEvent>) {
        loaded = events
        save(events)
    }

    private fun save(events: List<AnalyticsEvent>) {
        val file = file ?: return
        if (events.isEmpty()) {
            file.delete()
            return
        }
        try {
            file.parentFile?.mkdirs()
            val partial = File(file.path + PARTIAL_SUFFIX)
            partial.writeText(AnalyticsEvent.encode(events))
            Files.move(partial.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (failure: IOException) {
            // The events stay in memory for this run; the next save writes them again.
        }
    }

    /** The events in the file; a file that cannot be read is deleted. */
    private fun load(): List<AnalyticsEvent> {
        val file = file ?: return emptyList()
        if (!file.exists()) return emptyList()
        val events = try {
            if (file.length() > MAXIMUM_FILE_BYTES) null else AnalyticsEvent.decode(file.readText())
        } catch (failure: IOException) {
            null
        }
        if (events.isNullOrEmpty()) {
            file.delete()
            return emptyList()
        }
        return events.takeLast(CAPACITY)
    }

    companion object {
        /** About two weeks of normal use; the server takes events up to 30 days old. */
        const val CAPACITY: Int = 500

        /** Far above what [CAPACITY] events take: a larger file is not ours. */
        private const val MAXIMUM_FILE_BYTES: Long = 2L * 1024 * 1024
        private const val PARTIAL_SUFFIX = ".partial"
    }
}
