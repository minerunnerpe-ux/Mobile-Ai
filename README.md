# Mobile AI — fully offline wake-word voice assistant for Android

A private voice assistant that runs **100% on your phone with zero internet**:
wake word ("hey phone"), offline speech recognition (Vosk), an on-device rule
brain, and Android's built-in text-to-speech voice. The app has **no internet
permission at all** — your voice physically cannot leave the phone.

Built for low-end hardware like a Galaxy A05s (4 GB RAM) — no cloud, no Termux.

## What it can do (all offline)

- **Wake word**: always-on listening for **"hey phone"** (or "hey assistant")
- **Time & date**: "what time is it", "what day is it"
- **Timers**: "set a timer for 5 minutes", "cancel the timer"
- **Reminders**: "remind me in 10 minutes to call mom", "remind me to stretch"
- **Memory**: "remember my birthday is June 5" → later "when is my birthday"
- **Apps**: "open calculator", "open whatsapp"
- **Flashlight**: "flashlight on", "flashlight off", "toggle the flashlight"
- **Battery**: "what's my battery"
- **Math**: "what is 24 times 8"
- Small talk: "hello", "who are you", "thank you"

## How to build it (one-time, needs a PC)

There is no way to compile an Android app on the phone itself without Termux,
so you need **one ~20-minute session with Android Studio on any computer**.
After that, everything happens on your phone, forever offline.

1. Install [Android Studio](https://developer.android.com/studio) on a PC.
2. `Code` → `Get from VCS` → paste this repo URL → open the project.
   If Studio asks about a missing Gradle wrapper, let it use its default Gradle.
3. Let it sync. The first build **downloads the 40 MB Vosk voice model once**
   and bundles it inside the APK (that is the last time anything touches the
   internet).
4. Enable **Developer options** on your phone (tap "Build number" 7 times in
   Settings → About phone), enable **USB debugging**, plug in the phone, and
   press **Run** in Android Studio. Or use `Build` → `Build APKs` and copy the
   APK to the phone to install it.

## Using it

1. Open **Mobile AI**, grant microphone + notification permissions.
2. Tap **Start listening**.
3. Say **"hey phone"** → you'll hear a beep → say your command.
4. After ~10 seconds of silence it goes back to wake-word listening.

### Important Samsung settings

Samsung kills background apps aggressively. For reliable always-on listening:

- Settings → Apps → Mobile AI → Battery → **Unrestricted**
- Settings → Battery → Background usage limits → remove Mobile AI from
  "Sleeping apps" / "Deep sleeping apps"

## Privacy

- No `INTERNET` permission in the manifest: the OS blocks all network access.
- Speech recognition (Vosk), the brain, and the voice (system TTS) all run
  on-device.
- Your memory notes live only in the app's private storage.

## Project layout

```
app/src/main/java/com/minerunner/mobileai/
  MainActivity.kt      UI, permissions, model unpacking
  AssistantService.kt  Always-on wake word, Vosk streaming, TTS, state machine
  Brain.kt             Intent parsing + actions (timers, apps, torch, math…)
  MemoryStore.kt       remember/recall facts (JSON in private storage)
app/build.gradle.kts   Downloads + bundles the Vosk model at build time
```

## Troubleshooting

| Problem | Fix |
|---|---|
| Gradle sync fails on `vosk-android:0.4.54` | Change the version in `app/build.gradle.kts` to `0.4.50` |
| Build says network blocked | The one-time model download needs normal internet on the PC (corporate proxies can block it) |
| Assistant stops listening in your pocket | Apply the Samsung battery settings above |
| Wake word too sensitive/insensitive | Say "hey phone" clearly with a short pause before the command |

## Future upgrade path

The 4 GB RAM / Adreno 610 GPU in this phone class is below the floor for a
smooth on-device LLM (even 0.5B models crawl on its CPU). If you later want a
chatty LLM brain, the cleanest offline option is swapping `Brain.kt`'s fallback
for MediaPipe's LLM Inference API with a Gemma 2B int4 model — it will run,
just slowly, and only if you accept ~1.5 GB of RAM pressure.
