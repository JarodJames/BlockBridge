package za.co.dumbdumbdatacenter.blockbridge.protocol

/**
 * A NetherNet signaling message: `TYPE connectionId data`. Over LAN it travels inside
 * [DiscoveryPacket.Message]. Parsing follows go-nethernet's Signal.UnmarshalText exactly:
 * the connection ID (and an error's code) is the leading run of decimal digits.
 */
data class Signal(val type: String, val connectionId: Long, val data: String) {
    fun encode(): String = "$type ${connectionId.toUnsignedString()} $data"

    /** One line for logs: the type, the connection and how big the data is. */
    fun summary(): String = "$type ${connectionId.toUnsignedString()} (${data.length} chars)"

    companion object {
        const val OFFER = "CONNECTREQUEST"
        const val ANSWER = "CONNECTRESPONSE"
        const val CANDIDATE = "CANDIDATEADD"
        const val ERROR = "CONNECTERROR"

        // ESessionError codes (go-nethernet signal.go) that the bridge sends.
        const val ERR_FAILED_TO_CREATE_PEER_CONNECTION = 4
        const val ERR_ICE = 5
        const val ERR_NEGOTIATION_TIMEOUT = 2
        const val ERR_FAILED_TO_CREATE_ANSWER = 11
        const val ERR_FAILED_TO_SET_REMOTE_DESCRIPTION = 13

        fun parse(text: String): Signal {
            val parts = text.split(' ', limit = 3)
            if (parts.size != 3) throw ProtocolException("expected 3 space-separated fields, got ${parts.size}")
            val type = parts[0]
            val idDigits = decimalPrefix(parts[1], signed = false)
            val id = idDigits.toULongOrNull()?.toLong()
                ?: throw ProtocolException("bad connection ID '${parts[1].take(24)}'")
            val data = parts[2]
            when (type) {
                OFFER, ANSWER, CANDIDATE -> Unit
                ERROR -> errorCode(data) ?: throw ProtocolException("bad error code '${data.take(24)}'")
                else -> throw ProtocolException("unknown signal type '${type.take(24)}'")
            }
            return Signal(type, id, data)
        }

        /** The numeric code of a CONNECTERROR's data, or null if it has none. */
        fun errorCode(data: String): Int? = decimalPrefix(data, signed = true).toIntOrNull()

        private fun decimalPrefix(s: String, signed: Boolean): String {
            var i = 0
            if (signed && s.startsWith('-')) i++
            while (i < s.length && s[i] in '0'..'9') i++
            return s.substring(0, i)
        }
    }
}
