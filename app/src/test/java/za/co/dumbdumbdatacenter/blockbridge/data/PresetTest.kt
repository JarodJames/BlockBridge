package za.co.dumbdumbdatacenter.blockbridge.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PresetTest {
    @Test fun splitsPastedHostAndPort() {
        assertEquals("play.example.com" to "19133", Preset.splitAddress("play.example.com:19133", "19132"))
        assertEquals("192.168.1.10" to "25565", Preset.splitAddress(" 192.168.1.10:25565 ", "19132"))
        assertEquals("2001:db8::1" to "19133", Preset.splitAddress("[2001:db8::1]:19133", "19132"))
    }

    @Test fun leavesPlainAddressesAlone() {
        assertEquals("play.example.com" to "19132", Preset.splitAddress("play.example.com", "19132"))
        assertEquals("2001:db8::1" to "19134", Preset.splitAddress("2001:db8::1", "19134"))
        // Not a port: left for validate() to report.
        assertEquals("host:abc" to "19132", Preset.splitAddress("host:abc", "19132"))
    }
}
