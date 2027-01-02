package za.co.dumbdumbdatacenter.blockbridge.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.security.cert.CertificateException
import java.util.concurrent.ConcurrentLinkedQueue
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.concurrent.thread

class StatusClientTest {
    private val status = ServerStatus("Server", 2259, "26.70", "Geyser", 1, 20, 0)
    private val refused = ProbeResult.Offline("Connection refused")
    private val untrusted = ProbeResult.Offline("certificate", badCertificate = true)
    private val asked = ConcurrentLinkedQueue<String>()

    /** A client whose server answers only on [online], e.g. "http:19132". */
    private fun client(vararg online: String, failures: Map<String, ProbeResult.Offline> = emptyMap()) =
        StatusClient { scheme, _, port ->
            val key = "$scheme:$port"
            asked += key
            if (key in online) ProbeResult.Online(status, 5, scheme) else failures[key] ?: refused
        }

    private fun StatusClient.problem(host: String = "play.example.com", port: Int = 19132) =
        runBlocking { httpsProblem(host, port) }

    @Test
    fun plainHttpServerHasNoHttps() {
        val c = client("http:19132")
        assertEquals("http", (c.probe("play.example.com", 19132) as ProbeResult.Online).scheme)
        assertEquals(HttpsProblem.NO_HTTPS, c.problem())
    }

    @Test
    fun httpsOnTheServersPortIsFine() {
        val c = client("https:19132")
        assertEquals("https", (c.probe("play.example.com", 19132) as ProbeResult.Online).scheme)
        assertNull(c.problem())
    }

    @Test
    fun httpsOn443CountsOnlyForTheDefaultPort() {
        assertNull(client("http:19132", "https:443").problem())

        asked.clear()
        assertEquals(HttpsProblem.NO_HTTPS, client("http:19140", "https:443").problem(port = 19140))
        assertEquals(listOf("https:19140"), asked.toList()) // a console doesn't try 443 here either
    }

    @Test
    fun badCertificateMattersOnTheServersPortButNotOn443() {
        assertEquals(HttpsProblem.BAD_CERTIFICATE, client("http:19132", failures = mapOf("https:19132" to untrusted)).problem())
        assertEquals(HttpsProblem.NO_HTTPS, client("http:19132", failures = mapOf("https:443" to untrusted)).problem())
        assertNull(client("http:19132", "https:443", failures = mapOf("https:19132" to untrusted)).problem())
    }

    @Test
    fun offlineReasonPrefersTheBadCertificate() {
        assertEquals(untrusted, client(failures = mapOf("https:19132" to untrusted)).probe("play.example.com", 19132))
        val first = ProbeResult.Offline("first")
        assertEquals(first, client(failures = mapOf("http:19132" to first)).probe("play.example.com", 19132))
    }

    @Test
    fun unknownHostIsAskedOnce() {
        val dns = ProbeResult.Offline("Can't find nope.example.com (DNS lookup failed)")
        assertEquals(dns, client(failures = mapOf("http:19132" to dns)).probe("nope.example.com", 19132))
        assertEquals(listOf("http:19132"), asked.toList())
    }

    @Test
    fun messagesSuggestTheHostNameForIpAddresses() {
        for (p in HttpsProblem.entries) {
            assertTrue(p.message("play.example.com").contains("1.26.70"))
            assertFalse(p.message("play.example.com").contains("host name"))
            assertTrue(p.message("41.13.2.9").contains("host name"))
            assertTrue(p.message("2001:db8::1").contains("host name"))
        }
        assertFalse(isIpAddress("1.2.3.example.com"))
    }

    @Test
    fun recognisesCertificateFailures() {
        assertTrue(isCertificateFailure(SSLHandshakeException("x").initCause(CertificateException("no trust anchor"))))
        assertTrue(isCertificateFailure(SSLPeerUnverifiedException("Hostname not verified")))
        assertFalse(isCertificateFailure(SSLException("Unable to parse TLS packet header")))
    }

    @Test
    fun realPlainHttpServerIsReportedWhetherItRejectsTlsOrHangs() {
        for (answerGarbage in listOf(true, false)) {
            PlainHttpServer(answerGarbage).use { server ->
                val c = StatusClient(StatusRequest(timeoutMs = 700)::get)
                val online = c.probe("127.0.0.1", server.port) as ProbeResult.Online
                assertEquals("http", online.scheme)
                assertEquals("26.70", online.status.version)
                assertEquals(HttpsProblem.NO_HTTPS, c.problem("127.0.0.1", server.port))
            }
        }
    }

    /** Speaks only plain HTTP. A TLS hello gets a 400, or no answer at all. */
    private class PlainHttpServer(private val answerGarbage: Boolean) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = try { socket.accept() } catch (_: Exception) { break }
                    thread(isDaemon = true) { runCatching { client.use { answer(it) } } }
                }
            }
        }

        private fun answer(client: java.net.Socket) {
            val buf = ByteArray(4096)
            val n = client.getInputStream().read(buf)
            val out = client.getOutputStream()
            if (String(buf, 0, n, Charsets.ISO_8859_1).startsWith("GET /v1/join ")) {
                val body = """{"name":"Test","protocol":2259,"version":"26.70","level":"L","players":0,"maxPlayers":5,"gameType":0}"""
                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
            } else if (answerGarbage) {
                out.write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            } else {
                client.getInputStream().read(buf) // waits for the client to give up
            }
            out.flush()
        }

        override fun close() = socket.close()
    }
}
