"""1.57 : table de `copilot_voice.gate` et `check_class` (pures)."""
import pytest

from jarvis import copilot_voice

CHECKS = ["accepte", "refuse", "eteint", None, "ACCEPTE", " accepte", 1, True]


def expected(mode, locked, check):
    if not locked:
        return (False, "")
    if mode == "toujours":
        return (False, "toujours")
    if mode == "jamais":
        return (True, "jamais")
    if isinstance(check, str) and check == "accepte":
        return (False, "voix_reconnue")
    return (True, "refus" if check == "refuse" else "controle_eteint")


@pytest.mark.parametrize("mode", copilot_voice.MODES)
@pytest.mark.parametrize("locked", [True, False])
@pytest.mark.parametrize("check", CHECKS, ids=repr)
def test_gate_table(mode, locked, check):
    assert copilot_voice.gate(mode, locked, check) == expected(mode, locked, check)


def test_open_phone_never_blocks():
    for mode in copilot_voice.MODES:
        for check in CHECKS:
            assert copilot_voice.gate(mode, False, check) == (False, "")


def test_only_the_exact_string_opens_voix_reconnue():
    opened = [c for c in CHECKS if copilot_voice.gate("voix_reconnue", True, c)[0] is False]
    assert opened == ["accepte"]


def test_unknown_mode_fails_closed():
    assert copilot_voice.gate("n_importe_quoi", True, None)[0] is True


@pytest.mark.parametrize("check,cls", [("accepte", "accepte"), ("refuse", "refuse"), ("eteint", "eteint"), (None, "absente"),
                                       ("ACCEPTE", "autre"), (" accepte", "autre"), (1, "autre"), (True, "autre"),
                                       ("secret", "autre")])
def test_check_class_never_returns_the_value(check, cls):
    assert copilot_voice.check_class(check) == cls
