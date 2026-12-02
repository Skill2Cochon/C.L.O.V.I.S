"""1.69 : lignes « Jarvis a agi de lui-même » dans le fil de la page.

Le fil = le bus d'événements du serveur. Une ligne est un événement `reply` silencieux (`quiet` : écrit dans le fil,
jamais lu ni suivi d'une écoute) marqué `own` (style gris de la page). Module pur : aucun accès disque ni réseau.
La source `copilot_question` est la question du copilote dite par l'app (qui n'a pas d'autre chemin vers le fil) ;
`listen_auto` est la phrase d'un minuteur ou d'une alarme que l'app vient de lancer (le serveur ne sait pas si le
lancement a réussi : il n'écrit rien pour eux)."""
from __future__ import annotations

from typing import Callable

SOURCES = ("copilot_question", "listen_auto")
MAX_CHARS = 200


def payload(text: str) -> dict:
    """Corps de l'événement `reply` d'une ligne propre : silencieuse, sans attente de réponse, sans `idle`."""
    return {"text": text, "expects_answer": False, "quiet": True, "own": True}


def check(body: dict) -> tuple[str, str] | str:
    """(texte, source) si le corps est valide, sinon le message d'erreur (400)."""
    source = body.get("source")
    if source not in SOURCES:
        return "source inconnue"
    text = body.get("text")
    if not isinstance(text, str) or not text.strip():
        return "texte absent"
    if "\n" in text or "\r" in text:
        return "texte sur plusieurs lignes"
    if len(text) > MAX_CHARS:
        return "texte trop long"
    return text, source


def emit(emit_fn: Callable[[str, dict], None], text: str) -> None:
    emit_fn("reply", payload(text))
