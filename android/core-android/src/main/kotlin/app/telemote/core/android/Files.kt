package app.telemote.core.android

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Where the stores keep their files: `files/datastore`, as DataStore's own helpers do. */
internal fun dataStoreDirectory(context: Context): File = File(context.applicationContext.filesDir, "datastore")

/** Reads at most [limit] bytes: enough to tell that a file is over a limit without reading all of it. */
internal fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(BUFFER_SIZE)
    while (out.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (count < 0) break
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

/**
 * Copies a damaged [file] to [aside], replacing an earlier copy, before its store starts over. Best
 * effort: a failure only loses the copy.
 */
internal fun keepAside(file: File, aside: File) {
    try {
        if (file.exists()) file.copyTo(aside, overwrite = true)
    } catch (_: IOException) {
        // Only the copy is lost.
    }
}

private const val BUFFER_SIZE = 8 * 1_024
