# Mobile AI — your own offline voice assistant

## What is this? (plain English)

This is a small app for your Android phone. You tap a button, and it listens
for you to say **"hey phone"**. Then you can ask it things like:

- "what time is it?"
- "set a timer for 5 minutes"
- "remember my birthday is June 5" (and later ask "when is my birthday?")
- "open calculator"
- "flashlight on"
- "what is 12 times 8"

It talks back out loud. It works **with no internet at all** — nothing you say
ever leaves your phone.

## Words you'll see (tiny dictionary)

| Word | What it actually means |
|---|---|
| **Android Studio** | A free program for your computer that turns code into an app you can install |
| **Gradle / sync** | The first time you open a project, the computer downloads some free parts it needs. "Syncing" = that download. Waiting is normal. |
| **APK** | The app file for Android (like an .exe for Windows) |
| **USB debugging** | A phone switch that lets your computer put the app on your phone |
| **Run ▶** | The green button that puts the app on your phone and opens it |

## What you need

1. The phone (you have it ✅)
2. A Windows/Mac computer **one time only**, to turn this code into an app
3. The USB cable that charges your phone

After the one-time setup you never need the computer again.

---

## Do this, step by step

### Part 1 — on the computer (one time)

**Step 1.** Download and install **Android Studio** (free):
https://developer.android.com/studio
It's a big download (about 1 GB) — just click Next, Next, Finish on everything.

**Step 2.** Open Android Studio. Click **"Get from VCS"** (or File → New →
Project from Version Control). Paste this address:

```
https://github.com/minerunnerpe-ux/Mobile-Ai.git
```

Click **Clone**. Wait for it to open.

**Step 3.** Now it will say **"Syncing"** or show progress bars at the bottom.
**This is normal — it's downloading free parts. It can take 10–20 minutes.**
Just wait until the bars stop.

- If a red error appears at the end → take a screenshot of it and send it to
  me. That's it.

**Step 4.** If there were no errors, you're done with the computer forever.
(There is one extra button-press below in Part 3 if you use the cable method.)

### Part 2 — on the phone (one time)

**Step 5.** Turn on "USB debugging":

1. Open **Settings** on your phone
2. Tap **About phone** → tap **Software information**
3. Find **Build number** and tap it **7 times fast**
   (it will say "You are now a developer!")
4. Go back to Settings → you'll find a new item: **Developer options**
5. Open it and switch **USB debugging** ON

**Step 6.** Plug the phone into the computer with the charging cable.
A message appears on the phone: "Allow USB debugging?" → tap **Allow**.

### Part 3 — put the app on the phone

**Step 7 (cable way — easiest).** In Android Studio, pick your phone's name in
the dropdown at the top, then press the big green **▶ Run** button.

- The **first time** it also downloads one extra file (the voice, ~40 MB).
  Wait a few minutes. This is the **only** time the app world touches the
  internet — after this, the app works with internet switched off.

**Step 7 (no cable way).** In Android Studio: menu **Build → Build App Bundle(s)
/ APK(s) → Build APK(s)**. When it finishes, click **locate** in the little
popup — you get a file called `app-debug.apk`. Send that file to your phone
(email, WhatsApp to yourself, USB copy), open it on the phone, and allow
"Install from unknown sources" when it asks.

### Part 4 — use it!

**Step 8.** Open the **Mobile AI** app on your phone.

- It asks for **microphone** and **notifications** permission → tap **Allow**
- Tap **Start listening**

**Step 9.** Say: **"hey phone"** — you'll hear a beep. Then say:

- "what time is it"
- "set a timer for 1 minute"
- "remember my favorite color is blue"
- "when is my favorite color?"
- "what's my battery"

After 10 seconds of quiet it goes back to sleep, waiting for "hey phone" again.

**Step 10 (important for Samsung).** So the phone doesn't kill the app:

1. Settings → Apps → **Mobile AI** → Battery → **Unrestricted**
2. Settings → Battery → Background usage limits → make sure Mobile AI is
   **not** in "Sleeping apps" / "Deep sleeping apps"

---

## Something not working?

| What you see | What to do |
|---|---|
| Red error while syncing (Step 3) | Screenshot it and send it to me — I'll fix it |
| "No devices" when pressing Run | Check the cable, and that you tapped "Allow" on the phone |
| App opens but doesn't hear you | Check mic permission: Settings → Apps → Mobile AI → Permissions |
| It stops listening after a while | Do Step 10 (Samsung battery settings) |
| It hears you but no voice replies | Install an English text-to-speech voice: Settings → General management → Text-to-speech |
