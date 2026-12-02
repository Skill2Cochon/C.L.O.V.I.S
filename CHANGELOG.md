# Changelog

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
