package app.jotbot

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Decision(
    val isCommand: Boolean,
    val botId: String?,
    val instruction: String,
    val title: String,
    val usedModel: Boolean,
    val error: String? = null,
)

/**
 * Decides whether a note is a plain note or a command for one of your bots.
 * Uses a Gemini or Gemma model when a key is set; otherwise (or if the call fails)
 * falls back to simple rules like "tell Claude to ..." or "Grok, ...".
 * Blocking: call it off the main thread.
 */
object Classifier {

    fun classify(text: String, bots: List<Bot>, prefs: Prefs): Decision {
        val key = prefs.geminiKey
        if (key.isNotBlank()) {
            try {
                return askModel(text, bots, key, prefs.model)
            } catch (e: Exception) {
                return byRules(text, bots).copy(error = e.message ?: e.javaClass.simpleName)
            }
        }
        return byRules(text, bots)
    }

    fun byRules(text: String, bots: List<Bot>): Decision {
        val clean = text.trim()
        val options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        val pairs = bots
            .flatMap { b -> (b.aliases + b.name).map { b to it.lowercase().trim() } }
            .filter { it.second.isNotEmpty() }
            .sortedByDescending { it.second.length }
        for ((bot, alias) in pairs) {
            val a = Regex.escape(alias)
            val patterns = listOf(
                Regex(
                    "^(?:(?:hey|ok|okay)[\\s,]+)?(?:tell|ask|send(?: this| that| it)? to|message|command for|note for|for)\\s+" +
                        a + "\\b[\\s,:.\\-]*(?:to\\s+|that\\s+|please\\s+)?(.+)$",
                    options,
                ),
                Regex("^(?:hey\\s+)?" + a + "\\s*[,:]\\s*(.+)$", options),
            )
            for (p in patterns) {
                val m = p.find(clean) ?: continue
                val instruction = m.groupValues[1].trim()
                if (instruction.isNotEmpty()) {
                    return Decision(true, bot.id, capitalize(instruction), titleOf(instruction), usedModel = false)
                }
            }
        }
        return Decision(false, null, clean, titleOf(clean), usedModel = false)
    }

    private fun askModel(text: String, bots: List<Bot>, key: String, modelSetting: String): Decision {
        val model = modelSetting.removePrefix("models/").trim()
        val botLines = bots.joinToString("\n") {
            "- ${it.id}: ${it.name} (may be heard as: ${it.aliases.joinToString(", ")})"
        }
        val prompt = listOf(
            "You are the router inside JotBot, a voice note app. Decide if the user's note is a plain note to keep, or a command they want passed to one of their AI bots.",
            "",
            "Bots:",
            botLines,
            "",
            "Rules:",
            "- It is a command only when the user addresses or names one of these bots and asks it to do something, e.g. \"tell Grok to...\", \"Claude, update...\", \"ask ChatGPT...\", \"send this to Muse...\".",
            "- Speech-to-text often mishears bot names (Claude as cloud or clod, Grok as grock or group, Muse as mews or news). Use context.",
            "- A bot mentioned in passing, or a thought about a bot, is a plain note.",
            "- The note may be in English, Arabic, Urdu or a mix. Keep the instruction in the language the user spoke.",
            "- instruction: for a command, the request rewritten as a direct instruction to that bot, without the \"tell X to\" wrapper, keeping every detail. For a note, the note text with obvious speech-to-text slips fixed.",
            "- title: 2 to 6 words summing it up.",
            "",
            "Reply with JSON only, no other text: {\"type\": \"note\" or \"command\", \"bot\": bot id or \"\", \"instruction\": \"...\", \"title\": \"...\"}",
            "",
            "Note:",
            "\"\"\"",
            text,
            "\"\"\"",
        ).joinToString("\n")

        val body = JSONObject().put(
            "contents",
            JSONArray().put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", prompt))),
            ),
        )
        // Gemma models on the Gemini API don't support JSON mode, so only ask Gemini for it.
        if (model.startsWith("gemini")) {
            body.put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        }

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 25_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-goog-api-key", key)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val msg = try {
                    JSONObject(raw).getJSONObject("error").optString("message")
                } catch (e: Exception) {
                    raw.take(200)
                }
                throw IllegalStateException("model error $code: $msg")
            }

            val parts = JSONObject(raw)
                .getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            val out = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (!p.optBoolean("thought", false)) out.append(p.optString("text"))
            }
            val reply = out.toString()
            val start = reply.indexOf('{')
            val end = reply.lastIndexOf('}')
            if (start < 0 || end <= start) throw IllegalStateException("model reply wasn't JSON")
            val j = JSONObject(reply.substring(start, end + 1))

            val isCommand = j.optString("type").equals("command", ignoreCase = true)
            val botRaw = j.optString("bot").trim().lowercase()
            val bot = bots.firstOrNull { it.id == botRaw }
                ?: bots.firstOrNull { it.name.lowercase() == botRaw || it.aliases.contains(botRaw) }
            val instruction = j.optString("instruction").trim().ifEmpty { text.trim() }
            val title = j.optString("title").trim().ifEmpty { titleOf(instruction) }
            return Decision(isCommand, if (isCommand) bot?.id else null, instruction, title, usedModel = true)
        } finally {
            conn.disconnect()
        }
    }

    private fun titleOf(s: String): String {
        val words = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val t = words.take(6).joinToString(" ")
        return if (words.size > 6) "$t…" else t
    }

    private fun capitalize(s: String): String =
        s.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}
