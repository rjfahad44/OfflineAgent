# Offline AI Agent (Android, Jetpack Compose, LiteRT-LM + GGUF)

Inference runs entirely on the device: chat streaming, tool use, saved notes,
persistent chat history, markdown replies and a full settings screen.
Models can be `.litertlm` (LiteRT-LM, GPU with CPU fallback) or `.gguf`
(llama.cpp, CPU): both can stay installed and you can switch engines at any
time. `INTERNET` is used only for the optional model download in Settings and
for web search — normal conversations stay on the phone.

## Features

- **Chat surface modelled on ChatGPT / Claude**: branded neutral theme (light and
  dark, no Material You tinting), borderless assistant replies with a spark mark,
  right-aligned user bubbles, pill composer with a circular send button, typing
  dots while the first tokens arrive, and a jump-to-latest button.
- **Empty state with suggestion cards** that pre-fill the composer (timer, note,
  device status, open an app).
- **History drawer**: search, date grouping (Today / Yesterday / 7 days / 30 days /
  Older), per-chat delete. Past chats open read-only because the model context is
  per session; a bar offers "New chat".
- **Persistent history** (Room): chats survive restarts. Launch always lands on a
  fresh chat so context is never silently lost.
- **Notes screen**: searchable list with timestamps and delete.
- **Markdown rendering** in replies: headings, bullet and numbered lists, fenced
  code blocks, quotes, rules, bold / italic / inline code / links.
- **Settings screen**, split into cards:
  - *Appearance* — System / Light / Dark chips; the palette and the system bars
    switch immediately and the choice persists.
  - *Model* — LiteRT-LM / GGUF engine chips, installed model name and size,
    load / replace (file picker, engine auto-detected) / download from a direct
    URL (progress, cancel, per-engine format) / delete with confirmation.
  - *Generation* — temperature, top-K, top-P.
  - *System prompt* — editable, with restore-to-default; empty means the built-in
    prompt tuned for small offline models.
  - *Performance* — live app RAM (PSS) against device RAM, app storage against
    free space, refreshed every two seconds.
  - *Data* — confirmed "clear all chat history".
- **One default system prompt** (`agent/SystemPrompt.kt`) written for tiny models:
  tool-first, no invented facts, short answers, markdown rules, reply in the
  user's language.
- **Launcher icon and window theme** so the cold start matches the app instead of
  flashing white.
- **On-device tools** (executed automatically by LiteRT-LM; for GGUF a compact
  JSON tool loop in the agent layer calls the same `AgentTools`):
  - `getCurrentTime`, `setTimer`, `setAlarm`
  - `saveNote`, `searchNotes`
  - `listApps`, `openApp`
  - `getBatteryStatus`, `getStorageInfo`, `copyText`
  - `sum` (math sanity check)
  - `web_search` — keyless DuckDuckGo HTML search for fresh/verified facts
    when the phone is online (top results with title, URL and snippet). Before
    each request the app checks live connectivity (`NETWORK: ONLINE/OFFLINE`
    is added to the system prompt every turn), and when a message needs fresh
    facts it runs the search itself and injects the top results into the prompt
    so small models do not skip the tool call. Offline/failed searches fall back
    to local knowledge with a short "may be outdated" note.

## Architecture

```
┌──────────────── UI (Compose) ────────────────┐
│ ChatScreen (drawer/threads) │ NotesScreen   │
│ SettingsScreen │ MarkdownText renderer       │
└───────────────────┬──────────────────────────┘
                    │ events
┌───────────────────▼──────────────────────────┐
│ ChatViewModel                                │
│  StateFlow<ChatUiState>; throttled stream    │
│  Room history + notes; SettingsStore (prefs) │
└───────────────────┬──────────────────────────┘
                    │
┌───────────────────▼──────────────────────────┐
│ AgentEngine (facade, picks active engine)    │
│  ├─ LiteRtBackend: Engine > Conversation     │
│  │    GPU backend, CPU fallback, @Tool loop  │
│  └─ GgufBackend: LlamaContext (llama.cpp)    │
│       manual chat templates, JSON tool loop  │
└───────┬───────────────────────────┬─────────┘
        │ tools                       │ model file
┌───────▼────────┐          ┌────────▼────────┐
│ AgentTools      │          │ ModelStore      │
│ time/alarms,    │          │ filesDir/models│
│ notes, apps,    │          │ model.litertlm │
│ battery/storage,│          │ model.gguf     │
│ clipboard, math │          │ (SAF import)   │
└───────┬────────┘          └─────────────────┘
        │
┌───────▼──────────────────────────────────────┐
│ Room v2: notes + threads + messages          │
│ SharedPreferences: sampling, prompt, thread  │
└──────────────────────────────────────────────┘
```

Agent loop: LiteRT-LM runs tool calling for you (tool calls are executed
automatically and results are sent back to the model until the final answer).
The GGUF backend builds the chat prompt for the model family found in the GGUF
metadata (Gemma, Llama 3, Phi-3, Mistral, ChatML) and runs its own JSON tool
loop over the same tools after each generation.

## Setup

1. Build the project (toolchain below) or merge the `app/src/main/...` files into
   your own project; Gradle, manifest and ProGuard bits are already wired.
2. Download a **tool-capable** `.litertlm` model from the LiteRT Community on
   Hugging Face (FunctionGemma; Gemma 3/4 checkpoints that expose function
   calling work). Plain chat models ignore tools.
3. Put it on the phone: `adb push model.litertlm /sdcard/Download/`
4. Run on a **real device** (emulators are very slow for LLMs).
   First launch: pick the file. It is copied once.
5. Optional GGUF: also push a `.gguf` file (e.g. Gemma 3 1B/4B Q4_K_M,
   Llama 3.2, Qwen 2.5, Phi-3 — a chat/instruct build) and pick it from the
   setup screen or Settings → Model → GGUF. Both files can be installed at the
   same time; the engine chips switch between them.

## Notes

- `INTERNET` is used by `ModelDownloader` (a direct `.litertlm` or `.gguf`
  link typed in Settings) and web search (DuckDuckGo HTML results).
  `ACCESS_NETWORK_STATE` is used before every request to add
  `NETWORK: ONLINE` / `NETWORK: OFFLINE` to the system prompt and to skip
  pre-search instantly when offline. Inference, local tools, history and notes
  stay on the device; `<queries>` in the manifest lets the app see launchable
  apps on Android 11+ (no `QUERY_ALL_PACKAGES`).
- `engine.initialize()` can take ~10 s; it runs on `Dispatchers.Default`.
- GGUF runs on llama.cpp via `llamacpp-kotlin` (prebuilt JNI, CPU, no NDK
  needed). The GGUF prompt is rebuilt from the in-memory chat history each turn
  and the native side reuses the KV cache for the shared prefix; the context
  fits 4096 tokens and trims old turns when needed.
- `SettingsStore` remembers the active engine; existing installs with only
  `model.litertlm` keep working unchanged.
- Tools run on LiteRT-LM's thread, so the Room DAOs are intentionally blocking.
- If `Stop` leaves the conversation in a bad state on your LiteRT-LM version,
  `newChat()` calls `agent.resetConversation()` after cancelling.
- Room database is at v2 with a real migration (notes survive the upgrade).
- Release builds: keep the ProGuard rules; the library reads tool annotations by
  reflection.
- API names follow the LiteRT-LM Kotlin guide; the Google AI Edge Gallery source
  is the reference if a signature differs in your version.

## Build toolchain (as configured)

- Gradle 9.6.0 wrapper; AGP 9.5.1; Kotlin 2.3.21; Compose compiler plugin 2.3.21; KSP 2.3.16
- `com.google.ai.edge.litertlm:litertlm-android:0.20.1` (pinned; pulls `litert:2.4.1`, gson, kotlin-reflect, coroutines)
- `io.github.ljcamargo:llamacpp-kotlin:0.5.1` (prebuilt llama.cpp JNI for all ABIs, no NDK/CMake required)
- `compileSdk = 37`, `minSdk = 26`, `targetSdk = 37`
- AGP 9 ships built-in Kotlin support, so no standalone `kotlin-android` plugin or `kotlinOptions {}` block

### Command line

```powershell
# JDK: Android Studio bundled JBR (C:\Program Files\Android\Android Studio\jbr)
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleDebug          # outputs app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat installDebug            # build + install to the connected device
```

`gradle.properties` raises the daemon heap (`-Xmx4g`) because DEX merging of the
LiteRT native libraries and Compose can exceed the default heap.
