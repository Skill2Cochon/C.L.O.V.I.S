<p align="center"><img src="docs/clovis-banner.png" alt="Clovis, a living sphere held in a network of nodes" width="820"></p>

<p align="center">
  <a href="https://github.com/Skill2Cochon/C.L.O.V.I.S/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/Skill2Cochon/C.L.O.V.I.S/ci.yml?branch=main&style=for-the-badge&label=CI" alt="CI status"></a>
  <a href="https://github.com/Skill2Cochon/C.L.O.V.I.S/releases/latest"><img src="https://img.shields.io/github/v/release/Skill2Cochon/C.L.O.V.I.S?style=for-the-badge&label=APK&color=8e1b3e" alt="Latest release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-d4a017?style=for-the-badge" alt="License Apache 2.0"></a>
  <img src="https://img.shields.io/badge/Python-stdlib%20only-3776AB?style=for-the-badge&logo=python&logoColor=white" alt="Python standard library only">
  <img src="https://img.shields.io/badge/Android-11%2B%20arm64-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 11+ arm64">
  <a href="https://discord.gg/HxCMQZFzDc"><img src="https://img.shields.io/badge/Discord-Join%20the%20community-5865F2?style=for-the-badge&logo=discord&logoColor=white" alt="Join the Clovis Discord"></a>
</p>

# Clovis

<sub><b>C</b>lever <b>L</b>ittle <b>O</b>pen <b>V</b>alet <b>I</b>n your <b>S</b>martphone</sub>

**Clovis, a voice assistant on your phone.** You talk to it, it does things in your apps. Free, open source, with the AI model you choose.

*“Reply to Paul that I'm ten minutes late.” “Play my morning briefing.” “Add Google and Claude to my morning news.” “Silence.”*

[Version française](README.fr.md) · **[Official Website](https://clovis-app.vercel.app/)** ([Features](https://clovis-app.vercel.app/features.html) · [Privacy & Architecture](https://clovis-app.vercel.app/architecture.html) · [Install & FAQ](https://clovis-app.vercel.app/install.html))

Vote on what comes next in **#roadmap**, propose ideas in **#ideas-and-votes**.

<p align="center">
  <img src="docs/screens/screen-home.png" alt="Clovis home screen and approval card" width="185">&nbsp;
  <img src="docs/screens/screen-topo.png" alt="Clovis morning podcast briefing with filtered important emails" width="185">&nbsp;
  <img src="docs/screens/screen-privacy.png" alt="Clovis on-device privacy and zero cloud server" width="185">&nbsp;
  <img src="docs/screens/screen-voice.png" alt="Clovis Chirp 3 HD studio voice and targeted news settings" width="185">
</p>

> **Early version, we need testers.** So far it has run on one phone only. Phones differ, so yours may break it: that is exactly what we want to know. [Report a problem](#help-us-test) or read [what is missing](#what-is-missing) first. Use it [at your own risk](#use-at-your-own-risk).

## What it does

- **Hears you locally.** The wake word and the speaker check run on the phone, and so does dictation with the engines inside the app. If those are unavailable, it falls back to Android's own speech service (or the browser's), which may send audio to its provider.
- **Morning podcast briefing (v2.9).** A NotebookLM-style two-voice debriefing covering your Google Calendar, Google Tasks, weather, custom Google News topics (e.g. Google, Claude Anthropic), and **filtered important human Gmail messages** (ads, bots, notifications, and sensitive emails stay protected). Afterward, ask Clovis to debate any topic from the briefing.
- **Acts in your apps.** It reads the screen, taps, types, opens apps, calls, sends messages, plays music, and sets timers.
- **Asks first.** Once it has read someone else's message, sending something you did not dictate needs your approval, with the full text shown. A few gestures are exempt: music search, maps and clipboard.
- **Studio voice & voice self-configuration.** British butler persona with full English & French parity, optional free-tier Google Cloud TTS Chirp 3 HD `Charon` voice (900k chars/month hard cap), and `clovis_settings` so you can adjust preferences directly by voice.
- **Uses your key, your model — or a local on-device LLM.** DeepSeek by default, or Claude, Mistral, Gemini, OpenAI, Groq, OpenRouter, or a keyless local server on `http://127.0.0.1:<port>/v1`.
- **10 languages built in.** English, French, Spanish, German, Brazilian Portuguese, Hindi, Indonesian, Japanese, Russian, and Simplified Chinese.
- **Knows when to be quiet.** Say “silence” and it stops, answers nothing and closes the microphone.

## Get started

The app follows your phone's language (10 languages included). Names in quotes below are the English texts of the app.

1. **Download** the APK from the [latest release](https://github.com/Skill2Cochon/C.L.O.V.I.S/releases/latest). Android 11 or later, arm64.
2. **Check it.** The release page lists the APK's SHA-256. Compare it with yours: `sha256sum clovis-*.apk` (Linux, macOS, Git Bash) or `certutil -hashfile clovis-2.19.apk SHA256` (Windows). If they differ, delete the file.
3. **Allow the install (no cable needed).** Android asks to let the app you used (browser, Files) install unknown apps. Allow it, go back, then install.
   - **Samsung Galaxy (One UI):** turn off *Auto Blocker* first (*Settings → Security and privacy → Auto Blocker → Off*), tap *More details → Install anyway* on Play Protect if shown, and unlock *Allow restricted settings* from the `⋮` menu on Clovis's App info screen before enabling Accessibility ([Samsung guide](https://clovis-app.vercel.app/install.html#samsung)).
4. **Open Clovis.** A welcome screen (“Hello, I'm Clovis.”, step 1 of 3) tells you what stays on the phone and what goes elsewhere. Tap “Continue”.
5. **Enter your API key** (step 2 of 3, “To think, I need a service.”). DeepSeek is selected by default. Tap “Where to find my key” ([platform.deepseek.com/api_keys](https://platform.deepseek.com/api_keys)), create a key, paste it in “DeepSeek key”, tap “Try the key”, wait for “Key valid”, then tap “Continue”. The provider bills your own card: set a spending limit there. DeepSeek processes your requests in China; pick another provider in the same list if you prefer. You can change it later in “Settings” > “Model and key”.
6. **Grant the two required permissions** (next screen). Pick a listening mode (“Always on” is the default), then tap “Allow” next to “Microphone”, then next to “App notifications”. Android asks for each (the notification prompt only exists on Android 13 and later). Both are needed to continue. If Android has blocked one, tap “Open settings”, then Permissions.
7. **Say the wake word.** The test screen says: say “Hey Jarvis” (the wake word is still Jarvis, see [what is missing](#what-is-missing)). The phone answers with a beep. Tap “Let's go”.
8. **Turn on the accessibility service.** Without it Clovis cannot read the screen or tap. Open “Settings” (top of the main screen) > “What I can do”, find “Act on screen” and tap “Open page”. Android opens its Accessibility settings: find **Clovis**, switch it on and accept. If the switch is greyed out, go back to “Android restricted settings” and tap “Open app info”, allow restricted settings from the menu of that Android page, and try again. Contacts, calls, texts and battery are on the same screen and optional.
9. **Try a first order.** Say “Hey Jarvis”, wait for the beep, then: *“Open the clock.”*
10. **It does not work?** Ask in [Discord](https://discord.gg/HxCMQZFzDc), channel **#install-help**, or [open an issue](https://github.com/Skill2Cochon/C.L.O.V.I.S/issues/new/choose). In the app, “Settings” > “Advanced” > “About” > “Report a problem” prepares a report you can read before posting.

## Reusable open-source building blocks

Beyond the Android app itself, C.L.O.V.I.S. ships Apache-2.0 engineering components designed with **zero third-party Python runtime dependencies** and **8,400+ automated tests** (`pytest` + pure-Java benches):

- **Embedded CPython 3.14 inside a plain-Java, no-Gradle Android APK** ([`tools/python-embarque/`](tools/python-embarque/), `ServerService.java` via JNA) — a reproducible blueprint for bundling a full Python 3.14 runtime in an Android app without Gradle or Chaquopy.
- **Pure-Java `MelSpectrum` audio DSP** (`MelSpectrum.java`, 72 unit checks) — computes openWakeWord-compatible Mel spectrograms directly in Java without shipping `melspectrogram.onnx`.
- **Deterministic LLM agent security & prompt-injection fencing** (`clovis/policy.py`, `clovis/agent_provenance.py`, `clovis/privacy.py`, `clovis/llm_failover.py`) — nonce-fenced untrusted content, server-side provenance gates, approval cards, banking/auth blocklists, and multi-provider failover supporting **Claude (Anthropic)**, DeepSeek, Mistral, Gemini, OpenAI, Groq, OpenRouter, and local OpenAI-compatible servers.
- **Zero-dependency Google OAuth 2.0 + PKCE & Workspace connectors** (`clovis/google_auth.py`, `gcal.py`, `gtasks.py`, `gcontacts.py`, `gdocs_sheets.py`, `gmail.py`, `gyoutube.py`) — pure Python standard library, strict host allowlists, zero PII in logs.

Installable locally as a standard Python package (`pip install -e .`) via [`pyproject.toml`](pyproject.toml).

## What leaves the phone

- **To the model provider you chose:** the text of your request, and what the tools read for it (screen text, notifications, contacts, attachments).
- **To Google, only if you connect it:** Calendar, Tasks, Contacts, Profile, YouTube, Docs/Sheets (`drive.file`), and optional Gmail/Drive calls, with the rights you granted. See our [Privacy Policy](https://clovis-app.vercel.app/privacy.html) (Google API Limited Use disclosure) and [Play Store & OAuth guide](docs/PLAY_STORE_AND_OAUTH.md).
- **For the morning briefing, off by default:** your city, entered or guessed from the time zone, goes to Open-Meteo, and the briefing text goes to Gemini if you add a key for its voices.
- **For a wallpaper:** the image is downloaded from the site you or the model named.

The local server listens on `127.0.0.1` only, and bridge requests are signed.

## Help us test

1. Build it, or install an APK you trust, and use it for a day.
2. Something wrong? Open “Settings” > “Advanced” > “About” and tap “Report a problem”.
3. Read the report, edit it, then post it on GitHub.

After a crash, the app offers the report by itself. **It never sends anything alone.** The report holds the app and Android versions, the brand and model, the recent stops and the call stacks: no message text, name, number or key. Fixes are welcome too: see [CONTRIBUTING.md](CONTRIBUTING.md).

## What is missing

- **The wake phrase is still “Hey Jarvis”**, even though the assistant is called Clovis: a “Hey Clovis” wake word model does not exist yet. It will come later, with no date promised.
- **The model behind it, `hey_jarvis_v0.1.onnx`, is licensed CC BY-NC-SA 4.0** (non-commercial). It is not in this repository.
- **A fresh install is not proven yet.** The server now runs inside the app by default and no longer needs Termux, but it has only been proven on a phone that came from an older version.
- **One phone only.** Android 11 or later, arm64 (targets Android 15 / `targetSdk 35`). Other brands are untested.
- **Where other brands are likely to break** (please report): background listening killed by the maker's battery saver (Samsung, Xiaomi, Huawei, Oppo, OnePlus), listening during a call (written for Google's phone app), French voice without Google's voice engine, the on-screen dot misplaced, not enough memory for the larger dictation model.
- **Google OAuth verification is in progress.** Official release APKs include the built-in Android OAuth client (for Calendar, Tasks, Contacts, Profile, and `drive.file`), and you can also configure your own Google Cloud client in Settings.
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
