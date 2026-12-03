"""Table des nouveautés visibles (accueil v2, section 7 du cahier) : une entrée par version qui change quelque chose
que l'utilisateur voit. Une version qui n'a que des corrections n'a PAS d'entrée.

Pur : aucun accès disque ni réseau. Les versions d'app et de serveur partagent la même numérotation 1.N.
"""
from __future__ import annotations

from . import version as version_file

RELEASE = version_file.VERSION   # 1.66 : numéro unique (clovis/VERSION) ; `whatsnew_seen` vaut RELEASE quand tout a été lu
PREVIOUS = "1.60"   # version installée avant ce lot : `whatsnew_seen` d'un utilisateur déjà installé (écrit une fois)
MAX_LINES = 3       # lignes au plus par version

ENTRIES = (
    ("1.61", (
        "Je vous présente mes fonctions au moment où vous en avez besoin.",
        "Tout ce que je sais faire est dans les Réglages, « Ce que je sais faire ».",
        "Quand il me manquait l'accès aux contacts, aux appels ou aux SMS et que vous venez de l'accorder, je reprends "
        "votre demande.",
    )),
)


def parse(version: object) -> tuple[int, int] | None:
    """« 1.10 » -> (1, 10), « 2.0 » -> (2, 0) ; tout ce qui n'a pas la forme M.N (M >= 1, N 1 à 3 chiffres) -> None."""
    if not isinstance(version, str):
        return None
    head, dot, tail = version.partition(".")
    if (not dot or not head.isascii() or not head.isdigit() or not 1 <= len(head) <= 2 or int(head) < 1
            or not tail.isascii() or not tail.isdigit() or not 1 <= len(tail) <= 3):
        return None
    return int(head), int(tail)


def valid(version: object) -> bool:
    """Forme permise de `whatsnew_seen` : M.N (M >= 1, N de 1 à 3 chiffres)."""
    return parse(version) is not None


def due(seen: object) -> list[dict]:
    """Entrées de version plus grande que `seen`, les plus récentes d'abord. `seen` invalide : toutes."""
    floor = parse(seen) or (0, 0)
    rows = [{"version": version, "lines": list(lines)} for version, lines in ENTRIES
            if (parse(version) or (0, 0)) > floor]
    return sorted(rows, key=lambda row: parse(row["version"]) or (0, 0), reverse=True)


def view(seen: object) -> dict:
    """Charge utile `whatsnew` de GET /api/intro."""
    return {"release": RELEASE, "seen": seen if valid(seen) else "", "entries": due(seen)}
