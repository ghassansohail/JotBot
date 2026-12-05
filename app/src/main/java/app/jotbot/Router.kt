package app.jotbot

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * Hands a command to the bot's own app, so it runs under your real account
 * with the context that app already has. The text is also copied to the
 * clipboard in case the app only opens without it.
 */
object Router {
    enum class Result { SHARED, OPENED_APP, CHOOSER, FAILED }

    fun handOff(activity: Activity, bot: Bot, text: String): Result {
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("JotBot", text))

        val pm = activity.packageManager
        val pkg = bot.packageName
        if (pkg != null) {
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text)
                .setPackage(pkg)
            if (send.resolveActivity(pm) != null) {
                try {
                    activity.startActivity(send)
                    return Result.SHARED
                } catch (e: Exception) {
                    // fall through to opening the app
                }
            }
            val launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                try {
                    activity.startActivity(launch)
                    Toast.makeText(activity, activity.getString(R.string.pasted_hint, bot.name), Toast.LENGTH_LONG).show()
                    return Result.OPENED_APP
                } catch (e: Exception) {
                    // fall through to the chooser
                }
            }
        }

        return try {
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text)
            activity.startActivity(Intent.createChooser(send, activity.getString(R.string.send_to, bot.name)))
            Result.CHOOSER
        } catch (e: Exception) {
            Result.FAILED
        }
    }
}
