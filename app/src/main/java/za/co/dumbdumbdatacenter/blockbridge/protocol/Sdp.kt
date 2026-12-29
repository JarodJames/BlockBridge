package za.co.dumbdumbdatacenter.blockbridge.protocol

/** What the bridge needs to know about a console's SDP offer, mostly for logging and sanity checks. */
data class OfferInfo(
    val mediaSections: Int,
    val ufrag: String?,
    val hasPassword: Boolean,
    val fingerprints: List<String>,
    val setup: String?,
    val maxMessageSize: Int?,
    /** Consoles joining a LAN world are not expected to send one (see PROTOCOL_FINDINGS.md). */
    val hasIdentity: Boolean,
    val inlineCandidates: List<String>,
) {
    fun problems(): List<String> = buildList {
        if (mediaSections != 1) add("expected 1 media section, got $mediaSections")
        if (ufrag == null || !hasPassword) add("missing ICE credentials")
        if (fingerprints.isEmpty()) add("missing DTLS fingerprint")
        if (setup == null) add("missing a=setup")
    }
}

/** A parsed ICE candidate, enough to filter and rank them. */
data class Candidate(
    val foundation: String,
    val component: Int,
    val transport: String,
    val priority: Long,
    val address: String,
    val port: Int,
    val type: String,
) {
    val isIpv4: Boolean get() = IPV4.matches(address)
    val isPrivateIpv4: Boolean
        get() {
            if (!isIpv4) return false
            val p = address.split('.').map { it.toInt() }
            return p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168)
        }

    companion object {
        private val IPV4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

        /** Parses `candidate:...` or `a=candidate:...`; returns null when it is not a candidate. */
        fun parse(line: String): Candidate? {
            val trimmed = line.trim().removePrefix("a=")
            if (!trimmed.startsWith("candidate:")) return null
            val text = trimmed.removePrefix("candidate:")
            val f = text.split(' ').filter { it.isNotEmpty() }
            if (f.size < 8 || f[6] != "typ") return null
            return Candidate(
                foundation = f[0],
                component = f[1].toIntOrNull() ?: return null,
                transport = f[2].lowercase(),
                priority = f[3].toLongOrNull() ?: return null,
                address = f[4],
                port = f[5].toIntOrNull() ?: return null,
                type = f[7],
            )
        }
    }
}

object Sdp {
    /**
     * A LAN Message may declare at most 1140 bytes; consoles silently drop answers bigger than
     * that (NetherNetProxy, observed on 26.60). The limit covers the whole signal text, and
     * "CONNECTRESPONSE <up to 20 digits> " takes 37 of those bytes, so the SDP gets 1080.
     */
    const val MAX_LAN_ANSWER_BYTES = 1080

    fun lines(sdp: String): List<String> = sdp.split('\n').map { it.trimEnd('\r') }.filter { it.isNotEmpty() }

    fun parseOffer(sdp: String): OfferInfo {
        var media = 0
        var ufrag: String? = null
        var pwd = false
        var setup: String? = null
        var maxMessage: Int? = null
        var identity = false
        val fingerprints = ArrayList<String>()
        val candidates = ArrayList<String>()
        for (line in lines(sdp)) {
            when {
                line.startsWith("m=") -> media++
                line.startsWith("a=ice-ufrag:") -> ufrag = line.substringAfter(':')
                line.startsWith("a=ice-pwd:") -> pwd = true
                line.startsWith("a=fingerprint:") -> fingerprints += line.substringAfter(':')
                line.startsWith("a=setup:") -> setup = line.substringAfter(':')
                line.startsWith("a=max-message-size:") -> maxMessage = line.substringAfter(':').toIntOrNull()
                line.startsWith("a=identity:") -> identity = true
                line.startsWith("a=candidate:") -> candidates += line.removePrefix("a=")
            }
        }
        return OfferInfo(media, ufrag, pwd, fingerprints, setup, maxMessage, identity, candidates)
    }

    /**
     * Candidates worth offering to a console on the same Wi-Fi: UDP over IPv4, host or
     * server-reflexive, not loopback or link-local. Private (RFC 1918) addresses come first.
     */
    fun lanCandidates(candidates: List<String>, max: Int = 3): List<String> = candidates
        .mapNotNull { line -> Candidate.parse(line)?.let { line to it } }
        .filter { (_, c) ->
            c.transport == "udp" && c.component == 1 && c.isIpv4 && (c.type == "host" || c.type == "srflx") &&
                !c.address.startsWith("127.") && !c.address.startsWith("169.254.") && c.address != "0.0.0.0"
        }
        .distinctBy { (_, c) -> c.address to c.port }
        .sortedWith(compareByDescending<Pair<String, Candidate>> { it.second.isPrivateIpv4 }
            .thenByDescending { it.second.type == "host" }
            .thenByDescending { it.second.priority })
        .take(max)
        .map { (line, _) -> line.removePrefix("a=").let { if (it.startsWith("candidate:")) it else "candidate:$it" } }

    /**
     * Rewrites libwebrtc's answer for a LAN console: replaces whatever candidates it contains with
     * [candidates] (inline, as NetherNetProxy does, followed by a=end-of-candidates when [inline]),
     * and drops optional lines until it fits in [maxBytes].
     */
    fun compactAnswer(answer: String, candidates: List<String>, inline: Boolean = true, maxBytes: Int = MAX_LAN_ANSWER_BYTES): String {
        val base = lines(answer).filterNot { it.startsWith("a=candidate:") || it == "a=end-of-candidates" }
        var kept = if (inline) candidates else emptyList()
        while (true) {
            val text = build(base, kept, inline && kept.isNotEmpty())
            if (text.toByteArray().size <= maxBytes) return text
            if (kept.size > 1) {
                kept = kept.dropLast(1)
                continue
            }
            // Last resort: drop attributes the console does not need.
            val optional = listOf("a=extmap-allow-mixed", "a=msid-semantic")
            val trimmed = build(base.filterNot { l -> optional.any { l.startsWith(it) } }, kept, inline && kept.isNotEmpty())
            return trimmed
        }
    }

    private fun build(base: List<String>, candidates: List<String>, endOfCandidates: Boolean): String {
        val out = ArrayList<String>(base.size + candidates.size + 1)
        var inserted = false
        for (line in base) {
            out += line
            // Candidates go right after the media section's connection line, as vanilla writes them.
            if (!inserted && line.startsWith("c=") && out.any { it.startsWith("m=") }) {
                candidates.forEach { out += "a=$it" }
                if (endOfCandidates) out += "a=end-of-candidates"
                inserted = true
            }
        }
        if (!inserted && candidates.isNotEmpty()) {
            candidates.forEach { out += "a=$it" }
            if (endOfCandidates) out += "a=end-of-candidates"
        }
        return out.joinToString("\r\n", postfix = "\r\n")
    }
}
