"""Topo autonome : moteur local sans clé Gemini (voix masculine locale Android jouée par `TopoPlayer`).

Quand l'utilisateur n'a pas configuré de clé Gemini (ou si Gemini échoue : quota, réseau, clé refusée),
ce moteur emballe les répliques du script en mode solo (une seule voix masculine A) dans un fichier JSON adopté
par le même pipeline `TopoDesk` que le MP3/WAV. L'app Android (`TopoPlayer` -> `TopoScriptPlayer`) reconnaît
l'en-tête `{"clovis_script":1,` et lit le monologue avec la meilleure voix masculine française (`TopoVoices.chooseSoloMale`).
"""
from __future__ import annotations

import json
import logging
import os
from datetime import date
from pathlib import Path

from . import topo_rules
from .topo_engine import AudioResult, Engine, EngineError, Estimate, Line

log = logging.getLogger("clovis.topo")

SCRIPT_HEADER = b'{"clovis_script":1,'
WORDS_PER_SECOND = 2.5
MIN_SECONDS = max(topo_rules.DUREE_MIN, 30)
MIN_BYTES = topo_rules.OCTETS_MIN
BINARY = getattr(os, "O_BINARY", 0)


class LocalScriptEngine:
    """Moteur de repli sans réseau : produit un script lisible directement par les voix locales de l'app Android."""

    name = "local"

    def ready(self, config: dict) -> str:
        return ""

    def estimate(self, lines: tuple[Line, ...], today: date) -> Estimate:
        words = sum(len(line.texte.split()) for line in lines if line.texte.strip())
        return Estimate(seconds=max(float(MIN_SECONDS), words / WORDS_PER_SECOND), dollars=0.0)

    def render(self, lines: tuple[Line, ...], out_path: Path, config: dict, workdir: Path, today: date) -> AudioResult:
        items = [{"qui": "A", "texte": line.texte.strip(),
                  "ton": str(line.ton or "neutre")} for line in lines if line.texte and line.texte.strip()]
        if not items:
            raise EngineError("vide")
        payload = json.dumps({"clovis_script": 1, "mode": "solo", "lines": items}, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        if len(payload) > topo_rules.OCTETS_MAX:
            raise EngineError("taille")
        if len(payload) < MIN_BYTES:
            payload = payload + (b" " * (MIN_BYTES - len(payload)))
        handle = os.open(out_path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | BINARY, 0o600)
        try:
            with os.fdopen(handle, "wb") as stream:
                stream.write(payload)
        except OSError as error:
            raise EngineError("interne") from error
        words = sum(len(item["texte"].split()) for item in items)
        seconds = min(topo_rules.DUREE_MAX, max(MIN_SECONDS, int(round(words / WORDS_PER_SECOND))))
        return AudioResult(path=out_path, kind="script", seconds=seconds, octets=len(payload),
                           jetons=0, dollars=0.0, blocs=len(items))


class FallbackEngine:
    """Essaie le moteur principal (ex. Gemini) et se replie automatiquement sur les voix locales en cas d'échec."""

    def __init__(self, primary: Engine, fallback: Engine) -> None:
        self._primary = primary
        self._fallback = fallback
        self.name = primary.name

    def ready(self, config: dict) -> str:
        return "" if self._primary.ready(config) == "" else self._fallback.ready(config)

    def estimate(self, lines: tuple[Line, ...], today: date) -> Estimate:
        return self._primary.estimate(lines, today)

    def render(self, lines: tuple[Line, ...], out_path: Path, config: dict, workdir: Path, today: date) -> AudioResult:
        if self._primary.ready(config) == "":
            try:
                return self._primary.render(lines, out_path, config, workdir, today)
            except Exception as error:  # noqa: BLE001
                log.info("topo auto : repli voix locale apres echec %s (%s)",
                         self._primary.name, getattr(error, "code", type(error).__name__))
        return self._fallback.render(lines, out_path, config, workdir, today)
