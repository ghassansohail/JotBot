package app.jotbot

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Note(
    val id: Long,
    val createdAt: Long,
    var text: String,
    var title: String = "",
    var kind: String = KIND_PENDING,
    var botId: String? = null,
    var instruction: String = "",
    var status: String = STATUS_THINKING,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("createdAt", createdAt)
        put("text", text)
        put("title", title)
        put("kind", kind)
        put("botId", botId ?: JSONObject.NULL)
        put("instruction", instruction)
        put("status", status)
    }

    companion object {
        const val KIND_PENDING = "pending"
        const val KIND_NOTE = "note"
        const val KIND_COMMAND = "command"

        const val STATUS_THINKING = "thinking"
        const val STATUS_SAVED = "saved"
        const val STATUS_WAITING = "waiting"
        const val STATUS_SENT = "sent"

        fun fromJson(o: JSONObject) = Note(
            id = o.getLong("id"),
            createdAt = o.optLong("createdAt", o.getLong("id")),
            text = o.optString("text"),
            title = o.optString("title"),
            kind = o.optString("kind", KIND_NOTE),
            botId = if (o.isNull("botId")) null else o.optString("botId"),
            instruction = o.optString("instruction"),
            status = o.optString("status", STATUS_SAVED),
        )
    }
}

/** Notes live in one JSON file in the app's private storage. Nothing leaves the phone. */
class NoteStore(context: Context) {
    private val file = File(context.filesDir, "notes.json")

    @Synchronized
    fun load(): MutableList<Note> {
        if (!file.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(file.readText())
            MutableList(arr.length()) { Note.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    @Synchronized
    fun upsert(note: Note) {
        val all = load()
        val i = all.indexOfFirst { it.id == note.id }
        if (i >= 0) all[i] = note else all.add(0, note)
        write(all)
    }

    @Synchronized
    fun delete(id: Long) {
        write(load().filter { it.id != id })
    }

    private fun write(notes: List<Note>) {
        val arr = JSONArray()
        notes.forEach { arr.put(it.toJson()) }
        val tmp = File(file.parentFile, "notes.json.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(arr.toString())
            tmp.delete()
        }
    }
}
