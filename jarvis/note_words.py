"""Comparaison assouplie d'un texte de note avec la demande dite (chiffres et mots, formes d'un verbe, mots de cadrage).

Module PUR : aucune entrée-sortie. Il ne remplace pas `notes.words_from` : `notes` essaie d'abord la règle stricte,
puis celle-ci, et seulement pour écrire un texte (`write_note`, `add_item`). Effacer, retirer, cocher restent stricts.
"""
from __future__ import annotations

FRAME_WORDS = frozenset({"rappel", "rappels", "note", "penser", "faire"})   # mots de cadrage tolérés (2 au plus)
FRAME_MAX = 2
ROOT_MIN = 5                                  # lettres communes au début de deux formes d'un même mot
HOUR_WORDS = frozenset({"heure", "heures", "h"})
MINUTE_WORDS = frozenset({"min", "mins", "minute", "minutes"})
UNITS = {"zero": 0, "un": 1, "une": 1, "deux": 2, "trois": 3, "quatre": 4, "cinq": 5, "six": 6, "sept": 7, "huit": 8,
         "neuf": 9, "dix": 10, "onze": 11, "douze": 12, "treize": 13, "quatorze": 14, "quinze": 15, "seize": 16}
TENS = {"vingt": 20, "trente": 30, "quarante": 40, "cinquante": 50, "soixante": 60}
_AFTER_TEN = ("sept", "huit", "neuf")         # dix-sept, dix-huit, dix-neuf


def _under_twenty(ws: list[str], i: int) -> tuple[int, int] | None:
    """(valeur de 1 à 19, indice suivant) du nombre écrit en i, sinon None."""
    if i >= len(ws) or ws[i] not in UNITS or ws[i] == "zero":
        return None
    value = UNITS[ws[i]]
    if value == 10 and i + 1 < len(ws) and ws[i + 1] in _AFTER_TEN:
        return 10 + UNITS[ws[i + 1]], i + 2
    return value, i + 1


def _parse_number(ws: list[str], i: int) -> tuple[int, int] | None:
    word = ws[i]
    following = ws[i + 1] if i + 1 < len(ws) else ""
    if word == "quatre" and following in ("vingt", "vingts"):
        extra = _under_twenty(ws, i + 2)
        return (80 + extra[0], extra[1]) if extra else (80, i + 2)
    if word in TENS:
        total = TENS[word]
        if following == "et" and i + 2 < len(ws) and ws[i + 2] in ("un", "une", "onze"):
            return total + UNITS[ws[i + 2]], i + 3
        extra = _under_twenty(ws, i + 1)
        if extra and (extra[0] < 10 or total == 60):
            return total + extra[0], extra[1]
        return total, i + 1
    if word == "zero":
        return 0, i + 1
    found = _under_twenty(ws, i)
    if found is None:
        return None
    if word in ("un", "une") and following not in HOUR_WORDS:
        return None   # « un », « une » restent des mots de liaison, sauf devant « heure »
    return found


def _numbers(ws: list[str]) -> list[str]:
    out, i = [], 0
    while i < len(ws):
        parsed = _parse_number(ws, i)
        if parsed is None:
            out.append(ws[i])
            i += 1
        else:
            out.append(str(parsed[0]))
            i = parsed[1]
    return out


def canon(ws: list[str]) -> list[str]:
    """Forme commune : nombres en chiffres, « heures » et « h » retirés après un nombre, « et quart » = 15, « et demie »
    = 30, minutes ramenées à « min » (« seize heures quarante-cinq » et « 16h45 » donnent 16, 45)."""
    numbered = _numbers(ws)
    out, i = [], 0
    while i < len(numbered):
        word = numbered[i]
        if word in HOUR_WORDS and out and out[-1].isdigit():
            tail = numbered[i + 1:i + 3]
            if tail == ["et", "quart"]:
                out.append("15")
                i += 3
            elif tail in (["et", "demie"], ["et", "demi"]):
                out.append("30")
                i += 3
            else:
                i += 1
            continue
        out.append("min" if word in MINUTE_WORDS else word)
        i += 1
    return out


def same_root(a: str, b: str) -> bool:
    """Deux formes d'un même mot : lettres seulement, début commun d'au moins ROOT_MIN et de la longueur du plus court
    moins 2 (« appeler » et « appelle », « rappel » et « rappelle »)."""
    if not (a.isalpha() and b.isalpha()):
        return False
    common = 0
    for x, y in zip(a, b):
        if x != y:
            break
        common += 1
    return common >= ROOT_MIN and common >= min(len(a), len(b)) - 2


def match_words(text_words: list[str], request_words: list[str],
                link: frozenset[str]) -> tuple[list[str], int, int]:
    """(texte où chaque forme voisine est remplacée par le mot de la demande, mots absents de la demande, mots de
    cadrage). `text_words` et `request_words` sont déjà ramenés à la forme commune."""
    asked = set(request_words)
    substituted, absent, frame = [], 0, 0
    for word in text_words:
        if word in link or word in asked:
            substituted.append(word)
            continue
        root = next((a for a in request_words if same_root(word, a)), None)
        if root is not None:
            substituted.append(root)
        elif word in FRAME_WORDS:
            frame += 1
            substituted.append(word)
        else:
            absent += 1
            substituted.append(word)
    return substituted, absent, frame


def off_request(absent: int, frame: int) -> int:
    """Nombre de mots refusés : les absents, plus les mots de cadrage au-delà de FRAME_MAX."""
    return absent + max(0, frame - FRAME_MAX)
