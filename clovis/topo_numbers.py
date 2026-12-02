"""Topo autonome (version A) : heures, degrés, pourcentages et durées d'une réplique, comparés aux faits (relecture 04, constat 5).

Un « sac de nombres » laissait passer « à 14 h 30 » (14 et 30 existent ailleurs) ou « 12 degrés » (12 vient de la date). Ici les
expressions qui portent une UNITÉ sont lues d'abord, en JETONS, et comparées aux seules valeurs qui leur correspondent :
- heure (« 14 h 30 », « 14h30 », « 14:30 », « 14 heures 30 », « quatorze heures trente », « neuf heures et demie », « midi ») :
  minutes depuis minuit, comparées aux débuts et fins de l'agenda (ou à une durée calculée : « 1 h 30 » = 90 minutes) ;
- degrés (« 12 degrés », « 12 °C ») : `tmin` ou `tmax` d'un jour de la météo (signe ignoré) ;
- pourcentage (« 40 % », « quarante pour cent ») : `pluie_pct` ;
- durée (« 40 minutes ») : les écarts calculés par le code.
Les expressions lues sont RETIRÉES du texte avant le contrôle des autres nombres. Pas de journal : des fonctions pures.
"""
from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass

from . import topo_extract as ex

HOUR_MARKS = frozenset({"h", "heure", "heures", "uur"})
_VOCAB = frozenset(ex._UNITS) | frozenset(ex._TENS) | {"un", "une", "et"}
_DIGIT = re.compile(r"\d{1,3}")


@dataclass(frozen=True)
class Bound:
    """Valeurs permises par les faits. `hours` et `spans` en minutes ; `temps` en degrés (valeur absolue) ; `pcts` en %."""
    hours: frozenset[int] = frozenset()
    spans: frozenset[int] = frozenset()
    temps: frozenset[int] = frozenset()
    pcts: frozenset[int] = frozenset()


def minutes_of(hhmm: str) -> int | None:
    found = re.fullmatch(r"(\d\d):(\d\d)", hhmm)
    return int(found.group(1)) * 60 + int(found.group(2)) if found else None


def _tokens(text: str) -> list[str]:
    plain = "".join(c for c in unicodedata.normalize("NFD", text.lower()) if unicodedata.category(c) != "Mn")
    plain = re.sub(r"(\d{1,2}):(\d{2})", r"\1 h \2", plain)
    plain = plain.replace("°", " degres ").replace("%", " pourcent ")
    plain = re.sub(r"(?<=\d)(?=[a-z])|(?<=[a-z])(?=\d)", " ", plain)
    plain = re.sub(r"\bpour\s+cent\b", "pourcent", plain)
    return re.sub(r"[^a-z0-9]+", " ", plain).split()


def _digitize(tokens: list[str]) -> list[str]:
    """Remplace les nombres écrits en lettres par leurs chiffres (« quatorze heures trente » -> 14 heures 30)."""
    out: list[str] = []
    i = 0
    while i < len(tokens):
        word = tokens[i]
        if word in _VOCAB and word != "et":
            for size in range(min(5, len(tokens) - i), 0, -1):
                chunk = tokens[i:i + size]
                if chunk[-1] == "et" or not all(c in _VOCAB for c in chunk):
                    continue
                found = ex.number_words(chunk)
                if len(found) == 1:
                    out.append(str(next(iter(found))))
                    i += size
                    break
            else:
                nxt = tokens[i + 1] if i + 1 < len(tokens) else ""
                out.append("1" if word in ("un", "une") and nxt in ("heure", "heures") else word)
                i += 1
        else:
            out.append(word)
            i += 1
    return out


def _clock(tokens: list[str], i: int) -> tuple[int, int] | None:
    """Heure lue à partir de `tokens[i]` (un nombre suivi de h / heure(s) / uur) : (minutes depuis minuit, jetons consommés)."""
    hour = int(tokens[i])
    if hour > 24 or i + 1 >= len(tokens) or tokens[i + 1] not in HOUR_MARKS:
        return None
    used, minute = 2, 0
    rest = tokens[i + 2:i + 5]
    if rest[:1] and rest[0].isdigit() and int(rest[0]) <= 59 and len(rest[0]) <= 2:
        used, minute = 3, int(rest[0])
    elif rest[:2] in (["et", "demie"], ["et", "demi"]):
        used, minute = 4, 30
    elif rest[:2] == ["et", "quart"]:
        used, minute = 4, 15
    elif rest[:3] == ["moins", "le", "quart"]:
        used, hour, minute = 5, hour - 1, 45
    return hour * 60 + minute, used


def consume(text: str, bound: Bound) -> tuple[bool, str]:
    """(valide, texte restant). Valide = chaque heure, degré, pourcentage et durée lus correspond aux faits. Le texte restant
    n'a plus ces expressions : le reste des nombres se contrôle ensuite comme avant."""
    tokens = _digitize(_tokens(text))
    kept: list[str] = []
    i = 0
    while i < len(tokens):
        word = tokens[i]
        if word in ("midi", "minuit"):
            if (720 if word == "midi" else 0) not in bound.hours:
                return False, ""
            i += 1
            continue
        if word.isdigit() and _DIGIT.fullmatch(word):
            value, nxt = int(word), tokens[i + 1] if i + 1 < len(tokens) else ""
            clock = _clock(tokens, i)
            if clock is not None:
                if clock[0] not in bound.hours and clock[0] not in bound.spans:
                    return False, ""
                i += clock[1]
                continue
            unit = (bound.temps if nxt in ("degres", "degre") else bound.pcts if nxt in ("pourcent", "procent") else
                    bound.spans if nxt in ("minute", "minutes", "min") else None)
            if unit is not None:
                if value not in unit:
                    return False, ""
                i += 2
                continue
        kept.append(word)
        i += 1
    return True, " ".join(kept)
