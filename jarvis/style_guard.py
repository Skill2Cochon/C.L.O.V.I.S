"""Garde PURE d'un texte réécrit dans le style de l'utilisateur (1.35, décision D5) : aucun disque, aucun réseau.

`check_draft` rend "" si le brouillon est bon, sinon un jeton : vide, long, fait, copie, formule, liste, signature, voix.
Faits AJOUTÉS (chiffre, lien de tout domaine, adresse, mot avec « / ») : `fait`. Faits PERDUS (`lossless`, pour une
réécriture du même message) : un chiffre, une négation présente d'un côté seulement, un mot de temps (demain, ce soir,
un jour de la semaine) : `fait` aussi. Un brouillon qui reprend un exemple entier ou 5 mots de suite d'un exemple : `copie`.
Les propositions du copilote répondent à un message reçu : pas de garde de faits perdus (`lossless` faux).
"""
from __future__ import annotations

import re

from . import policy
from .style import _ADDRESS, _EMAIL, _LINK, Batch, voice_of, words_of

COPY_EXACT_MIN = 15                # une copie exacte plus courte (« ok », « oui frr ») est le style même
COPY_RUN = 5                       # mots de suite repris d'un exemple
COPY_WHOLE_MIN = 4                 # un exemple de 4 mots et plus, repris en entier
_DIGITS = re.compile(r"\d+")
_SLASH_TOKEN = re.compile(r"\S*/\S*")
_LIST_LINE = re.compile(r"(?m)^\s*(?:[-*•]|\d+[.)])\s+")
_SIGNATURE = re.compile(r"(?im)^\s*(?:--+|—)\s*\S|envoy[ée] (?:de|depuis) (?:mon|ma|mes)\b")
_NEGATION_MARKS = frozenset("pas jamais plus rien aucun aucune non personne nan nn pa".split())
_TIME_WORDS = frozenset(("demain hier soir matin midi minuit aujourd lundi mardi mercredi jeudi vendredi samedi dimanche "
                         "weekend").split())
# Formules d'assistant : refusées, sauf si l'utilisateur les écrit lui-même (présentes dans un exemple du lot ou du texte).
FORMULAS = ("je serais ravi", "n hesitez pas", "cordialement", "je reste a votre disposition",
            "en tant qu assistant", "n hesite pas a")
ASSISTANT_WORD = "jarvis"


def _norm(text: object) -> str:
    return " ".join(policy.normalize_words(str(text or "")))


def _links(text: str) -> set[str]:
    return {m.lower() for m in _LINK.findall(text)} | {m.lower() for m in _EMAIL.findall(text)}


def _addresses(text: str) -> set[str]:
    return {" ".join(m.group(0).lower().split()) for m in _ADDRESS.finditer(text)}


def _slashes(text: str) -> set[str]:
    return {t.lower().strip(".,;:!?") for t in _SLASH_TOKEN.findall(text)}


def _negated(words: list[str]) -> bool:
    return any(w in _NEGATION_MARKS for w in words)


def _time_marks(words: list[str]) -> set[str]:
    """Mots de temps ; « après-demain » compte pour lui-même, pas pour « demain »."""
    pairs = list(zip(words, words[1:]))
    after = sum(1 for a, b in pairs if a == "apres" and b == "demain")
    marks = {w for w in words if w in _TIME_WORDS}
    if after:
        marks.add("apresdemain")
        if words.count("demain") == after:
            marks.discard("demain")
    return marks


def _grams(words: list[str], size: int) -> set[tuple[str, ...]]:
    return {tuple(words[i:i + size]) for i in range(len(words) - size + 1)}


def _copies_example(wanted: list[str], source: list[str], examples: tuple[str, ...]) -> bool:
    """Le brouillon reprend un exemple entier (4 mots et plus) ou 5 mots de suite d'un exemple, absents du texte de départ."""
    for example in examples:
        words = policy.normalize_words(example)
        if len(words) < COPY_WHOLE_MIN:
            joined = " ".join(words)
            if joined == " ".join(wanted) and len(joined) > COPY_EXACT_MIN and wanted != source:
                return True
            continue
        size = min(len(words), COPY_RUN)
        if (_grams(words, size) & _grams(wanted, size)) - _grams(source, size):
            return True
    return False


def _added_fact(text: str, source: str) -> bool:
    new_digits, old_digits = set(_DIGITS.findall(text)), set(_DIGITS.findall(source))
    return (not new_digits <= old_digits or not _links(text) <= _links(source)
            or not _addresses(text) <= _addresses(source) or not _slashes(text) <= _slashes(source))


def _lost_fact(text: str, source: str) -> bool:
    if not set(_DIGITS.findall(source)) <= set(_DIGITS.findall(text)):
        return True
    old, new = policy.normalize_words(source), policy.normalize_words(text)
    return _negated(old) != _negated(new) or _time_marks(old) != _time_marks(new)


def check_draft(draft: str, source: str, batch: Batch, lossless: bool = True) -> str:
    """"" si le texte réécrit est bon, sinon un jeton (voir l'en-tête du module)."""
    text = (draft or "").strip()
    if not text:
        return "vide"
    if len(text) > max(2 * len(source), 1.5 * batch.profile.p90):
        return "long"
    if _added_fact(text, source):
        return "fait"
    wanted = _norm(text)
    if _copies_example(policy.normalize_words(text), policy.normalize_words(source), batch.examples):
        return "copie"
    corpus = " ".join(_norm(example) for example in batch.examples) + " " + _norm(source)
    if any(f in wanted and f not in corpus for f in FORMULAS):
        return "formule"
    if _LIST_LINE.search(text):
        return "liste"
    if _SIGNATURE.search(text) or (ASSISTANT_WORD in words_of(text) and ASSISTANT_WORD not in words_of(source)):
        return "signature"
    voice = voice_of(text)
    if batch.profile.voice and voice and voice != batch.profile.voice:
        return "voix"
    return "fait" if lossless and _lost_fact(text, source) else ""
