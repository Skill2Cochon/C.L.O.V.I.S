# Contributing

Contributions are accepted under the project license, [Apache-2.0](LICENSE). Please open an issue before a large change.

**Testing counts as contributing.** The app runs on many phones we do not own: say which brand, model and Android version you use, what you did and what happened. The in-app report fills in the technical part. Never post a name, number, key or private message.

- **Line endings**: everything is LF, except `jarvis/agent.py`, `jarvis/policy.py` and `tests/test_jarvis.py` (CRLF). `.gitattributes` converts nothing: keep each file as it is.
- **Server**: Python standard library only. Files under 800 lines for new code. Tests in `tests/`, run with `python -m pytest -q`.
- **App**: plain Java, no Gradle. Decision logic lives in classes without Android imports, each with a bench in `android/check/`, run by `android/build.sh`.
- **Page**: edit `jarvis/ui/src/`, then run `python tools/page/assembler.py`. Never edit `jarvis/ui/index.html` by hand.
- **Version**: one number for app, server and page, in `jarvis/VERSION`. Add a section to `CHANGELOG.md`.
- **Never commit**: keys, tokens, keystores, `config.json`, journals, models, APKs, audio, or anyone's name, number or address. Use invented names in tests.
- **Security rules** in `policy.py` are not loosened without a discussion first.
