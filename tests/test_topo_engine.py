"""Topo autonome § 19.3 : types communs et choix du moteur (faux moteurs, aucun réseau)."""
from __future__ import annotations

import dataclasses

import pytest

from clovis import topo_engine
from clovis.topo_engine import AudioResult, EngineError, Estimate, Line


class Fake:
    def __init__(self, name: str, code: str = "") -> None:
        self.name, self.code = name, code

    def ready(self, config):
        return self.code


def test_line_defaults_and_frozen():
    line = Line("A", "Bonjour")
    assert line.ton == "neutre"
    with pytest.raises(dataclasses.FrozenInstanceError):
        line.texte = "x"  # type: ignore[misc]


def test_estimate_and_result_fields():
    assert Estimate(1.5, 0.2).dollars == 0.2
    result = AudioResult(path=None, kind="mp3", seconds=1, octets=2, jetons=3, dollars=0.1, blocs=1)  # type: ignore[arg-type]
    assert (result.kind, result.blocs) == ("mp3", 1)


def test_engine_error_message_is_code():
    error = EngineError("quota")
    assert error.code == "quota" and str(error) == "quota"
    assert EngineError("n'importe quoi").code == "interne"


def test_choose_first_ready():
    engines = [Fake("a", "pas_de_cle"), Fake("b"), Fake("c")]
    assert topo_engine.choose({}, engines).name == "b"


def test_choose_none_when_nothing_ready():
    assert topo_engine.choose({}, [Fake("a", "pas_de_cle")]) is None
    assert topo_engine.choose({}, []) is None


def test_choose_default_uses_gemini_and_needs_key():
    assert topo_engine.ORDER[-1] == "gemini"
    assert topo_engine.choose({}) is None   # sans clé
    engine = topo_engine.choose({"keys": {"gemini": "cle-factice"}})
    assert engine is not None and engine.name == "gemini"
