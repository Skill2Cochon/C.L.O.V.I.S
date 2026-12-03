"""1.52 : phrases courtes de musique, de volume et de lampe reconnues SANS modèle (contrat § 6).

Module pur. Phrase ENTIÈRE, mots normalisés comme `agent_pending` (minuscules, sans accents, ponctuation ôtée), après un
mot d'appel éventuel (« hey », « jarvis », le nom choisi). Jamais `startswith` : « suivant le menu du jour » va au modèle.
Jamais « lampe » ni « lecture » seuls (ambigus), jamais « stop », « arrête », « annule » : ils coupent la demande en cours
(règle de la 1.16).
"""
from __future__ import annotations

from . import policy

PHRASES: dict[str, tuple[tuple[str, ...], ...]] = {
    "pause": (("pause",), ("mets", "en", "pause"), ("coupe", "la", "musique"),
              ("pause", "music"), ("pause", "the", "music")),
    "play": (("reprends",), ("remets", "la", "musique"),
             ("resume",), ("resume", "music"), ("resume", "the", "music"), ("play", "music"), ("play", "the", "music")),
    "next": (("suivant",), ("chanson", "suivante"), ("passe",),
             ("next",), ("next", "song"), ("next", "track"), ("skip",), ("skip", "song"), ("skip", "track")),
    "previous": (("precedent",), ("chanson", "precedente"),
                 ("previous",), ("previous", "song"), ("previous", "track")),
    "volume_up": (("monte", "le", "son"), ("plus", "fort"),
                  ("volume", "up"), ("turn", "up", "the", "volume"), ("louder",)),
    "volume_down": (("baisse", "le", "son"), ("moins", "fort"),
                    ("volume", "down"), ("turn", "down", "the", "volume"), ("quieter",), ("softer",)),
    "torch_on": (("allume", "la", "lampe"),
                 ("flashlight", "on"), ("turn", "on", "the", "flashlight"), ("turn", "on", "flashlight"),
                 ("torch", "on"), ("turn", "on", "the", "torch")),
    "torch_off": (("eteins", "la", "lampe"),
                  ("flashlight", "off"), ("turn", "off", "the", "flashlight"), ("turn", "off", "flashlight"),
                  ("torch", "off"), ("turn", "off", "the", "torch")),
}
LAMP_ACTIONS = frozenset({"torch_on", "torch_off"})
MUSIC_ACTIONS = frozenset(PHRASES) - LAMP_ACTIONS
PAUSED_OK = frozenset({"play", "previous"})   # permis quand la session est en pause ; les autres veulent « playing »
_LEAD = frozenset({"hey", "jarvis"})
_BY_WORDS = {words: action for action, group in PHRASES.items() for words in group}


def phrase(text: object, name: object = "") -> str | None:
    """L'action de la phrase entière (`pause`, `play`, `next`, `previous`, `volume_up`, `volume_down`, `torch_on`,
    `torch_off`), ou None : le modèle décide."""
    words = policy.normalize_words(text) if isinstance(text, str) else []
    lead = _LEAD | frozenset(policy.normalize_words(name)) if isinstance(name, str) else _LEAD
    while words and words[0] in lead:
        words = words[1:]
    return _BY_WORDS.get(tuple(words))
