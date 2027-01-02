package za.co.dumbdumbdatacenter.blockbridge.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * The status a NetherNet server reports on `GET /v1/join` (Geyser's built-in signaling,
 * go-nethernet's endpoint.Status).
 */
data class ServerStatus(
    val name: String,
    val protocol: Int,
    val version: String,
    val level: String,
    val players: Int,
    val maxPlayers: Int,
    val gameType: Int,
) {
    companion object {
        fun parse(json: String): ServerStatus {
            val o = try {
                JSONObject(json)
            } catch (e: Exception) {
                throw ProtocolException("status is not JSON: ${e.message}", e)
            }
            return ServerStatus(
                name = o.optString("name", ""),
                protocol = o.optInt("protocol", 0),
                version = o.optString("version", ""),
                level = o.optString("level", ""),
                players = o.optInt("players", 0),
                maxPlayers = o.optInt("maxPlayers", 0),
                gameType = o.optInt("gameType", 0),
            )
        }
    }
}

sealed class ProbeResult {
    data class Online(val status: ServerStatus, val latencyMs: Long, val scheme: String) : ProbeResult()

    /** [badCertificate]: the server speaks HTTPS, but this phone doesn't trust its certificate. */
    data class Offline(val reason: String, val badCertificate: Boolean = false) : ProbeResult()
}

/** Why consoles on 1.26.70 or newer, which refuse plain HTTP, can't join a server that is online. */
enum class HttpsProblem {
    NO_HTTPS,
    BAD_CERTIFICATE;

    fun message(host: String): String = when {
        this == BAD_CERTIFICATE -> "Consoles on Minecraft 1.26.70 or newer probably can't join. ${badCertificateReason(host)}"
        isIpAddress(host) -> "Consoles on Minecraft 1.26.70 or newer can't join this server: they need HTTPS, which usually " +
            "works only with a host name. If the server has one, add it by that name instead of its IP address."
        else -> "Consoles on Minecraft 1.26.70 or newer can't join this server, because it doesn't use HTTPS. " +
            "If it isn't your server, ask its owner to turn on HTTPS."
    }
}

internal fun badCertificateReason(host: String): String = if (isIpAddress(host)) {
    "The server's HTTPS certificate doesn't cover its IP address. Add the server by its host name instead."
} else {
    "This phone doesn't trust the server's HTTPS certificate. It may have expired, or be for another name."
}

internal fun isIpAddress(host: String): Boolean =
    host.contains(':') || Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(host)

/** True if the connection failed on the certificate itself, not because the port doesn't speak TLS. */
internal fun isCertificateFailure(e: Throwable): Boolean =
    generateSequence(e) { it.cause }.take(10).any {
        it is CertificateException || it is CertPathValidatorException || it is SSLPeerUnverifiedException
    }

/** Strips Minecraft § formatting codes from MOTDs. */
fun stripFormatting(s: String): String = s.replace(Regex("§."), "")

/**
 * Asks a server for its NetherNet status, the same request a console makes before joining.
 * [request] makes one request to a scheme, host and port; tests replace it.
 */
class StatusClient(
    private val request: (scheme: String, host: String, port: Int) -> ProbeResult = StatusRequest()::get,
) {
    @Volatile private var preferredScheme = "http"

    /** Plain HTTP is tried first because that is Geyser's default; HTTPS second. */
    fun probe(host: String, port: Int): ProbeResult {
        val schemes = listOf(preferredScheme, if (preferredScheme == "http") "https" else "http")
        var failure: ProbeResult.Offline? = null
        for (scheme in schemes) {
            when (val result = request(scheme, host, port)) {
                is ProbeResult.Online -> {
                    preferredScheme = scheme
                    return result
                }
                is ProbeResult.Offline -> {
                    // A bad certificate explains more than plain HTTP being refused on the same port.
                    if (failure == null || result.badCertificate) failure = result
                    // DNS failures are the same for both schemes.
                    if (result.reason.startsWith("Can't find")) break
                }
            }
        }
        return failure!!
    }

    /**
     * Whether a console that only accepts HTTPS could join a server that answered on plain HTTP.
     * Null means it could. Looks where the console does: the server's own port and, for the default
     * port, also 443, where a reverse proxy may serve HTTPS.
     */
    suspend fun httpsProblem(host: String, port: Int): HttpsProblem? = coroutineScope {
        val own = async(Dispatchers.IO) { request("https", host, port) }
        val proxy = if (port == DEFAULT_PORT) async(Dispatchers.IO) { request("https", host, 443) } else null
        val result = own.await()
        when {
            result is ProbeResult.Online || proxy?.await() is ProbeResult.Online -> null
            // A bad certificate on 443 says nothing: that may be an unrelated website.
            result is ProbeResult.Offline && result.badCertificate -> HttpsProblem.BAD_CERTIFICATE
            else -> HttpsProblem.NO_HTTPS
        }
    }

    private companion object {
        const val DEFAULT_PORT = 19132
    }
}

/** One `GET /v1/join`. */
internal class StatusRequest(private val timeoutMs: Int = 4000) {
    fun get(scheme: String, host: String, port: Int): ProbeResult {
        val url = URL("$scheme://${hostForUrl(host)}:$port/v1/join")
        val started = System.nanoTime()
        var conn: HttpURLConnection? = null
        return try {
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                requestMethod = "GET"
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "libhttpclient/1.0.0.0")
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            when {
                code == 200 -> {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val latency = (System.nanoTime() - started) / 1_000_000
                    ProbeResult.Online(ServerStatus.parse(body), latency, scheme)
                }
                code == 404 -> ProbeResult.Offline("Server answered, but NetherNet signaling is not enabled (HTTP 404)")
                code == 426 -> ProbeResult.Offline("Server only accepts HTTPS (HTTP 426)")
                else -> ProbeResult.Offline("Server error (HTTP $code)")
            }
        } catch (e: UnknownHostException) {
            ProbeResult.Offline("Can't find $host (DNS lookup failed)")
        } catch (e: ConnectException) {
            ProbeResult.Offline("Connection refused on TCP $port: is the port forwarded and Geyser running?")
        } catch (e: SocketTimeoutException) {
            ProbeResult.Offline("Server not responding (no answer on TCP $port)")
        } catch (e: NoRouteToHostException) {
            ProbeResult.Offline("No route to $host")
        } catch (e: SSLException) {
            if (isCertificateFailure(e)) {
                ProbeResult.Offline(badCertificateReason(host), badCertificate = true)
            } else {
                ProbeResult.Offline("HTTPS failed: ${e.message}")
            }
        } catch (e: ProtocolException) {
            ProbeResult.Offline("Server sent an invalid status: ${e.message}")
        } catch (e: IOException) {
            ProbeResult.Offline("Network error: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            conn?.disconnect()
        }
    }

    private fun hostForUrl(host: String) = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
}
