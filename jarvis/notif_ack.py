"""1.48 L2 : l'accusé de réception d'une notification `important`. Fonction pure, phrase ENTIÈRE.

Accepté : « merci », « j'ai compris », « ok Jarvis », « bien reçu », « c'est noté » ; accents, casse et ponctuation
ignorés ; le nom choisi est toléré en tête ou en fin. « ok » seul n'est pas un accusé ; une négation non plus.
"""
from __future__ import annotations

import re
import unicodedata

PHRASES = frozenset({"merci", "j ai compris", "ok jarvis", "bien recu", "c est note"})
OK_PHRASE = "ok jarvis"
NEGATIONS = frozenset({"pas", "non", "jamais", "ne", "n", "rien", "aucun", "aucune", "plus"})
_NON_WORD = re.compile(r"[^a-z0-9]+")


def _plain(text: str) -> str:
    decomposed = unicodedata.normalize("NFKD", str(text or "").lower().replace("’", "'"))
    stripped = "".join(c for c in decomposed if unicodedata.category(c) != "Mn")
    return " ".join(_NON_WORD.sub(" ", stripped).split())


def _without_name(words: list[str], name: str) -> list[str]:
    if words and words[0] == name:
        return words[1:]
    if words and words[-1] == name:
        return words[:-1]
    return words


def is_ack(text: str, name: str = "Jarvis") -> bool:
    plain, wanted = _plain(text), _plain(name) or "jarvis"
    words = plain.split()
    if not words or NEGATIONS.intersection(words):
        return False
    if plain == "ok " + wanted or plain == wanted + " ok":
        return True
    stripped = " ".join(_without_name(words, wanted))
    if stripped in ("", "ok"):   # le nom seul ou « ok » seul n'accuse rien
        return False
    return stripped in PHRASES - {OK_PHRASE}


CANCEL_PHRASES = frozenset({"annule", "annule ca"})


def is_cancel_order(text: str, name: str = "Jarvis") -> bool:
    """« annule », « annule ça », « <nom> annule » (phrase ENTIÈRE) : l'annulation d'une action d'office. « annule tout »
    n'en est pas un (c'est l'arrêt de la file, traité ailleurs)."""
    wanted = _plain(name) or "jarvis"
    words = _without_name(_plain(text).split(), wanted)
    return " ".join(words) in CANCEL_PHRASES
