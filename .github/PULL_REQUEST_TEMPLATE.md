## Summary

<!-- Describe what this pull request changes and why. -->

## Type of change

- [ ] Bug fix
- [ ] New feature / connector
- [ ] OEM device compatibility (Samsung, Xiaomi, OnePlus, etc.)
- [ ] Translation / i18n
- [ ] Security hardening / tests
- [ ] Documentation

## Checklist

- [ ] `python -m pytest -q` passes locally
- [ ] If Web UI sources (`clovis/ui/src/`) changed, `python tools/page/assembler.py` was run and `clovis/ui/index.html` is updated
- [ ] Zero third-party Python runtime dependencies added (stdlib-only server)
- [ ] Line endings preserved (LF everywhere, except `clovis/agent.py`, `clovis/policy.py`, `tests/test_clovis.py`, and `CHANGELOG.md`)
- [ ] No secrets, API keys, tokens, keystores, personal data, or binary models committed
- [ ] Security rules in `clovis/policy.py` and provenance gates are preserved (or discussed in an issue first)
- [ ] Contributions are licensed under Apache-2.0
