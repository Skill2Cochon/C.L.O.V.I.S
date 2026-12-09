"""Topo autonome : interface unique des moteurs de voix (§ 19.3).

Un moteur transforme des répliques en UN fichier audio. Aucun réseau ici : seulement les types communs, le code d'erreur
court (jamais un texte libre, jamais une clé) et le choix du premier moteur prêt. NotebookLM s'ajoutera en tête de ORDER.
"""
from __future__ import annotations

from dataclasses import dataclass
from datetime import date
from pathlib import Path
from typing import Protocol

CODES = ("pas_de_cle", "cle_refusee", "quota", "plafond", "reseau", "refus", "format", "taille", "vide", "interne")


@dataclass(frozen=True)
class Line:
    """Une réplique : `qui` vaut "A" ou "B", `ton` est l'un des tons fermés (inconnu = neutre)."""
    qui: str
    texte: str
    ton: str = "neutre"


@dataclass(frozen=True)
class Estimate:
    seconds: float
    dollars: float


@dataclass(frozen=True)
class AudioResult:
    path: Path
    kind: str        # "mp3" | "wav"
    seconds: int
    octets: int
    jetons: int
    dollars: float
    blocs: int
    chunks: tuple[tuple[int, float], ...] = ()   # 2.12 : (nb répliques, durée réelle s) par bloc audio pour ancrer les cartes


class EngineError(Exception):
    """Échec d'un moteur. Le message EST le code : rien d'autre ne doit y passer."""

    def __init__(self, code: str) -> None:
        code = code if code in CODES else "interne"
        super().__init__(code)
        self.code = code


class Engine(Protocol):
    name: str

    def ready(self, config: dict) -> str:
        """"" si le moteur peut partir, sinon un code (ex. pas_de_cle)."""

    def estimate(self, lines: tuple[Line, ...], today: date) -> Estimate: ...

    def render(self, lines: tuple[Line, ...], out_path: Path, config: dict, workdir: Path, today: date) -> AudioResult: ...


# Noms des moteurs, du plus voulu au pis-aller. NotebookLM viendra en tête.
ORDER: tuple[str, ...] = ("gemini",)


def default_engines(directory: Path | None = None) -> list[Engine]:
    """Les moteurs réels dans l'ordre de ORDER. Import paresseux : ce module reste léger."""
    engines: list[Engine] = []
    for name in ORDER:
        if name == "gemini":
            from . import topo_gemini
            engines.append(topo_gemini.default_engine(directory))
    return engines


def choose(config: dict, engines: list[Engine] | None = None, directory: Path | None = None) -> Engine | None:
    """Premier moteur prêt (ready == ""), ou None. `directory` : dossier des plafonds de coût (sinon en mémoire)."""
    for engine in (default_engines(directory) if engines is None else engines):
        if engine.ready(config) == "":
            return engine
    return None
