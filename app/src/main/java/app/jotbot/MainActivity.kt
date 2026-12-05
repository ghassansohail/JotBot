package app.jotbot

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.format.DateUtils
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var store: NoteStore
    private lateinit var bots: BotRegistry

    private val notes = mutableListOf<Note>()
    private val io = Executors.newSingleThreadExecutor()
    private val net = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())

    private lateinit var list: ListView
    private lateinit var live: TextView
    private lateinit var input: EditText
    private lateinit var micButton: ImageButton
    private lateinit var adapter: NotesAdapter

    private var recognizer: SpeechRecognizer? = null
    private var recording = false
    private var stopRequested = false
    private var pendingListen = false
    private var resumed = false
    private val heard = StringBuilder()
    private var lastPartial = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = Prefs(this)
        store = NoteStore(this)
        bots = BotRegistry(this)
        bots.autoMap()

        list = findViewById(R.id.notes)
        live = findViewById(R.id.live)
        input = findViewById(R.id.input)
        micButton = findViewById(R.id.mic)

        adapter = NotesAdapter()
        list.adapter = adapter
        list.emptyView = findViewById(R.id.empty)
        list.setOnItemClickListener { _, _, position, _ -> showNote(notes[position]) }

        micButton.setOnClickListener { if (recording) finishRecording() else startRecording() }
        findViewById<ImageButton>(R.id.send).setOnClickListener { submitTyped() }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitTyped()
                true
            } else {
                false
            }
        }

        loadNotes()
        if (savedInstanceState == null) handleLaunch(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunch(intent)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        adapter.notifyDataSetChanged()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        super.onDestroy()
    }

    /** Side key / assistant gesture / home-screen shortcut all start listening straight away. */
    private fun handleLaunch(i: Intent?) {
        val action = i?.action
        val wantsListen = action == Intent.ACTION_ASSIST ||
            action == Intent.ACTION_VOICE_COMMAND ||
            action == ACTION_LISTEN ||
            i?.getBooleanExtra(EXTRA_LISTEN, false) == true
        val openedFromLauncher = action == Intent.ACTION_MAIN
        if (wantsListen || (openedFromLauncher && prefs.autoListen)) {
            if (!recording) startRecording()
        }
    }

    // ---------- notes ----------

    private fun loadNotes() {
        notes.clear()
        for (n in store.load()) {
            if (n.status == Note.STATUS_THINKING) {
                n.status = Note.STATUS_SAVED
                if (n.kind == Note.KIND_PENDING) n.kind = Note.KIND_NOTE
            }
            notes.add(n)
        }
        notes.sortByDescending { it.createdAt }
        adapter.notifyDataSetChanged()
    }

    private fun save(note: Note) {
        val copy = note.copy()
        io.execute { store.upsert(copy) }
        if (!isDestroyed) adapter.notifyDataSetChanged()
    }

    private fun deleteNote(note: Note) {
        notes.remove(note)
        adapter.notifyDataSetChanged()
        io.execute { store.delete(note.id) }
        toast(getString(R.string.deleted))
    }

    private fun submitTyped() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        process(text)
    }

    /** Save the note right away, then let the model decide what it is. */
    private fun process(text: String) {
        val now = System.currentTimeMillis()
        val note = Note(id = now, createdAt = now, text = text, title = text.take(40))
        notes.add(0, note)
        adapter.notifyDataSetChanged()
        list.setSelection(0)
        save(note)

        val botList = bots.all()
        net.execute {
            val decision = Classifier.classify(text, botList, prefs)
            main.post { applyDecision(note, decision) }
        }
    }

    private fun applyDecision(note: Note, d: Decision) {
        note.title = d.title
        note.instruction = d.instruction
        if (!d.isCommand) {
            note.kind = Note.KIND_NOTE
            note.botId = null
            note.status = Note.STATUS_SAVED
            save(note)
            if (d.error != null && !isDestroyed) toast(getString(R.string.model_failed, d.error))
            return
        }

        note.kind = Note.KIND_COMMAND
        note.botId = d.botId
        note.status = Note.STATUS_WAITING
        save(note)

        // If you've left the app, the command waits in the list; tap it to send.
        if (isFinishing || isDestroyed || !resumed) return
        if (d.error != null) toast(getString(R.string.model_failed, d.error))

        val bot = bots.find(d.botId)
        when {
            bot == null -> pickBotThenSend(note)
            prefs.confirmBeforeSend -> confirmSend(note, bot)
            else -> send(note, bot)
        }
    }

    private fun confirmSend(note: Note, bot: Bot) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.send_to, bot.name))
            .setMessage(note.instruction)
            .setPositiveButton(R.string.send) { _, _ -> send(note, bot) }
            .setNeutralButton(R.string.other_bot) { _, _ -> pickBotThenSend(note) }
            .setNegativeButton(R.string.keep_as_note) { _, _ -> keepAsNote(note) }
            .show()
    }

    private fun pickBotThenSend(note: Note) {
        val all = bots.all()
        val names = all.map { b ->
            if (b.packageName == null) b.name + "  " + getString(R.string.no_app_suffix) else b.name
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.which_bot)
            .setItems(names) { _, which ->
                val b = all[which]
                note.kind = Note.KIND_COMMAND
                note.botId = b.id
                send(note, b)
            }
            .setNegativeButton(R.string.keep_as_note) { _, _ -> keepAsNote(note) }
            .show()
    }

    private fun keepAsNote(note: Note) {
        note.kind = Note.KIND_NOTE
        note.botId = null
        note.status = Note.STATUS_SAVED
        save(note)
    }

    private fun send(note: Note, bot: Bot) {
        if (note.instruction.isBlank()) note.instruction = note.text
        val result = Router.handOff(this, bot, note.instruction)
        if (result == Router.Result.FAILED) {
            note.status = Note.STATUS_WAITING
            toast(getString(R.string.send_failed, bot.name))
        } else {
            note.status = Note.STATUS_SENT
        }
        save(note)
    }

    private fun showNote(note: Note) {
        val bot = bots.find(note.botId)
        val message = buildString {
            append(note.text)
            if (note.kind == Note.KIND_COMMAND && note.instruction.isNotBlank() && note.instruction != note.text) {
                append("\n\n")
                append(getString(R.string.instruction_label))
                append("\n")
                append(note.instruction)
            }
        }
        val sendLabel = if (bot != null) getString(R.string.send_to, bot.name) else getString(R.string.send_to_bot)
        AlertDialog.Builder(this)
            .setTitle(note.title.ifBlank { getString(R.string.note) })
            .setMessage(message)
            .setPositiveButton(sendLabel) { _, _ ->
                if (bot != null) send(note, bot) else pickBotThenSend(note)
            }
            .setNeutralButton(R.string.copy) { _, _ -> copy(note.text) }
            .setNegativeButton(R.string.delete) { _, _ -> deleteNote(note) }
            .show()
    }

    private fun copy(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("JotBot", text))
        toast(getString(R.string.copied))
    }

    // ---------- speech ----------

    private fun startRecording() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast(getString(R.string.no_speech))
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingListen = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO)
            return
        }
        heard.setLength(0)
        lastPartial = ""
        recording = true
        stopRequested = false
        updateMicUi()
        live.visibility = View.VISIBLE
        live.text = getString(R.string.listening)

        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        listen(r)
    }

    private fun listen(r: SpeechRecognizer) {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3500L)
            val lang = prefs.language
            if (lang.isNotEmpty()) {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            }
        }
        try {
            r.startListening(i)
        } catch (e: Exception) {
            cancelRecording()
            toast(getString(R.string.speech_error, e.message ?: "start"))
        }
    }

    /** Tap the mic again: stop listening and save what was heard. */
    private fun finishRecording() {
        if (!recording) return
        stopRequested = true
        live.text = getString(R.string.finishing)
        try {
            recognizer?.stopListening()
        } catch (e: Exception) {
            // ignore
        }
        main.postDelayed({ if (recording && stopRequested) endRecording() }, 2500)
    }

    private fun endRecording() {
        if (!recording) return
        recording = false
        stopRequested = false
        updateMicUi()
        live.visibility = View.GONE
        val text = heard.toString().trim()
        heard.setLength(0)
        if (text.isNotEmpty()) process(text) else toast(getString(R.string.didnt_catch))
    }

    private fun cancelRecording() {
        recording = false
        stopRequested = false
        heard.setLength(0)
        updateMicUi()
        live.visibility = View.GONE
    }

    private fun appendHeard(s: String) {
        val t = s.trim()
        if (t.isEmpty()) return
        if (heard.isNotEmpty()) heard.append(' ')
        heard.append(t)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
            if (p.isBlank()) return
            lastPartial = p
            live.text = (heard.toString() + " " + p).trim()
        }

        override fun onResults(results: Bundle?) {
            val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                .orEmpty().ifBlank { lastPartial }
            lastPartial = ""
            if (!recording) return
            appendHeard(best)
            live.text = heard.toString().ifEmpty { getString(R.string.listening) }
            if (stopRequested) {
                endRecording()
                return
            }
            // Keep listening so you can talk in long stretches.
            // A pause with nothing new ends the note.
            val r = recognizer ?: return
            main.postDelayed({ if (recording && !stopRequested) listen(r) }, 200)
        }

        override fun onError(error: Int) {
            if (!recording) return
            appendHeard(lastPartial)
            lastPartial = ""
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> endRecording()
                else -> if (heard.isNotEmpty()) {
                    endRecording()
                } else {
                    cancelRecording()
                    toast(getString(R.string.speech_error, errorName(error)))
                }
            }
        }
    }

    private fun errorName(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network"
        SpeechRecognizer.ERROR_AUDIO -> "microphone"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permission"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "busy, try again"
        SpeechRecognizer.ERROR_CLIENT -> "client"
        else -> "code $code"
    }

    private fun updateMicUi() {
        micButton.setImageResource(if (recording) R.drawable.ic_stop else R.drawable.ic_mic)
        micButton.setBackgroundResource(if (recording) R.drawable.bg_mic_recording else R.drawable.bg_mic)
        micButton.contentDescription = getString(if (recording) R.string.stop else R.string.speak)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_AUDIO) return
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        val wanted = pendingListen
        pendingListen = false
        if (granted && wanted) startRecording() else if (!granted) toast(getString(R.string.need_mic))
    }

    // ---------- menu ----------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(Menu.NONE, MENU_SETTINGS, Menu.NONE, R.string.settings)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == MENU_SETTINGS) {
            startActivity(Intent(this, SettingsActivity::class.java))
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    // ---------- list ----------

    private inner class NotesAdapter : BaseAdapter() {
        override fun getCount(): Int = notes.size
        override fun getItem(position: Int): Any = notes[position]
        override fun getItemId(position: Int): Long = notes[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.item_note, parent, false)
            val n = notes[position]
            v.findViewById<TextView>(R.id.title).text = n.title.ifBlank { n.text.take(40) }
            v.findViewById<TextView>(R.id.body).text =
                if (n.kind == Note.KIND_COMMAND && n.instruction.isNotBlank()) n.instruction else n.text
            v.findViewById<TextView>(R.id.meta).text = metaFor(n)
            return v
        }
    }

    private fun metaFor(n: Note): String {
        val time = DateUtils.getRelativeTimeSpanString(
            n.createdAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
        ).toString()
        val what = when {
            n.status == Note.STATUS_THINKING -> getString(R.string.status_thinking)
            n.kind == Note.KIND_COMMAND -> {
                val name = bots.find(n.botId)?.name ?: getString(R.string.a_bot)
                if (n.status == Note.STATUS_SENT) getString(R.string.status_sent, name)
                else getString(R.string.status_waiting, name)
            }
            else -> getString(R.string.status_note)
        }
        return "$what · $time"
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val ACTION_LISTEN = "app.jotbot.LISTEN"
        const val EXTRA_LISTEN = "listen"
        private const val REQ_AUDIO = 7
        private const val MENU_SETTINGS = 1
    }
}
