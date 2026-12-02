"""Topo autonome (version A) : phrases dictées du topo, ville de la météo et liste d'exclusion des mails. Module pur.

Grammaire hors de `topo_rules.py` (qui reste un module de règles pures). Rien n'est lu ni écrit ici : `parse_*` lisent une
phrase, `apply_phrase` rend de nouvelles préférences (données gelées). Les préférences vivent dans l'état du topo, jamais dans
les Réglages ni dans la mémoire. En version A, aucune voix ne branche ce module : la ville vient de la route de test.
"""
from __future__ import annotations

import re
from dataclasses import dataclass, replace

from . import policy, topo_weather

EXCLUDE_MAX = 20
TERM_MIN, TERM_MAX = 3, 40
_CITY_PHRASES = (
    re.compile(r"\bma ville (?:pour|du|de) (?:le |l')?topo\s*(?:,|:|c'est|c’est|est)?\s*(?:c'est |c’est |est )?(?P<v>.+)$", re.I),
    re.compile(r"\b(?:pour le topo|dans le topo),?\s*ma ville\s*(?:,|:|c'est|c’est|est)?\s*(?:c'est |c’est |est )?(?P<v>.+)$", re.I),
    re.compile(r"\bville du topo\s*(?:,|:|c'est|c’est|est)\s*(?:c'est |c’est |est )?(?P<v>.+)$", re.I),
)
_ADD = re.compile(r"\b(?:exclus|exclue|exclure|n'?(?:inclus|inclue|inclut) pas|ne lis pas|ne lis jamais|ne dis pas|ne dis jamais)"
                  r"\s+(?:du topo\s+)?(?:les mails? (?:de |d')?|les messages? (?:de |d')?|les sujets? |le mot |l'expediteur |le domaine )?"
                  r"(?P<t>.+?)(?:\s+(?:dans|du|pour) (?:le )?topo)?\s*$", re.I)
_REMOVE = re.compile(r"\b(?:remets?|reprends?|inclus|reinclus|ne plus exclure)\s+(?:les mails? (?:de |d')?)?(?P<t>.+?)"
                     r"(?:\s+(?:dans|du|pour) (?:le )?topo)?\s*$", re.I)
_CLEAR = re.compile(r"\b(?:vide|efface|oublie|supprime)\s+(?:la |toute la )?liste d'?exclusions?(?: du topo)?", re.I)


@dataclass(frozen=True)
class Prefs:
    city: str = ""
    excluded: tuple[str, ...] = ()


def _plain(text: str) -> str:
    return text.replace("’", "'")


def parse_city(text: object) -> str:
    """« ma ville pour le topo, c'est Liège » -> « Liège » ; « » si la phrase ne le dit pas ou si la ville n'est pas propre."""
    phrase = _plain(" ".join(str(text or "").split())).rstrip(" .!?")
    for rule in _CITY_PHRASES:
        found = rule.search(phrase)
        if found:
            return topo_weather.valid_city(found.group("v"))
    return ""


def valid_term(text: object) -> str:
    """Terme d'exclusion propre (3 à 40 caractères, sans nombre de 5 chiffres ou plus) ou « ». Une adresse mail ou un domaine est
    permis : on exclut un expéditeur ou un domaine aussi bien qu'un mot."""
    value = " ".join(str(text or "").split()).strip(" .,;:!?\"'«»")
    if not TERM_MIN <= len(value) <= TERM_MAX or re.search(r"\d{5,}", value):
        return ""
    return value if policy.normalize_words(value) else ""


def parse_exclusion(text: object) -> tuple[str, str] | None:
    """(« add » | « remove » | « clear », terme) ou None. Le terme est un expéditeur, un domaine ou un mot."""
    phrase = _plain(" ".join(str(text or "").split())).rstrip(" .!?")
    if "topo" not in phrase.lower():
        return None   # sans « topo » dans la phrase, aucune liste n'est touchée (« vide la liste d'exclusion » d'ailleurs non plus)
    if _CLEAR.search(phrase):
        return "clear", ""
    for kind, rule in (("add", _ADD), ("remove", _REMOVE)):   # « n'inclus pas … » est une exclusion, jamais un retrait
        found = rule.search(phrase)
        if found is None:
            continue
        before, term = phrase[:found.start()], found.group("t")
        if kind == "remove" and (re.search(r"\bn'?\s*$", before, re.I) or re.search(r"\bpas\b", phrase[found.start():found.start("t")], re.I)
                                 or term.lower().startswith("pas ")):
            continue
        if kind == "add" and re.search(r"\bne\s+plus\s*$", before, re.I):
            continue   # « ne plus exclure X » est un retrait
        if valid_term(term):
            return kind, valid_term(term)
    return None


def apply_phrase(prefs: Prefs, text: object) -> tuple[Prefs, str]:
    """(préférences après la phrase, nature : city | add | remove | clear | « »). Les préférences reçues ne changent pas."""
    city = parse_city(text)
    if city:
        return replace(prefs, city=city), "city"
    action = parse_exclusion(text)
    if action is None:
        return prefs, ""
    kind, term = action
    key = policy.plain_name(term)
    kept = tuple(t for t in prefs.excluded if policy.plain_name(t) != key)
    if kind == "clear":
        return replace(prefs, excluded=()), "clear"
    if kind == "remove":
        return replace(prefs, excluded=kept), "remove"
    return replace(prefs, excluded=(*kept, term)[-EXCLUDE_MAX:]), "add"
