package app.jotbot

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/** One of your AI bots, and the app on the phone that receives its commands. */
data class Bot(
    val id: String,
    val name: String,
    val aliases: List<String>,
    val custom: Boolean = false,
    val packageHints: List<String> = emptyList(),
    val labelHints: List<String> = emptyList(),
    var packageName: String? = null,
)

data class AppTarget(val packageName: String, val label: String)

class BotRegistry(private val context: Context) {
    private val sp = context.getSharedPreferences("jotbot_bots", Context.MODE_PRIVATE)
    private val pm: PackageManager = context.packageManager

    private fun defaults() = listOf(
        Bot(
            "claude", "Claude",
            listOf("claude", "claud", "clod", "clawd"),
            packageHints = listOf("com.anthropic.claude"),
            labelHints = listOf("claude"),
        ),
        Bot(
            "chatgpt", "ChatGPT",
            listOf("chatgpt", "chat gpt", "chat g p t", "gpt", "openai"),
            packageHints = listOf("com.openai.chatgpt"),
            labelHints = listOf("chatgpt"),
        ),
        Bot(
            "grok", "Grok",
            listOf("grok", "grokbot", "grok bot", "grock", "groc"),
            packageHints = listOf("ai.x.grok"),
            labelHints = listOf("grok"),
        ),
        Bot(
            "muse", "Muse",
            listOf("muse", "meta muse", "mews"),
            labelHints = listOf("muse"),
        ),
        Bot(
            "metaai", "Meta AI",
            listOf("meta ai", "meta a i"),
            packageHints = listOf("com.facebook.stella"),
            labelHints = listOf("meta ai"),
        ),
    )

    fun all(): List<Bot> {
        val bots = defaults() + customBots()
        // "" means you chose "none"; a missing key means not set yet.
        bots.forEach { it.packageName = sp.getString("pkg_${it.id}", null)?.ifEmpty { null } }
        return bots
    }

    fun find(id: String?): Bot? = if (id == null) null else all().firstOrNull { it.id == id }

    fun setApp(botId: String, pkg: String?) {
        sp.edit().putString("pkg_$botId", pkg ?: "").apply()
    }

    fun addCustom(name: String, aliases: List<String>): Bot {
        val id = "custom_" + System.currentTimeMillis()
        val arr = customArray()
        arr.put(JSONObject().put("id", id).put("name", name).put("aliases", JSONArray(aliases)))
        sp.edit().putString("custom", arr.toString()).apply()
        return Bot(id, name, aliases, custom = true)
    }

    fun removeCustom(id: String) {
        val arr = customArray()
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("id") != id) out.put(o)
        }
        sp.edit().putString("custom", out.toString()).remove("pkg_$id").apply()
    }

    private fun customArray(): JSONArray = try {
        JSONArray(sp.getString("custom", "[]"))
    } catch (e: Exception) {
        JSONArray()
    }

    private fun customBots(): List<Bot> {
        val arr = customArray()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val al = o.optJSONArray("aliases") ?: JSONArray()
            val name = o.optString("name")
            Bot(
                id = o.optString("id"),
                name = name,
                aliases = (0 until al.length()).map { al.optString(it) },
                custom = true,
                labelHints = listOf(name.lowercase()),
            )
        }
    }

    /** On first run, match each bot to an installed app that accepts shared text. */
    fun autoMap() {
        val targets = shareTargets()
        val editor = sp.edit()
        for (bot in defaults() + customBots()) {
            if (sp.contains("pkg_${bot.id}")) continue
            val byPackage = bot.packageHints.firstOrNull { hint -> targets.any { it.packageName == hint } }
            val byLabel = targets.firstOrNull { t ->
                bot.labelHints.any { hint -> t.label.lowercase().contains(hint) }
            }?.packageName
            val pkg = byPackage ?: byLabel
            if (pkg != null) editor.putString("pkg_${bot.id}", pkg)
        }
        editor.apply()
    }

    /** Installed apps that can receive shared text, e.g. Claude, ChatGPT, Grok. */
    fun shareTargets(): List<AppTarget> {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
        val infos: List<ResolveInfo> = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return infos
            .filter { it.activityInfo.packageName != context.packageName }
            .map { AppTarget(it.activityInfo.packageName, it.activityInfo.applicationInfo.loadLabel(pm).toString()) }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    fun appLabel(pkg: String?): String? {
        if (pkg == null) return null
        return try {
            val info: ApplicationInfo = if (Build.VERSION.SDK_INT >= 33) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
            pm.getApplicationLabel(info).toString()
        } catch (e: Exception) {
            null
        }
    }
}
