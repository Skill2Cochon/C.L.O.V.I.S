# Changelog

## 1.89 (03/12/2026)

- Translated all remaining static Settings sub-screens (Appearance, Voice, Wake word, Copilot, Notifications, Listening, Model and key, Connections, Memory and writing style, Approval cards) into all 10 languages (67 new keys).
- Updated `README.md` with the translated English labels for Settings and "Report a problem".

## 1.88 (03/12/2026)

- Added a native "Licenses" screen under Settings > Advanced > About (`LicenseCatalog`, `LicensesDialog`, `ClovisBridge.openLicenses`), reading all bundled third-party license texts from `assets/licences/` offline.
- Translated the "About", "Advanced", and "What I can do" screens into all 10 supported languages.

## 1.87 (03/12/2026)

- English task requests and negations are now accepted (`agent_tasks.py`).
- Fixed refusal replies from `tasks`, `calendar`, and `drive` no longer mark the turn as having read third-party data (`agent_loop.FIXED_REFUSALS`).
- System prompt now answers in the language of the user's message (French by default) and forbids quoting unread files or emails.
- Drive search results explicitly state that no file content has been read yet.
- Silent listening capability lines clarify that Clovis supports it and explain how the user turns it on or starts it (without changing any safety guard).
- Reminder limit messages point to Calendar for other days/beyond 7 days and to Routines for recurring items.

## 1.86 (03/12/2026)

- Added read-only `weather` tool (`clovis/agent_weather.py`, Open-Meteo, 1 to 3 days), offered on every turn without approval cards, using either a city named in the user's request or the phone's time zone, and blocked after a Drive read.

## 1.85 (01/12/2026)

- The briefing audio is MP3 again, and new Gemini and Groq keys work (closed default models replaced).
- The APK now carries every third-party license text (`assets/licences/`), and the build refuses an undeclared native library.
- Dedicated signing key for Clovis; the build reads it from `CLOVIS_KEYSTORE_DIR` when set, and the SDK path from `ANDROID_SDK`.
- README: "Use at your own risk" section.

## 1.84 (01/12/2026)

First version prepared for publication. Earlier history is private and is not published.

- The server runs inside the app by default.
- "Report a problem": a report you read before you post it; offered after a crash.
- Seven native libraries removed from the embedded Python.
