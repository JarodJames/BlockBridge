package za.co.dumbdumbdatacenter.blockbridge.protocol

import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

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
    data class Offline(val reason: String) : ProbeResult()
}

/** Strips Minecraft § formatting codes from MOTDs. */
fun stripFormatting(s: String): String = s.replace(Regex("§."), "")

/**
 * Asks a server for its NetherNet status, the same request a console makes before joining.
 * Plain HTTP is tried first because that is Geyser's default; HTTPS second.
 */
class StatusClient(private val timeoutMs: Int = 4000) {
    @Volatile private var preferredScheme = "http"

    fun probe(host: String, port: Int): ProbeResult {
        val schemes = listOf(preferredScheme, if (preferredScheme == "http") "https" else "http")
        var firstFailure: ProbeResult.Offline? = null
        for (scheme in schemes) {
            val result = probeOnce(scheme, host, port)
            if (result is ProbeResult.Online) {
                preferredScheme = scheme
                return result
            }
            if (firstFailure == null) firstFailure = result as ProbeResult.Offline
            // DNS failures are the same for both schemes.
            if ((result as ProbeResult.Offline).reason.startsWith("Can't find")) break
        }
        return firstFailure!!
    }

    private fun probeOnce(scheme: String, host: String, port: Int): ProbeResult {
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
            ProbeResult.Offline("HTTPS failed: ${e.message}")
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
