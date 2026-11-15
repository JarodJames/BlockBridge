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

/**
 * The built-in, non-deletable one-tap server. Edit this to point the app at a different server.
 */
val BUILT_IN_PRESET = Preset(
    id = "builtin",
    name = "Jarod's Server",
    host = "minecraft.fa-fo.co.za",
    port = 19132,
    builtIn = true,
)

data class Preset(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val builtIn: Boolean = false,
) {
    val address: String get() = if (port == 19132) host else "$host:$port"

    companion object {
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
    val homeId: String = BUILT_IN_PRESET.id,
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

    val home: Preset get() = find(settings.value.homeId) ?: BUILT_IN_PRESET

    fun add(name: String, host: String, port: Int): Preset {
        val p = Preset(UUID.randomUUID().toString(), name.trim(), host.trim(), port)
        saveUser(userPresets() + p)
        return p
    }

    fun delete(id: String) {
        if (id == BUILT_IN_PRESET.id) return
        saveUser(userPresets().filterNot { it.id == id })
        if (settings.value.homeId == id) update { it.copy(homeId = BUILT_IN_PRESET.id) }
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

    private fun userPresets() = _presets.value.filterNot { it.builtIn }

    private fun saveUser(list: List<Preset>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("host", it.host).put("port", it.port)) }
        prefs.edit { putString("presets", arr.toString()) }
        _presets.value = listOf(BUILT_IN_PRESET) + list
    }

    private fun loadPresets(): List<Preset> {
        val user = try {
            val arr = JSONArray(prefs.getString("presets", "[]"))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Preset(o.getString("id"), o.getString("name"), o.getString("host"), o.getInt("port"))
            }
        } catch (_: Exception) {
            emptyList()
        }
        return listOf(BUILT_IN_PRESET) + user
    }

    private fun loadSettings() = Settings(
        homeId = prefs.getString("home", BUILT_IN_PRESET.id) ?: BUILT_IN_PRESET.id,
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
