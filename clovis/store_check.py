"""1.44, R4 à R7 : contrôles PURS autour des écritures (relecture après écriture, rappel en double, note redite).

Aucune entrée-sortie : les magasins (`notes.py`, `reminders.py`) relisent le fichier et passent ici ce qu'ils ont lu.
"""
from __future__ import annotations

from . import policy

WAITING_STATE = "attente"
DUPLICATE_WINDOW_S = 300.0       # R6 : créé il y a 5 min au plus ET échéance à 5 min au plus de la nouvelle


def _norm(text: object) -> str:
    return " ".join(policy.normalize_words(str(text or "")))


def note_readback_ok(data: dict | None, expected: dict | None, entry_id: object) -> bool:
    """R4 : vrai si le fichier relu est lisible et contient l'entrée attendue (même id, nom, texte, éléments) ; pour un
    effacement (`expected` None), s'il n'a plus l'id."""
    entries = data.get("entries") if isinstance(data, dict) else None
    if not isinstance(entries, list):
        return False
    found = next((e for e in entries if isinstance(e, dict) and e.get("id") == entry_id), None)
    if expected is None:
        return found is None
    if found is None:
        return False
    return all(found.get(k) == expected.get(k) for k in ("id", "name", "text")) and (
        (found.get("items") or []) == (expected.get("items") or []))


def reminder_readback_ok(rows: list[dict] | None, created: dict) -> bool:
    """R5 : vrai si le rappel créé est relu avec le même id, la même échéance, le même texte, à l'état « attente »."""
    if not isinstance(rows, list):
        return False
    found = next((r for r in rows if isinstance(r, dict) and r.get("id") == created.get("id")), None)
    return (found is not None and found.get("due") == created.get("due") and found.get("text") == created.get("text")
            and found.get("state") == WAITING_STATE)


def _close(row: dict, due: float, text: str, now: float) -> bool:
    try:
        return (row.get("state") == WAITING_STATE and _norm(row.get("text")) == text
                and now - float(row["created"]) <= DUPLICATE_WINDOW_S
                and abs(float(row["due"]) - due) <= DUPLICATE_WINDOW_S)
    except (KeyError, TypeError, ValueError):
        return False


def same_pending(rows: list[dict], due: float, text: str, now: float) -> dict | None:
    """R6 : la rangée en attente de même texte normalisé, créée il y a 5 min au plus ET d'échéance à 5 min
    au plus de `due` ; sinon None. « prêt » (échéance passée), « dit » et « périmé » ne comptent pas."""
    wanted = _norm(text)
    return next((r for r in rows if isinstance(r, dict) and _close(r, due, wanted, now)), None)


def _lines(text: object) -> list[str]:
    return [line for line in (_norm(part) for part in str(text or "").splitlines()) if line]


def already_written(current: object, addition: object) -> bool:
    """R7 : vrai si les dernières lignes de la note sont déjà l'ajout (après normalisation) ; une ligne ancienne ne compte
    pas."""
    added = _lines(addition)
    tail = _lines(current)[-len(added):] if added else []
    return bool(added) and tail == added
