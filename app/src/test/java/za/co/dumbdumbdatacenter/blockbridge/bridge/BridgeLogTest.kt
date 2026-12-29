package za.co.dumbdumbdatacenter.blockbridge.bridge

import android.content.ContextWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BridgeLogTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun clearDeletesTheLogAndTheSharedCopy() {
        BridgeLog.init(object : ContextWrapper(null) {
            override fun getFilesDir(): File = tmp.root
        })
        val dir = File(tmp.root, "logs")
        File(dir, "blockbridge.1.log").writeText("older lines\n")
        BridgeLog.i("Test", "Starting for My Server")

        val shared = BridgeLog.exportForSharing("test")!!
        assertTrue(shared.readText().contains("older lines"))
        assertTrue(shared.readText().contains("Starting for My Server"))

        BridgeLog.clear()
        BridgeLog.flush()
        assertEquals(emptyList<String>(), dir.list()!!.toList())
        assertTrue(BridgeLog.snapshot().isEmpty())
    }
}
