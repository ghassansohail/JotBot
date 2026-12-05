package app.jotbot

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.MenuItem
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView

class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var bots: BotRegistry
    private lateinit var keyField: EditText
    private lateinit var modelField: EditText
    private lateinit var botContainer: LinearLayout

    private val languages = listOf(
        "" to R.id.lang_device,
        "en-US" to R.id.lang_en,
        "ar-BH" to R.id.lang_ar,
        "ur-PK" to R.id.lang_ur,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        actionBar?.setDisplayHomeAsUpEnabled(true)

        prefs = Prefs(this)
        bots = BotRegistry(this)

        keyField = findViewById(R.id.api_key)
        modelField = findViewById(R.id.model)
        keyField.setText(prefs.geminiKey)
        modelField.setText(prefs.model)

        val langGroup = findViewById<RadioGroup>(R.id.language)
        langGroup.check(languages.firstOrNull { it.first == prefs.language }?.second ?: R.id.lang_device)
        langGroup.setOnCheckedChangeListener { _, checkedId ->
            prefs.language = languages.firstOrNull { it.second == checkedId }?.first ?: ""
        }

        val confirm = findViewById<Switch>(R.id.confirm)
        confirm.isChecked = prefs.confirmBeforeSend
        confirm.setOnCheckedChangeListener { _, checked -> prefs.confirmBeforeSend = checked }

        val autoListen = findViewById<Switch>(R.id.auto_listen)
        autoListen.isChecked = prefs.autoListen
        autoListen.setOnCheckedChangeListener { _, checked -> prefs.autoListen = checked }

        botContainer = findViewById(R.id.bots)
        findViewById<Button>(R.id.add_bot).setOnClickListener { addBot() }
        findViewById<Button>(R.id.open_assistant).setOnClickListener { openAssistantSettings() }
        findViewById<Button>(R.id.test_model).setOnClickListener {
            saveFields()
            testModel()
        }

        renderBots()
    }

    override fun onPause() {
        saveFields()
        super.onPause()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun saveFields() {
        prefs.geminiKey = keyField.text.toString()
        prefs.model = modelField.text.toString()
    }

    private fun renderBots() {
        botContainer.removeAllViews()
        for (bot in bots.all()) {
            val row = layoutInflater.inflate(R.layout.item_bot, botContainer, false)
            row.findViewById<TextView>(R.id.bot_name).text = bot.name
            row.findViewById<TextView>(R.id.bot_app).text =
                bots.appLabel(bot.packageName)?.let { getString(R.string.opens_app, it) }
                    ?: getString(R.string.no_app_picked)
            row.setOnClickListener { pickApp(bot) }
            if (bot.custom) {
                row.setOnLongClickListener {
                    AlertDialog.Builder(this)
                        .setTitle(getString(R.string.remove_bot, bot.name))
                        .setPositiveButton(R.string.delete) { _, _ ->
                            bots.removeCustom(bot.id)
                            renderBots()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    true
                }
            }
            botContainer.addView(row)
        }
    }

    private fun pickApp(bot: Bot) {
        val targets = bots.shareTargets()
        val labels = (listOf(getString(R.string.none_ask_each_time)) + targets.map { it.label }).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.pick_app_for, bot.name))
            .setItems(labels) { _, which ->
                bots.setApp(bot.id, if (which == 0) null else targets[which - 1].packageName)
                renderBots()
            }
            .show()
    }

    private fun addBot() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val name = EditText(this).apply {
            hint = getString(R.string.bot_name_hint)
            setSingleLine(true)
        }
        val aliases = EditText(this).apply {
            hint = getString(R.string.bot_aliases_hint)
            setSingleLine(true)
        }
        box.addView(name)
        box.addView(aliases)

        AlertDialog.Builder(this)
            .setTitle(R.string.add_bot)
            .setView(box)
            .setPositiveButton(R.string.next) { _, _ ->
                val n = name.text.toString().trim()
                if (n.isNotEmpty()) {
                    val al = (listOf(n) + aliases.text.toString().split(','))
                        .map { it.trim().lowercase() }
                        .filter { it.isNotEmpty() }
                        .distinct()
                    val bot = bots.addCustom(n, al)
                    renderBots()
                    pickApp(bot)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun openAssistantSettings() {
        val attempts = listOf(
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (i in attempts) {
            try {
                startActivity(i)
                return
            } catch (e: Exception) {
                // try the next one
            }
        }
    }

    private fun testModel() {
        val button = findViewById<Button>(R.id.test_model)
        val result = findViewById<TextView>(R.id.test_result)
        button.isEnabled = false
        button.setText(R.string.testing)
        val botList = bots.all()
        Thread {
            val text = try {
                val d = Classifier.classify("Tell Grok to rename the settings button to Preferences", botList, prefs)
                when {
                    d.error != null -> "✗ " + d.error
                    !d.usedModel -> getString(R.string.no_key)
                    d.isCommand -> "✓ Command for " + (d.botId ?: "?") + ": " + d.instruction
                    else -> "✓ Note: " + d.instruction
                }
            } catch (e: Exception) {
                "✗ " + (e.message ?: e.javaClass.simpleName)
            }
            runOnUiThread {
                button.isEnabled = true
                button.setText(R.string.test_model)
                result.text = text
            }
        }.start()
    }
}
