# JotBot

A voice note app for Android that sits on top of your AI bots.

You talk, and JotBot writes it down. A small Gemini or Gemma model reads each note and decides what it is:

- **A plain note:** it's saved on your phone.
- **A command for a bot** ("Tell Grok to…", "Claude, update…", "Ask ChatGPT…", "Send this to Muse…"): JotBot opens that bot's own app with the command filled in. It runs under your real account, so the bot has the context it already knows. The text is also copied to your clipboard in case an app only opens without it.

## Features

- Voice capture. Talk as long as you like; tap the mic to finish, or pause for a few seconds. English, Arabic, Urdu, or your phone's default language.
- You can type a note instead.
- Bots: Claude, ChatGPT, Grok, Muse and Meta AI are set up already, and each one is matched to its installed app automatically. You can add any other bot (Gemini, Perplexity, …) in Settings.
- Asks before it sends a command. You can turn this off.
- Can be your phone's **digital assistant**, so the side key or corner swipe opens JotBot already listening. There's also a "Voice note" home-screen shortcut (long-press the icon).
- Notes stay on the phone. App backup is off. The only thing that goes online is the note text sent to the decision model.

## Build

### On GitHub (no computer needed)
1. Put this folder in a GitHub repo and push it to `main`.
2. The **Build APK** workflow runs on its own. When it finishes, open the repo's **Releases** page on your phone and download `JotBot.apk`.
3. Install it. Android will ask you to allow installs from your browser.

Each build is signed with the same key (`app/debug.keystore`), so new versions install over old ones and keep your notes.

### In Android Studio
Open the folder and run the `app` configuration. Requirements: JDK 17, Android SDK 35.

## First run
1. Open **Settings** (top right).
2. Paste a Gemini API key; a free one is available from aistudio.google.com. Tap **Test**. The default model is `gemini-3.5-flash-lite`, and any Gemini or Gemma model id works. Without a key, JotBot only spots commands that start with "Tell/Ask <bot>…" or "<Bot>, …".
3. Under **Bots**, check that each bot points to the right app. Tap a bot to change its app.
4. Under **Phone assistant**, tap **Open default apps** and pick JotBot as the Digital assistant app. Then go to Settings → Advanced features → Side button and set "Press and hold" to Digital assistant.

## Code map
| File | What it does |
|---|---|
| `MainActivity.kt` | Notes list, mic, speech recognition, send flow |
| `Classifier.kt` | Model call + fallback rules: decides note vs command and which bot |
| `Router.kt` | Hands the command to the bot's app (share → open app → chooser) |
| `Bots.kt` | Bot list, aliases, app matching, custom bots |
| `Note.kt` | Note model and local JSON storage |
| `SettingsActivity.kt` | Key, model, language, bots, assistant setup |
