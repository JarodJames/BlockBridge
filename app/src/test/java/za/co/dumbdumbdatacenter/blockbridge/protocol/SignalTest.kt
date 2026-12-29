package za.co.dumbdumbdatacenter.blockbridge.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/** Cases copied from go-nethernet signal_test.go. */
class SignalTest {
    private val cases = listOf(
        Triple("CONNECTERROR 42 12", 42uL, true),
        Triple("CONNECTERROR 42junk -12suffix", 42uL, true),
        Triple("CONNECTERROR 0x10 0x10", 0uL, true),
        Triple("CONNECTERROR 18446744073709551615 2147483647", ULong.MAX_VALUE, true),
        Triple("CONNECTERROR 42 -2147483648", 42uL, true),
        Triple("CONNECTERROR 42 2147483648", 0uL, false),
        Triple("CONNECTERROR 42 -2147483649", 0uL, false),
        Triple("CONNECTERROR 42 invalid", 0uL, false),
        Triple("CONNECTERROR 42 ", 0uL, false),
        Triple("CONNECTERROR 42 -", 0uL, false),
        Triple("CONNECTERROR 42 +12", 0uL, false),
        Triple("CONNECTERROR 42  12", 0uL, false),
        Triple("CONNECTERROR 42\t12", 0uL, false),
        Triple("CONNECTERROR 18446744073709551616 12", 0uL, false),
        Triple("CONNECTERROR -42 12", 0uL, false),
        Triple("CONNECTERROR +42 12", 0uL, false),
        Triple("CONNECTERROR  42 12", 0uL, false),
        Triple("CONNECTERROR invalid 12", 0uL, false),
        Triple("UNKNOWN 42 12", 0uL, false),
        Triple("connecterror 42 12", 0uL, false),
        Triple("CONNECTREQUEST 42junk offer data", 42uL, true),
        Triple("CONNECTRESPONSE 42junk answer data", 42uL, true),
        Triple("CANDIDATEADD 42junk candidate data", 42uL, true),
    )

    @Test
    fun parsesLikeGoNethernet() {
        for ((text, id, valid) in cases) {
            val parsed = try {
                Signal.parse(text)
            } catch (e: ProtocolException) {
                null
            }
            if (valid) {
                if (parsed == null) fail("expected '$text' to parse")
                assertEquals(text, id, parsed!!.connectionId.toULong())
            } else {
                assertNull(text, parsed)
            }
        }
    }

    @Test
    fun errorCodePrefix() {
        assertEquals(0, Signal.errorCode("0"))
        assertEquals(0, Signal.errorCode("0x10"))
        assertEquals(12, Signal.errorCode("12junk"))
        assertEquals(12, Signal.errorCode("12 "))
        assertEquals(-12, Signal.errorCode("-12suffix"))
        assertEquals(Int.MAX_VALUE, Signal.errorCode("2147483647"))
        assertEquals(Int.MIN_VALUE, Signal.errorCode("-2147483648"))
        assertEquals(12, Signal.errorCode("0000000000000000000000000000000000000012"))
    }

    @Test
    fun keepsMultilineSdpIntact() {
        val sdp = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\ns=-\r\n"
        val s = Signal.parse("CONNECTREQUEST 7 $sdp")
        assertEquals(sdp, s.data)
        assertEquals("CONNECTREQUEST 7 $sdp", s.encode())
    }

    @Test
    fun encodesUnsignedConnectionIds() {
        assertEquals("CONNECTRESPONSE 18446744073709551615 x", Signal(Signal.ANSWER, -1L, "x").encode())
    }
}
