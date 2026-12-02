"""1.44, R1 : bilan des écritures d'un tour (notes ET rappels), dans l'ordre des appels du modèle.

Aujourd'hui un seul résultat par tour (le dernier gagne) : un refus suivi d'une réussite donne un faux « c'est noté », une
réussite suivie d'un refus donne un faux « je n'ai rien noté ». Le bilan garde tous les essais et dit s'il reste un échec
que rien n'a réparé. Règles PURES. Les mots d'un essai (`words`) ne vivent qu'en mémoire vive : jamais dans un journal ni
une trace (`log_line` n'écrit que des nombres et des classes).
"""
from __future__ import annotations

from typing import NamedTuple

REMIND = "remind"
OK = "ok"
# Le modèle s'est corrigé : une réussite plus tardive de la même famille, sur le même texte, répare l'échec.
_SELF_CORRECTED = frozenset({"nom_hors_demande", "type", "vide"})
# Un texte plus court ne répare jamais ces refus (« le code » après « le code 4821 ») : seul un texte qui contient celui refusé.
_STRICT = frozenset({"secret", "trop_long"})
_DUPLICATE = "deja"


class Attempt(NamedTuple):
    """Un appel d'écriture : `reason` vaut "ok" ou la raison du refus ; `key` : nom normalisé ("" pour un rappel)."""
    action: str
    key: str
    reason: str
    words: tuple[str, ...] = ()


class Tally(NamedTuple):
    """`ok` : écritures réussies ; `open_fail` : dernière raison non réparée ("" si aucune) ; `ok_remind` : parmi les
    réussites, celles des rappels ; `open_remind` : l'échec ouvert est celui d'un rappel."""
    ok: int
    open_fail: str
    ok_remind: int = 0
    open_remind: bool = False


def _family(attempt: Attempt) -> bool:
    return attempt.action == REMIND


def _reworded(failed: Attempt, good: Attempt) -> bool:
    """Reformulation : mêmes mots, ou les mots de l'un contiennent ceux de l'autre (jamais avec une liste vide)."""
    wanted, written = set(failed.words), set(good.words)
    return bool(wanted and written and (wanted <= written or written <= wanted))


def _repaired(index: int, attempts: tuple[Attempt, ...]) -> bool:
    failed = attempts[index]
    same_family = [(i, a) for i, a in enumerate(attempts) if a.reason == OK and _family(a) == _family(failed)]
    if failed.reason in _SELF_CORRECTED:
        later = [a for i, a in same_family if i > index]
        if failed.reason == "vide":   # texte ou nom manquant : la même action refaite suffit
            return any(a.action == failed.action or _reworded(failed, a) for a in later)
        return any(_reworded(failed, a) for a in later)
    if failed.reason == _DUPLICATE:
        return any(a.action == failed.action and a.key == failed.key and a.words == failed.words
                   for _, a in same_family)
    if failed.reason in _STRICT:
        wanted = set(failed.words)
        return any(a.action == failed.action and wanted and wanted <= set(a.words) for _, a in same_family)
    return any(a.action == failed.action and _reworded(failed, a) for _, a in same_family)


def tally(attempts: tuple[Attempt, ...] | list[Attempt]) -> Tally:
    """Bilan d'un tour : réussites comptées, dernier échec non réparé."""
    items = tuple(attempts)
    successes = [a for a in items if a.reason == OK]
    open_index = [i for i, a in enumerate(items) if a.reason != OK and not _repaired(i, items)]
    last = items[open_index[-1]] if open_index else None
    return Tally(len(successes), last.reason if last else "", sum(_family(a) for a in successes),
                 bool(last and _family(last)))


def record(agent: object, attempt: Attempt) -> None:
    """Ajoute un essai au tour de l'agent : `agent._note_results = (échange, essais)`, remis à zéro à chaque échange.
    Ne journalise rien."""
    exchange = getattr(agent, "_exchange", None)
    kept = attempts(agent)
    agent._note_results = (exchange, (*kept, attempt))


def attempts(agent: object) -> tuple[Attempt, ...]:
    """Essais du tour en cours ; vide si rien n'a été écrit ou si le dernier relevé date d'un autre échange."""
    stored = getattr(agent, "_note_results", None)
    if not stored or stored[0] != getattr(agent, "_exchange", None):
        return ()
    return stored[1]


def log_line(exchange: object, result: Tally, replaced: bool) -> str:
    """Ligne de `server.log` d'un tour : nombres et classes seulement, jamais un mot de l'utilisateur."""
    return "notes : bilan tour %s : réussites %d, échec ouvert %s, réponse remplacée %s" % (
        exchange, result.ok, result.open_fail or "aucun", "oui" if replaced else "non")
