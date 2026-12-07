# Contributing

Contributions are accepted under the project license, [Apache-2.0](LICENSE), and follow our [Code of Conduct](CODE_OF_CONDUCT.md). Please open an issue before a large change.

**Testing counts as contributing.** The app runs on many phones we do not own: say which brand, model and Android version you use, what you did and what happened. The in-app report fills in the technical part. Never post a name, number, key or private message.

## Local development quickstart

```bash
python -m pip install -e ".[dev]"
python -m pytest -q
```

- **Line endings**: everything is LF, except `clovis/agent.py`, `clovis/policy.py`, `tests/test_clovis.py`, and `CHANGELOG.md` (CRLF). `.gitattributes` converts nothing: keep each file as it is.
- **Server (`clovis/`)**: Python standard library only (zero third-party runtime dependencies). Keep new files under 800 lines. Tests live in `tests/` and run in CI on every PR via GitHub Actions.
- **App (`android/`)**: plain Java, no Gradle. Decision logic lives in classes without Android imports, each with a pure-Java bench in `android/check/`, run by `android/build.sh`.
- **Web UI (`clovis/ui/`)**: edit `clovis/ui/src/`, then run `python tools/page/assembler.py`. Never edit `clovis/ui/index.html` by hand.
- **Version**: one number for app, server and page, in `clovis/VERSION` (also read dynamically by `pyproject.toml`). Add a section to `CHANGELOG.md`.
- **Never commit**: keys, tokens, keystores, `config.json`, journals, models, APKs, audio, or anyone's name, number or address. Use invented names in tests.
- **Security rules** in `clovis/policy.py` and provenance gates are not loosened without a discussion first. For private security disclosures, see [SECURITY.md](SECURITY.md).

## Good first areas to help

- **Device compatibility reports & fixes**: battery optimization, call audio, TTS engines, and OEM quirks on Samsung, Xiaomi, OnePlus, Oppo, Nothing, and Sony phones.
- **Translations**: improving the 10 built-in locales (`clovis/ui/src/i18n/` and `android/res/values*/strings.xml`) or adding new ones.
- **Open wake-word models**: training and evaluating an Apache-2.0 / MIT-licensed *"Hey Clovis"* model to replace the non-commercial `hey_jarvis_v0.1.onnx`.
- **Stdlib-only connectors & tools**: pure Python standard library integrations with full unit tests and prompt-injection fencing.
