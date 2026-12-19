package app.telemote.transport

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory
import javax.net.ssl.SSLSocket

/**
 * Binds sockets to the network that LAN traffic must use. On Android, `:transport-android` binds them
 * to Wi-Fi, so TV connections stay on the local network while mobile data is on, and limits how long
 * a TCP connection outlives a TV that vanished. [SYSTEM] leaves both to the system.
 */
interface SocketBinding {
    /** Binds an unconnected TCP socket. */
    fun bind(socket: Socket)

    /** Binds an unconnected UDP socket. */
    fun bind(socket: DatagramSocket)

    /**
     * Sets platform options on a TCP [socket] that has just connected, before TLS and the first byte.
     * Only now, because an option may also count while connecting (Linux's TCP_USER_TIMEOUT does) and
     * would then compete with the connect timeout. Returns at once and never throws: a connection
     * without its options still works.
     */
    fun connected(socket: Socket) = Unit

    companion object {
        /** The system's default routing and options. */
        val SYSTEM: SocketBinding = object : SocketBinding {
            override fun bind(socket: Socket) = Unit

            override fun bind(socket: DatagramSocket) = Unit
        }
    }
}

/** A plain TCP socket that tells [binding] once it has connected, whoever connects it (OkHttp does). */
private class BoundSocket(private val binding: SocketBinding) : Socket() {
    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        super.connect(endpoint, timeout)
        binding.connected(this)
    }
}

/**
 * Plain TCP sockets for OkHttp's HTTP client, bound with [binding] before they connect. One instance
 * serves every plain request of a client, so OkHttp can keep its connections alive.
 */
internal class BindingSocketFactory(private val binding: SocketBinding) : SocketFactory() {
    override fun createSocket(): Socket = BoundSocket(binding).also { socket ->
        binding.bind(socket)
        socket.tcpNoDelay = true // a key press goes out at once
    }

    override fun createSocket(host: String?, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        createSocket(host, port)

    override fun createSocket(host: InetAddress?, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        createSocket(address, port)
}

/**
 * Sockets for OkHttp's WebSocket client and TLS requests: each [LayeredSocket] connects a socket bound with
 * [binding], completes TLS itself when [tls] is set (OkHttp then speaks plain HTTP/1.1 over it) and
 * reads through [inputFilter].
 */
internal class LayeredSocketFactory(
    private val binding: SocketBinding,
    private val tls: TlsClientSetup?,
    private val handshakeTimeoutMillis: Int,
    private val inputFilter: (InputStream) -> InputStream,
) : SocketFactory() {
    override fun createSocket(): Socket = LayeredSocket(binding, tls, handshakeTimeoutMillis, inputFilter = inputFilter)

    override fun createSocket(host: String?, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        createSocket(host, port)

    override fun createSocket(host: InetAddress?, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        createSocket(address, port)
}

/**
 * A socket facade: [connect] connects [raw], the real socket, bound with [binding] and, with [tls],
 * completes the TLS handshake on it; reads go through [inputFilter]. OkHttp only connects, reads,
 * writes, sets timeouts and closes; the rest delegates to the live socket. The facade itself never
 * opens a socket.
 */
internal class LayeredSocket(
    private val binding: SocketBinding,
    private val tls: TlsClientSetup?,
    private val handshakeTimeoutMillis: Int,
    private val raw: Socket = Socket(),
    private val inputFilter: (InputStream) -> InputStream,
) : Socket() {
    @Volatile
    private var secure: SSLSocket? = null
    private var filteredInput: InputStream? = null

    private val live: Socket get() = secure ?: raw

    override fun connect(endpoint: SocketAddress?) {
        connect(endpoint, 0)
    }

    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        binding.bind(raw)
        raw.connect(endpoint, timeout)
        raw.tcpNoDelay = true
        raw.keepAlive = true
        binding.connected(raw)
        if (tls != null) {
            secure = tls.handshake(raw, handshakeTimeoutMillis)
        }
    }

    override fun getInputStream(): InputStream = synchronized(this) {
        filteredInput ?: inputFilter(live.getInputStream()).also { filteredInput = it }
    }

    override fun getOutputStream(): OutputStream = live.getOutputStream()

    /**
     * Closes the TCP socket before the TLS layer, so a TLS close never waits on a peer that stopped
     * reading. The facade's own socket is closed too, should a caller have touched it.
     */
    override fun close() {
        try {
            super.close()
        } finally {
            try {
                raw.close()
            } finally {
                try {
                    secure?.close()
                } catch (_: IOException) {
                    // The TCP socket is closed already: the TLS layer has nothing left to send.
                }
            }
        }
    }

    override fun setSoTimeout(timeout: Int) {
        live.soTimeout = timeout
    }

    override fun getSoTimeout(): Int = live.soTimeout

    override fun isConnected(): Boolean = raw.isConnected

    override fun isBound(): Boolean = raw.isBound

    override fun isClosed(): Boolean = raw.isClosed || secure?.isClosed == true

    override fun isInputShutdown(): Boolean = live.isInputShutdown

    override fun isOutputShutdown(): Boolean = live.isOutputShutdown

    override fun shutdownInput() {
        live.shutdownInput()
    }

    override fun shutdownOutput() {
        live.shutdownOutput()
    }

    override fun getInetAddress(): InetAddress? = raw.inetAddress

    override fun getPort(): Int = raw.port

    override fun getLocalAddress(): InetAddress? = raw.localAddress

    override fun getLocalPort(): Int = raw.localPort

    override fun getRemoteSocketAddress(): SocketAddress? = raw.remoteSocketAddress

    override fun getLocalSocketAddress(): SocketAddress? = raw.localSocketAddress

    override fun setTcpNoDelay(on: Boolean) {
        raw.tcpNoDelay = on
    }

    override fun getTcpNoDelay(): Boolean = raw.tcpNoDelay

    override fun setKeepAlive(on: Boolean) {
        raw.keepAlive = on
    }

    override fun getKeepAlive(): Boolean = raw.keepAlive

    override fun toString(): String = "LayeredSocket(tls=${tls != null})"
}
