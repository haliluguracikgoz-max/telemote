package app.telemote.transport.android

import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.net.Socket

/**
 * Ends a TCP connection about 25 seconds after its TV vanished without a word (unplugged, or off the
 * Wi-Fi), with the times iOS uses (`TCPOptionsFactory`). Android's own limits are 2 hours for an idle
 * connection and about 15 minutes for data the TV never acknowledges.
 *
 * - Nothing under way: after [KEEP_ALIVE_IDLE_SECONDS] without a sign of the TV the system asks it
 *   every [KEEP_ALIVE_INTERVAL_SECONDS], and [KEEP_ALIVE_COUNT] unanswered probes end the connection.
 * - Data under way, such as a key press: Linux sends no probes while it waits for an acknowledgement
 *   (`tcp_keepalive_timer` in net/ipv4/tcp_timer.c), so TCP_USER_TIMEOUT limits that wait, counted
 *   from the key press. Once set, it also replaces the probe count as the limit for the probes: it
 *   has to be the same total.
 *
 * Reads and writes then fail with ETIMEDOUT, which arrives as `TransportError.TimedOut`.
 */
internal object TcpSilenceLimit {
    private const val KEEP_ALIVE_IDLE_SECONDS = 10
    private const val KEEP_ALIVE_INTERVAL_SECONDS = 5
    private const val KEEP_ALIVE_COUNT = 3
    private const val USER_TIMEOUT_MILLIS =
        (KEEP_ALIVE_IDLE_SECONDS + KEEP_ALIVE_INTERVAL_SECONDS * KEEP_ALIVE_COUNT) * 1_000

    // From linux/tcp.h, the same on every architecture. OsConstants does not have them.
    private const val TCP_KEEPIDLE = 4
    private const val TCP_KEEPINTVL = 5
    private const val TCP_KEEPCNT = 6

    /**
     * Sets the limits on a connected [socket]. Never throws: an option the system refuses keeps the
     * system's own value, and a socket that closed meanwhile shows that on its next read or write.
     * [sdk] is this device's version; tests give others.
     */
    fun set(socket: Socket, sdk: Int = Build.VERSION.SDK_INT) {
        tolerating { socket.keepAlive = true }
        tolerating {
            withDescriptor(socket, sdk) { descriptor ->
                setOption(descriptor, TCP_KEEPIDLE, KEEP_ALIVE_IDLE_SECONDS)
                setOption(descriptor, TCP_KEEPINTVL, KEEP_ALIVE_INTERVAL_SECONDS)
                setOption(descriptor, TCP_KEEPCNT, KEEP_ALIVE_COUNT)
                setOption(descriptor, OsConstants.TCP_USER_TIMEOUT, USER_TIMEOUT_MILLIS)
            }
        }
    }

    private fun setOption(descriptor: FileDescriptor, option: Int, value: Int) {
        tolerating { Os.setsockoptInt(descriptor, OsConstants.IPPROTO_TCP, option, value) }
    }

    /**
     * Runs [action] on a descriptor of [socket]. Since Android 10 that is the copy `fromSocket` makes,
     * closed afterwards. Up to Android 9 `fromSocket` hands out the socket's own descriptor instead,
     * and closing that, or leaving it to the garbage collector, closes the app's connection. There the
     * socket's output stream, a [FileOutputStream], lends the descriptor, and nothing is closed.
     */
    private inline fun withDescriptor(socket: Socket, sdk: Int, action: (FileDescriptor) -> Unit) {
        if (sdk >= Build.VERSION_CODES.Q) {
            ParcelFileDescriptor.fromSocket(socket)?.use { copy -> action(copy.fileDescriptor) }
        } else {
            (socket.getOutputStream() as? FileOutputStream)?.let { stream -> action(stream.fd) }
        }
    }

    private inline fun tolerating(action: () -> Unit) {
        try {
            action()
        } catch (_: Exception) {
            // ErrnoException, SocketException or, from fromSocket, UncheckedIOException: see [set].
        }
    }
}
