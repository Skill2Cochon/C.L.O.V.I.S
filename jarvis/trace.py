"""Trace légère des durées d'un tour (1.28), toujours active : une ligne INFO par tour sur le logger `jarvis.trace`.

Lot L3 (I11) : la ligne finit par le détail de chaque geste (geste, attente fixe, relecture, lecture avant).
La ligne ne porte que des nombres, l'id du tour et des noms d'outils connus : jamais de texte de demande, de réponse,
d'argument ni de résultat. Mesures par `time.perf_counter`.
"""
from __future__ import annotations

import logging
import re
import time
from dataclasses import dataclass, replace

log = logging.getLogger("jarvis.trace")
UNKNOWN_TOOL = "autre"

_TOOL_NAME = re.compile(r"[a-z0-9_]{1,40}")
_TURN_ID = re.compile(r"[0-9A-Za-z_-]{1,40}")


def _ms(value: int) -> int:
    return max(0, int(value))


@dataclass(frozen=True)
class GestureParts:
    """Lot L3 (I11) : parts d'un geste, en ms : lecture d'écran avant le geste, attente fixe, relecture après."""

    read_before: int = 0
    wait: int = 0
    reread: int = 0

    def with_read(self, ms: int, after: bool = False) -> "GestureParts":
        if after:
            return replace(self, reread=self.reread + _ms(ms))
        return replace(self, read_before=self.read_before + _ms(ms))

    def with_wait(self, ms: int) -> "GestureParts":
        return replace(self, wait=self.wait + _ms(ms))

    def total(self) -> int:
        return self.read_before + self.wait + self.reread


@dataclass(frozen=True)
class TurnTrace:
    """Durées d'un tour, immuable : chaque ajout rend une nouvelle trace."""

    models: tuple[tuple[int, bool], ...] = ()   # (ms, échec)
    tools: tuple[tuple[str, int], ...] = ()     # (nom sûr, ms hors attente de carte)
    cards: tuple[int, ...] = ()                 # attentes de carte, ms
    # Lot L3 : (nom sûr, geste, attente, relecture, lecture avant), ms ; un par entrée de `tools`, même ordre.
    steps: tuple[tuple[str, int, int, int, int], ...] = ()

    def with_model(self, ms: int, failed: bool = False) -> "TurnTrace":
        return replace(self, models=(*self.models, (_ms(ms), bool(failed))))

    def with_tool(self, name: object, ms: int, known: frozenset[str],
                  parts: GestureParts | None = None) -> "TurnTrace":
        """`ms` : durée de l'appel hors cartes ; le geste lui-même = `ms` moins lectures et attente (jamais négatif)."""
        safe, total, split = _safe_tool(name, known), _ms(ms), parts or GestureParts()
        step = (safe, max(0, total - split.total()), split.wait, split.reread, split.read_before)
        return replace(self, tools=(*self.tools, (safe, total)), steps=(*self.steps, step))

    def with_card(self, ms: int) -> "TurnTrace":
        return replace(self, cards=(*self.cards, _ms(ms)))

    def card_total(self) -> int:
        return sum(self.cards)

    def line(self, turn_id: object, total_ms: int) -> str:
        models = ", ".join("%d échec" % ms if failed else "%d" % ms for ms, failed in self.models)
        tools = ", ".join("%s %d" % (name, ms) for name, ms in self.tools)
        cards = ", ".join("%d" % ms for ms in self.cards)
        steps = ", ".join("%s geste %d attente %d relecture %d lecture %d" % step for step in self.steps)
        # La ligne 1.28 reste identique jusqu'au total ; le détail par geste (lot L3) vient après.
        head = "tour %s : modèle %d [%s] ms ; gestes %d [%s] ms ; cartes %d [%s] ms ; total %d ms" % (
            safe_turn_id(turn_id), len(self.models), models, len(self.tools), tools, len(self.cards), cards,
            _ms(total_ms))
        return "%s ; détail %d [%s] ms" % (head, len(self.steps), steps)


def _safe_tool(name: object, known: frozenset[str]) -> str:
    """Nom gardé seulement s'il est connu et conforme ; sinon `autre` (jamais un texte venu du modèle)."""
    if isinstance(name, str) and name in known and _TOOL_NAME.fullmatch(name):
        return name
    return UNKNOWN_TOOL


def ms_since(started: float) -> int:
    """Millisecondes écoulées depuis `started` (valeur de `time.perf_counter`), jamais négatives."""
    return max(0, round((time.perf_counter() - started) * 1000))


def safe_turn_id(value: object) -> str:
    """Id de tour sûr pour le journal ; `?` s'il n'est pas une courte chaîne de lettres, chiffres, `_` ou `-`."""
    if isinstance(value, str) and _TURN_ID.fullmatch(value):
        return value
    return "?"


def gesture_ms(elapsed_ms: int, cards_before: int, cards_after: int) -> int:
    """Durée d'un geste sans l'attente des cartes ouvertes pendant ce geste."""
    return max(0, elapsed_ms - (cards_after - cards_before))


def tool_names(tools: list[dict]) -> frozenset[str]:
    """Noms des outils offerts au modèle ; une forme inattendue est ignorée sans planter."""
    names: set[str] = set()
    for tool in tools if isinstance(tools, (list, tuple)) else ():
        function = tool.get("function") if isinstance(tool, dict) else None
        name = function.get("name") if isinstance(function, dict) else None
        if isinstance(name, str):
            names.add(name)
    return frozenset(names)
