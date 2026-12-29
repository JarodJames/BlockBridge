package za.co.dumbdumbdatacenter.blockbridge.bridge

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The bridge's log. Normal mode keeps what a user needs (joins, errors). Debug mode adds every
 * discovery packet, every signal (full SDP), every Bedrock packet and every WebRTC state change,
 * so a test with a friend's console can be replayed from the file.
 *
 * Lines are kept in memory for the Debug screen and appended to files/logs/blockbridge.log.
 */
object BridgeLog {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    data class Line(val time: Long, val level: Level, val tag: String, val message: String) {
        fun format(): String = "${TIME.get()!!.format(Date(time))} ${level.name.first()} [$tag] $message"
    }

    private const val MAX_LINES = 3000
    private const val SHARE_FILE = "blockbridge-share.txt"
    private const val MAX_FILE_BYTES = 4L shl 20
    private val TIME = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US) }

    @Volatile var debug: Boolean = false

    private val lines = ArrayDeque<Line>()
    private val _version = MutableStateFlow(0L)
    /** Changes whenever lines are added or cleared, for the Debug screen to refresh. */
    val version: StateFlow<Long> = _version

    private val writer = Executors.newSingleThreadExecutor { Thread(it, "bridge-log").apply { isDaemon = true } }
    @Volatile private var dir: File? = null

    fun init(context: Context) {
        dir = File(context.filesDir, "logs").apply { mkdirs() }
    }

    val file: File? get() = dir?.let { File(it, "blockbridge.log") }

    fun d(tag: String, message: () -> String) {
        if (debug) add(Level.DEBUG, tag, message())
    }

    fun i(tag: String, message: String) = add(Level.INFO, tag, message)
    fun w(tag: String, message: String) = add(Level.WARN, tag, message)
    fun e(tag: String, message: String, t: Throwable? = null) =
        add(Level.ERROR, tag, if (t == null) message else "$message: ${t.javaClass.simpleName}: ${t.message}")

    private fun add(level: Level, tag: String, message: String) {
        val line = Line(System.currentTimeMillis(), level, tag, message)
        when (level) {
            Level.DEBUG -> Log.d("BlockBridge", "[$tag] ${message.take(3000)}")
            Level.INFO -> Log.i("BlockBridge", "[$tag] $message")
            Level.WARN -> Log.w("BlockBridge", "[$tag] $message")
            Level.ERROR -> Log.e("BlockBridge", "[$tag] $message")
        }
        synchronized(lines) {
            lines.addLast(line)
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
        _version.value = _version.value + 1
        val f = file ?: return
        writer.execute {
            try {
                if (f.length() > MAX_FILE_BYTES) f.renameTo(File(f.parentFile, "blockbridge.1.log"))
                FileWriter(f, true).use { it.write(line.format() + "\n") }
            } catch (_: Exception) {
            }
        }
    }

    fun snapshot(): List<Line> = synchronized(lines) { lines.toList() }

    /** Deletes the log everywhere: memory, both log files and the copy made for sharing. */
    fun clear() {
        synchronized(lines) { lines.clear() }
        _version.value = _version.value + 1
        writer.execute {
            dir?.let { d -> listOf("blockbridge.log", "blockbridge.1.log", SHARE_FILE).forEach { File(d, it).delete() } }
        }
    }

    /** Waits until everything logged or cleared so far has reached the files. */
    internal fun flush() {
        try {
            writer.submit {}.get()
        } catch (_: Exception) {
        }
    }

    /** Waits for pending writes and returns a file with a device header followed by both log files. */
    fun exportForSharing(appVersion: String): File? {
        val d = dir ?: return null
        flush()
        val out = File(d, SHARE_FILE)
        out.writeText(
            buildString {
                appendLine("Block Bridge $appVersion log export")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("Debug mode: $debug")
                appendLine("----")
            },
        )
        listOf(File(d, "blockbridge.1.log"), File(d, "blockbridge.log")).filter { it.exists() }.forEach {
            out.appendText(it.readText())
        }
        return out
    }
}
