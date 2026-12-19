package app.telemote.transport.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.UncheckedIOException
import java.net.Socket
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowParcelFileDescriptor

/**
 * The options a TV connection gets once it is open. The kernel's part, that a vanished TV then ends
 * the connection after about 25 s, needs a device: here the system calls are recorded instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [RecordedOptions::class, RecordedCopies::class])
class TcpSilenceLimitTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val connectivity = shadowOf(context.getSystemService(ConnectivityManager::class.java))
    private val wifi: Network = ShadowNetwork.newInstance(101)

    @After
    fun tearDown() {
        RecordedOptions.reset()
        RecordedCopies.reset()
    }

    /** Level, option and value as the kernel counts them (linux/tcp.h), in seconds and milliseconds. */
    private val limits = listOf(
        Triple(IPPROTO_TCP, TCP_KEEPIDLE, 10),
        Triple(IPPROTO_TCP, TCP_KEEPINTVL, 5),
        Triple(IPPROTO_TCP, TCP_KEEPCNT, 3),
        Triple(IPPROTO_TCP, TCP_USER_TIMEOUT, 25_000),
    )

    private val recorded: List<Triple<Int, Int, Int>>
        get() = RecordedOptions.set.map { Triple(it.level, it.option, it.value) }

    /** Every option went to the one copy of the descriptor, which is closed; the app's socket is open. */
    private fun assertOnlyTheCopyIsClosed(socket: Socket) {
        val copy = RecordedCopies.made.single()
        assertTrue(RecordedOptions.set.all { it.descriptor === copy.descriptor })
        assertFalse("the copied descriptor leaks", copy.descriptor.valid())
        assertFalse("the app's socket was closed", socket.isClosed)
    }

    @Test
    fun aConnectedSocketGetsTheLimitsWithoutAKnownNetwork() {
        WifiNetworkBinding(context).use { binding ->
            assertNull(binding.network)
            Socket().use { socket ->
                binding.connected(socket)
                assertTrue(socket.keepAlive)
                assertEquals(limits, recorded)
                assertOnlyTheCopyIsClosed(socket)
            }
        }
    }

    @Test
    fun aConnectedSocketGetsTheLimitsOnTheLocalNetwork() {
        WifiNetworkBinding(context).use { binding ->
            connectivity.networkCallbacks.single().onAvailable(wifi)
            assertEquals(wifi, binding.network)
            Socket().use { socket ->
                binding.connected(socket)
                assertTrue(socket.keepAlive)
                assertEquals(limits, recorded)
                assertOnlyTheCopyIsClosed(socket)
            }
        }
    }

    /** Binding alone sets no limit: TCP_USER_TIMEOUT would also count while the socket connects. */
    @Test
    fun bindingSetsNoLimit() {
        WifiNetworkBinding(context).use { binding ->
            connectivity.networkCallbacks.single().onAvailable(wifi)
            Socket().use { socket -> binding.bind(socket) }
        }
        assertEquals(emptyList<Triple<Int, Int, Int>>(), recorded)
    }

    /** A refused option keeps the system's value; the others are set all the same, and nothing is thrown. */
    @Test
    fun aRefusedOptionStopsNothing() {
        for (refused in limits) {
            RecordedOptions.reset()
            RecordedCopies.reset()
            RecordedOptions.refused += refused.second
            Socket().use { socket ->
                TcpSilenceLimit.set(socket)
                assertTrue(socket.keepAlive)
                assertEquals(limits - refused, recorded)
                assertOnlyTheCopyIsClosed(socket)
            }
        }
    }

    /** No descriptor to set options on: the connection goes on with the system's own limits. */
    @Test
    fun aSocketWithoutADescriptorStaysOpen() {
        val failures = listOf(null, UncheckedIOException(IOException("fcntl failed: EMFILE (Too many open files)")))
        for (failure in failures) {
            RecordedCopies.failure = { failure?.let { throw it } }
            Socket().use { socket ->
                TcpSilenceLimit.set(socket)
                assertTrue(socket.keepAlive)
                assertFalse(socket.isClosed)
            }
            assertEquals(emptyList<Triple<Int, Int, Int>>(), recorded)
        }
    }

    /** A connection the app gave up meanwhile: nothing is thrown. */
    @Test
    fun aClosedSocketIsLeftAlone() {
        val socket = Socket().apply { close() }
        TcpSilenceLimit.set(socket)
        TcpSilenceLimit.set(socket, sdk = Build.VERSION_CODES.P)
        assertTrue(socket.isClosed)
    }

    /**
     * Up to Android 9 `fromSocket` hands out the socket's own descriptor: closing it, or letting the
     * garbage collector do so, would close the connection. It is never called there.
     */
    @Test
    fun upToAndroid9TheSocketKeepsItsDescriptor() {
        for (sdk in Build.VERSION_CODES.O..Build.VERSION_CODES.P) {
            RecordedOptions.reset()
            val file = File.createTempFile("socket", null, context.cacheDir)
            FileOutputStream(file).use { stream ->
                SocketWithStream(stream).use { socket ->
                    TcpSilenceLimit.set(socket, sdk)
                    assertTrue(socket.keepAlive)
                    assertEquals(limits, recorded)
                    assertTrue(RecordedOptions.set.all { it.descriptor === stream.fd })
                    assertTrue("the socket's own descriptor was closed", stream.fd.valid())
                    assertFalse(socket.isClosed)
                }
            }
        }
        assertEquals(emptyList<RecordedCopies.Copy>(), RecordedCopies.made)
    }

    /** A device whose sockets have another kind of stream keeps its own limits. */
    @Test
    fun upToAndroid9AnUnknownStreamStopsNothing() {
        SocketWithStream(OutputStream.nullOutputStream()).use { socket ->
            TcpSilenceLimit.set(socket, sdk = Build.VERSION_CODES.P)
            assertTrue(socket.keepAlive)
            assertFalse(socket.isClosed)
        }
        assertEquals(emptyList<Triple<Int, Int, Int>>(), recorded)
    }

    /** A socket whose output stream is [stream], like the FileOutputStream of Android 8 and 9. */
    private class SocketWithStream(private val stream: OutputStream) : Socket() {
        override fun getOutputStream(): OutputStream = stream
    }

    private companion object {
        const val IPPROTO_TCP = 6
        const val TCP_KEEPIDLE = 4
        const val TCP_KEEPINTVL = 5
        const val TCP_KEEPCNT = 6
        const val TCP_USER_TIMEOUT = 18
    }
}

/** Plays the kernel for `Os.setsockoptInt`: records each option, and refuses those in [refused]. */
@Implements(Os::class)
class RecordedOptions {
    class Option(val descriptor: FileDescriptor, val level: Int, val option: Int, val value: Int)

    companion object {
        val set: MutableList<Option> = Collections.synchronizedList(ArrayList())
        val refused: MutableSet<Int> = Collections.synchronizedSet(HashSet())

        fun reset() {
            set.clear()
            refused.clear()
        }

        @Implementation
        @JvmStatic
        fun setsockoptInt(descriptor: FileDescriptor, level: Int, option: Int, value: Int) {
            if (!descriptor.valid()) throw ErrnoException("setsockopt", OsConstants.EBADF)
            if (option in refused) throw ErrnoException("setsockopt", OsConstants.ENOPROTOOPT)
            set += Option(descriptor, level, option, value)
        }
    }
}

/** `ParcelFileDescriptor.fromSocket` since Android 10: a copy that its caller closes. */
@Implements(ParcelFileDescriptor::class)
class RecordedCopies : ShadowParcelFileDescriptor() {
    class Copy(val descriptor: FileDescriptor)

    companion object {
        val made: MutableList<Copy> = Collections.synchronizedList(ArrayList())

        /** When set, no copy is made: it throws, or returns and `fromSocket` then gives null. */
        var failure: (() -> Unit)? = null

        fun reset() {
            made.clear()
            failure = null
        }

        @Implementation
        @JvmStatic
        fun fromSocket(@Suppress("UNUSED_PARAMETER") socket: Socket): ParcelFileDescriptor? {
            failure?.let {
                it()
                return null
            }
            val file = File.createTempFile("copy", null)
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
                .also { made += Copy(it.fileDescriptor) }
        }
    }
}
