package za.co.fafo.blockbridge.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import za.co.fafo.blockbridge.bridge.AnswerMode
import java.util.UUID

data class Preset(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
) {
    val address: String get() = if (port == 19132) host else "$host:$port"

    companion object {
        private val hostWithPort = Regex("""^([^:\[\]]+):(\d{1,5})$""")
        private val bracketedWithPort = Regex("""^\[([^\]]+)]:(\d{1,5})$""")

        /**
         * Splits a pasted "host:port" (or "[ipv6]:port") into its parts, so the port does not
         * end up inside the host name. Anything else comes back unchanged with [port].
         */
        fun splitAddress(host: String, port: String): Pair<String, String> {
            val h = host.trim()
            val m = hostWithPort.matchEntire(h) ?: bracketedWithPort.matchEntire(h)
            return if (m != null) m.groupValues[1] to m.groupValues[2] else h to port
        }

        fun validate(name: String, host: String, port: String): String? = when {
            name.isBlank() -> "Give the server a name"
            host.isBlank() -> "Enter the server address"
            host.any { it.isWhitespace() } || host.contains('/') -> "Enter just the host name or IP, without http:// or a path"
            port.toIntOrNull() == null || port.toInt() !in 1..65535 -> "Port must be a number from 1 to 65535"
            else -> null
        }
    }
}

data class Settings(
    /** Null (or an id that no longer exists) means the first server in the list. */
    val homeId: String? = null,
    val debug: Boolean = false,
    val answerMode: AnswerMode = AnswerMode.INLINE,
    val resendAnswer: Boolean = false,
    val batteryPromptShown: Boolean = false,
    /** Debug: the version the world card advertises, sent exactly as typed. Blank uses the server's. */
    val cardVersion: String = "",
)

/** User presets and settings in SharedPreferences (no extra libraries needed). */
class PresetStore private constructor(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("blockbridge", Context.MODE_PRIVATE)

    private val _presets = MutableStateFlow(loadPresets())
    val presets: StateFlow<List<Preset>> = _presets

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<Settings> = _settings

    fun find(id: String?): Preset? = presets.value.firstOrNull { it.id == id }

    /** The home server, or null until the user adds one. */
    val home: Preset? get() = find(settings.value.homeId) ?: presets.value.firstOrNull()

    fun add(name: String, host: String, port: Int): Preset {
        val p = Preset(UUID.randomUUID().toString(), name.trim(), host.trim(), port)
        val hadHome = home != null
        save(presets.value + p)
        if (!hadHome) setHome(p.id)
        return p
    }

    /** Changes a server in place, keeping its id (and so its home status and position). */
    fun edit(id: String, name: String, host: String, port: Int): Preset? {
        val old = find(id) ?: return null
        val p = old.copy(name = name.trim(), host = host.trim(), port = port)
        save(presets.value.map { if (it.id == id) p else it })
        return p
    }

    fun delete(id: String) {
        save(presets.value.filterNot { it.id == id })
        if (settings.value.homeId == id) update { it.copy(homeId = presets.value.firstOrNull()?.id) }
    }

    fun setHome(id: String) = update { it.copy(homeId = id) }

    fun update(change: (Settings) -> Settings) {
        val s = change(_settings.value)
        prefs.edit {
            putString("home", s.homeId)
            putBoolean("debug", s.debug)
            putString("answer_mode", s.answerMode.name)
            putBoolean("resend_answer", s.resendAnswer)
            putBoolean("battery_prompt_shown", s.batteryPromptShown)
            putString("card_version", s.cardVersion)
        }
        za.co.fafo.blockbridge.bridge.BridgeLog.debug = s.debug
        _settings.value = s
    }

    /** The preset the bridge last ran, used if the system restarts the service without its intent. */
    var lastRunning: String?
        get() = prefs.getString("last_running", null)
        set(value) = prefs.edit { putString("last_running", value) }

    private fun save(list: List<Preset>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("host", it.host).put("port", it.port)) }
        prefs.edit { putString("presets", arr.toString()) }
        _presets.value = list
    }

    private fun loadPresets(): List<Preset> = try {
        val arr = JSONArray(prefs.getString("presets", "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Preset(o.getString("id"), o.getString("name"), o.getString("host"), o.getInt("port"))
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun loadSettings() = Settings(
        homeId = prefs.getString("home", null),
        debug = prefs.getBoolean("debug", false),
        answerMode = runCatching { AnswerMode.valueOf(prefs.getString("answer_mode", null)!!) }.getOrDefault(AnswerMode.INLINE),
        resendAnswer = prefs.getBoolean("resend_answer", false),
        batteryPromptShown = prefs.getBoolean("battery_prompt_shown", false),
        cardVersion = prefs.getString("card_version", "") ?: "",
    )

    companion object {
        @Volatile private var instance: PresetStore? = null
        fun get(context: Context): PresetStore = instance ?: synchronized(this) {
            instance ?: PresetStore(context.applicationContext).also { instance = it }
        }
    }
}
