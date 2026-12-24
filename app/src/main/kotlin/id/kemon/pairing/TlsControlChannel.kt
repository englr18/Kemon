package id.kemon.pairing

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/** The TCP + TLS control channel (FR-03) behind [ControlChannel]. */
class TlsControlChannel(
    private val sslContext: SSLContext,
    private val connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    /** Read timeout for socket reads; 0 waits forever (pairing needs human time). */
    private val readTimeoutMs: Int = 0,
) : ControlChannel {
    private var socket: SSLSocket? = null
    private var reader: BufferedReader? = null
    private var writer: OutputStreamWriter? = null

    override fun connect(host: String, port: Int) {
        val raw = Socket().apply { connect(InetSocketAddress(host, port), connectTimeoutMs) }
        val tls = sslContext.socketFactory.createSocket(raw, host, port, true) as SSLSocket
        // The agent accepts TLS 1.3 only; never downgrade to 1.2 here.
        tls.enabledProtocols = arrayOf("TLSv1.3")
        if (readTimeoutMs > 0) tls.soTimeout = readTimeoutMs
        tls.startHandshake()
        socket = tls
        reader = BufferedReader(InputStreamReader(tls.inputStream, StandardCharsets.UTF_8))
        writer = OutputStreamWriter(tls.outputStream, StandardCharsets.UTF_8)
    }

    override fun peerCertificateDer(): ByteArray =
        (socket?.session?.peerCertificates?.firstOrNull() as? X509Certificate)?.encoded
            ?: error("no peer certificate in the TLS handshake")

    override fun send(message: ControlMessage) {
        val out = writer ?: error("control channel is not connected")
        out.write(message.toJson())
        out.write("\n")
        out.flush()
    }

    override fun receive(): ControlMessage? = reader?.readLine()?.let(ControlMessage::fromJson)

    /**
     * Closes every layer and never throws. The socket close writes a TLS
     * close_notify, which can throw on any thread (and is a network
     * operation StrictMode rejects outright on the main thread) — teardown
     * is best-effort, so a failure here must never reach the caller. The
     * fields are nulled first so a retry is a no-op.
     */
    override fun close() {
        val r = reader
        val w = writer
        val s = socket
        reader = null
        writer = null
        socket = null
        runCatching { r?.close() }
        runCatching { w?.close() }
        runCatching { s?.close() }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000
    }
}
