package app.jotbot

import android.content.Context
import android.content.SharedPreferences

/** App settings. Stored privately on the phone; app backup is off so the key never leaves it. */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("jotbot", Context.MODE_PRIVATE)

    var geminiKey: String
        get() = sp.getString("gemini_key", "").orEmpty()
        set(value) {
            sp.edit().putString("gemini_key", value.trim()).apply()
        }

    var model: String
        get() = sp.getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }
        set(value) {
            sp.edit().putString("model", value.trim().ifBlank { DEFAULT_MODEL }).apply()
        }

    /** BCP-47 tag such as "en-US", or empty for the phone's own language. */
    var language: String
        get() = sp.getString("language", "").orEmpty()
        set(value) {
            sp.edit().putString("language", value).apply()
        }

    var confirmBeforeSend: Boolean
        get() = sp.getBoolean("confirm_before_send", true)
        set(value) {
            sp.edit().putBoolean("confirm_before_send", value).apply()
        }

    var autoListen: Boolean
        get() = sp.getBoolean("auto_listen", false)
        set(value) {
            sp.edit().putBoolean("auto_listen", value).apply()
        }

    companion object {
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
    }
}
