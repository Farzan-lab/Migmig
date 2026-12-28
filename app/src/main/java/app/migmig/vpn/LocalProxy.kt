package app.migmig.vpn

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.SSLSocket

/** Talks to the core's private loopback port. The user name selects which route carries the request. */
class LocalProxy(private val port: Int, private val pass: String) {

    private fun connect(user: String, host: String, hostPort: Int, timeoutMs: Int, onOpen: (Socket) -> Unit = {}): Socket {
        val s = Socket()
        try {
            onOpen(s)
            s.connect(InetSocketAddress("127.0.0.1", port), 1000)
            s.soTimeout = timeoutMs
            val auth = Base64.getEncoder().encodeToString("$user:$pass".toByteArray())
            s.getOutputStream().write(
                "CONNECT $host:$hostPort HTTP/1.1\r\nHost: $host:$hostPort\r\nProxy-Authorization: Basic $auth\r\n\r\n".toByteArray(),
            )
            if (!readHead(s.getInputStream()).startsWith2xx()) throw IOException("proxy refused")
            return s
        } catch (e: Exception) {
            s.close()
            throw e
        }
    }

    /** A real round trip to the open internet. Returns milliseconds, or throws. */
    fun ping(user: String, timeoutMs: Int, onOpen: (Socket) -> Unit = {}): Long {
        val t = System.nanoTime()
        connect(user, PING_HOST, 80, timeoutMs, onOpen).use { s ->
            s.getOutputStream().write("GET /generate_204 HTTP/1.1\r\nHost: $PING_HOST\r\nConnection: close\r\n\r\n".toByteArray())
            if (" 204" !in readHead(s.getInputStream()).lineSequence().first()) throw IOException("unexpected reply")
        }
        return (System.nanoTime() - t) / 1_000_000
    }

    /** Small HTTPS download through one route. */
    fun fetch(user: String, url: String, timeoutMs: Int = 15_000): String {
        val u = URL(url)
        val p = if (u.port > 0) u.port else 443
        connect(user, u.host, p, timeoutMs).use { raw ->
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, u.host, p, true) as SSLSocket
            tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            tls.use {
                it.outputStream.write(
                    "GET ${u.file.ifEmpty { "/" }} HTTP/1.1\r\nHost: ${u.host}\r\nUser-Agent: Mozilla/5.0\r\nAccept-Encoding: identity\r\nConnection: close\r\n\r\n".toByteArray(),
                )
                val head = readHead(it.inputStream)
                if (!head.startsWith2xx()) throw IOException("http " + head.lineSequence().first())
                val body = readAll(it.inputStream)
                return String(if (head.contains("transfer-encoding: chunked", true)) unchunk(body) else body, Charsets.UTF_8)
            }
        }
    }

    /** Milliseconds for a small download: this counts both delay and real speed. */
    fun timeDownload(user: String): Long {
        val t = System.nanoTime()
        if (fetch(user, "https://speed.cloudflare.com/__down?bytes=$TEST_BYTES").length < TEST_BYTES) throw IOException("cut off")
        return (System.nanoTime() - t) / 1_000_000
    }

    companion object {
        private const val TEST_BYTES = 400_000
        private const val PING_HOST = "www.gstatic.com"
        private const val MAX_BODY = 1024 * 1024

        /** Recovery path when every server is blocked: the update file itself may still be reachable. */
        fun fetchDirect(url: String, timeoutMs: Int = 8_000): String {
            val c = URL(url).openConnection() as HttpsURLConnection
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.useCaches = false
            try {
                if (c.responseCode != 200) throw IOException("http ${c.responseCode}")
                return c.inputStream.use { String(readAll(it)) }
            } finally {
                c.disconnect()
            }
        }

        private fun String.startsWith2xx() = Regex("^HTTP/1\\.[01] 2\\d\\d").containsMatchIn(this)

        private fun readHead(i: InputStream): String {
            val out = StringBuilder()
            while (!out.endsWith("\r\n\r\n")) {
                val b = i.read()
                if (b < 0 || out.length > 32 * 1024) throw IOException("bad reply")
                out.append(b.toChar())
            }
            return out.toString()
        }

        private fun readAll(i: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = i.read(buf)
                if (n < 0) return out.toByteArray()
                out.write(buf, 0, n)
                if (out.size() > MAX_BODY) throw IOException("too big")
            }
        }

        internal fun unchunk(b: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            var p = 0
            while (true) {
                var e = p
                while (e < b.size && b[e] != '\r'.code.toByte()) e++
                val n = String(b, p, e - p).substringBefore(';').trim().toIntOrNull(16) ?: throw IOException("bad chunk")
                if (n == 0) return out.toByteArray()
                if (n < 0 || n > b.size - e - 2) throw IOException("cut off")
                out.write(b, e + 2, n)
                p = e + 2 + n + 2
            }
        }
    }
}
