<p align="center"><img src="docs/clovis-banner.png" alt="Clovis, a living sphere held in a network of nodes" width="820"></p>

# Clovis

**Think Jarvis, on your phone.** You talk to it, it does things in your apps. Free, open source, with the AI model you choose.

*“Reply to Paul that I'm ten minutes late.” “What did I miss?” “Silence.”*

[Version française](README.fr.md)

> **Early version, we need testers.** So far it has run on one phone only. Phones differ, so yours may break it: that is exactly what we want to know. [Report a problem](#help-us-test) or read [what is missing](#what-is-missing) first. Use it [at your own risk](#use-at-your-own-risk).

## What it does

- **Hears you locally.** The wake word and the speaker check run on the phone, and so does dictation with the engines inside the app. If those are unavailable, it falls back to Android's own speech service (or the browser's), which may send audio to its provider.
- **Acts in your apps.** It reads the screen, taps, types, opens apps, calls, sends messages, plays music and sets timers.
- **Asks first.** Once it has read someone else's message, sending something you did not dictate needs your approval, with the full text shown. A few gestures are exempt: music search, maps and clipboard.
- **Uses your key, your model.** DeepSeek by default, or Claude, Mistral, Gemini, OpenAI, Groq, OpenRouter, or your own server.
- **Knows when to be quiet.** Say “silence” and it stops, answers nothing and closes the microphone.

## What leaves the phone

- **To the model provider you chose:** the text of your request, and what the tools read for it (screen text, notifications, contacts, attachments).
- **To Google, only if you connect it:** Gmail, Calendar, Tasks and Drive calls, with the rights you granted.
- **For the morning briefing, off by default:** your city, entered or guessed from the time zone, goes to Open-Meteo, and the briefing text goes to Gemini if you add a key for its voices.
- **For a wallpaper:** the image is downloaded from the site you or the model named.

The local server listens on `127.0.0.1` only, and bridge requests are signed.

## Help us test

1. Build it, or install an APK you trust, and use it for a day.
2. Something wrong? Open **Settings > About > Report a problem** (the app is in French: *Réglages > À propos > Signaler un problème*).
3. Read the report, edit it, then post it on GitHub.

After a crash, the app offers the report by itself. **It never sends anything alone.** The report holds the app and Android versions, the brand and model, the recent stops and the call stacks: no message text, name, number or key. Fixes are welcome too: see [CONTRIBUTING.md](CONTRIBUTING.md).

## What is missing

- **The wake phrase is still “Hey Jarvis”**, and so is the assistant's own name. “Hey Clovis” does not exist yet.
- **The model behind it, `hey_jarvis_v0.1.onnx`, is licensed CC BY-NC-SA 4.0** (non-commercial). It is not in this repository.
- **A fresh install is not proven yet.** The server now runs inside the app by default and no longer needs Termux, but it has only been proven on a phone that came from an older version.
- **One phone only.** Android 11 or later, arm64. Other brands are untested, and the interface is in French only.
- **Where other brands are likely to break** (please report): background listening killed by the maker's battery saver (Samsung, Xiaomi, Huawei, Oppo, OnePlus), listening during a call (written for Google's phone app), French voice without Google's voice engine, the on-screen dot misplaced, not enough memory for the larger dictation model.
- **No Google client is included.** Create your own OAuth client to use Google.
- **The build script runs on Windows with Git Bash only.**

## Build

You need JDK 17, Python 3.13, the Android SDK (build-tools 35.0.0, platform 35), and the libraries and models listed with their SHA-256 in [`android/libs/SOURCES.txt`](android/libs/SOURCES.txt). None of them are in this repository.

```bash
python -m pytest -q
bash android/build.sh
```

## Use at your own risk

Clovis is a hobby project, **written almost entirely by AI models** ("vibe coding"), and shared as is, for free. Read this before you install it:

- **An AI controls your phone.** It reads your screen, notifications, messages and contacts, taps, types and sends. It can misunderstand you, act in the wrong app or send the wrong text. The safety rules below reduce that risk; they do not remove it.
- **You choose the model and the provider.** Your requests and what the app reads for them go to the provider you pick, under its terms. What you ask, what the model answers and what the phone then does are your responsibility.
- **Do not use it on a phone that holds content you cannot afford to expose or lose** (work data, health, money, other people's secrets). We advise against this kind of technology in that case.
- **No warranty, no liability.** As stated in sections 7 and 8 of the [Apache-2.0 license](LICENSE), the software is provided "as is", without warranty of any kind, and its authors and contributors are not liable for any damage, data loss, sent message, cost or other consequence of its use.

Everyone is welcome to try it, at their own risk. This notice is not legal advice.

## Safety rules

Rules are enforced by code, not by the model: a blocklist for banking, crypto and authentication apps, password fields that are never read or filled, approval cards, and text from other people treated as data, never as orders. The blocklist is incomplete outside Google and Xiaomi phones. Please report security problems privately: see [SECURITY.md](SECURITY.md).

## Licenses

Clovis is licensed under [Apache-2.0](LICENSE). Third-party components keep their own licenses; the current wake word models are for non-commercial use only, so an APK that contains it is too. Third-party components and their texts: [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

Not affiliated with Marvel or Disney.
