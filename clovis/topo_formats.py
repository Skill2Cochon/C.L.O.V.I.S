"""Choix du format et de la longueur du topo autonome."""
from __future__ import annotations

FORMATS = ("analyse", "briefing", "critique", "debat")
LENGTHS = ("court", "defaut", "long")


def valid_format(v: str | None) -> str:
    return v if v in FORMATS else "analyse"


def valid_length(v: str | None) -> str:
    return v if v in LENGTHS else "defaut"


TARGETED = {"debat": ("discussion2",), "critique": ("discussion1", "discussion2")}   # les parties qu'un style vise
NEUTRAL_STYLE = "Ton chaleureux et clair, sans effet de style."
NEUTRAL_STYLE_EN = "Warm and clear tone, without stylistic excess."


def style(fmt: str, part: str | None = None, mode: str = "duo", lang: str = "fr") -> str:
    """Consigne de style. Avec `part`, un style qui ne vise que certaines parties (débat : la discussion d'une brève ; critique :
    les deux discussions) laisse les autres (ouverture, planning, rappel) au ton neutre."""
    is_en = str(lang or "").lower().startswith("en")
    if part is not None and fmt in TARGETED and part not in TARGETED[fmt]:
        return NEUTRAL_STYLE_EN if is_en else NEUTRAL_STYLE
    if fmt == "briefing":
        return "Briefing: one voice only, strict essentials." if is_en else "Briefing : une seule voix, l'essentiel seulement."
    if is_en:
        if mode == "solo":
            if fmt == "critique":
                return "Critique: lucid solo monologue questioning the day's schedule and the strength of each news item, never judging a person."
            if fmt == "debat":
                return "Debate: nuanced solo monologue weighing pros and cons of THIS item, every point anchored to a fact in the data."
            return "Analysis: direct, candid solo voice note, facts first then practical insight without fluff."
        if fmt == "critique":
            return "Critique: B challenges the day's organisation and the strength of the news items, never judging a person."
        if fmt == "debat":
            return "Debate: A and B argue two opposing readings of THIS item, every argument tied to a named fact."
        return "Analysis: live, candid brainstorming duo where the two hosts bounce quick ideas off each other; bare facts first, short natural ping-pong next, zero pompous tone and zero repetition between A and B."
    if mode == "solo":
        if fmt == "critique":
            return "Critique : monologue lucide qui questionne l'organisation de la journée et la solidité des brèves, jamais de jugement sur une personne."
        if fmt == "debat":
            return "Débat : monologue nuancé qui pèse le pour et le contre de CETTE brève, chaque argument rattaché à un fait des données."
        return "Analyse : format solo vif, direct et naturel, infos sèches d'abord puis réflexion concrète sans remplissage."
    if fmt == "critique":
        return "Critique : B questionne l'organisation de la journée et la solidité des brèves, jamais de jugement sur une personne."
    if fmt == "debat":
        return "Débat : A et B défendent deux lectures opposées de CETTE brève, chaque argument rattaché à un fait des données."
    return "Analyse : vrai brainstorming vif et naturel où les deux hôtes réfléchissent à voix haute (A direct et concret, B vive et taquine) ; infos brutes d'abord, ping-pong court ensuite, zéro ton pompeux ni répétition entre A et B."


def mode_of(fmt: str) -> str:
    return "solo" if fmt == "briefing" else "duo"


def target(base: int, fmt: str, length: str) -> int:
    """Cible de mots dits : `base` = mots de matière x WORDS_PER_FACT ; plafonds 1 200 (moitié) / 2 100 / 2 250, briefing 320."""
    if fmt == "briefing":
        return min(320, base)
    if length == "court":
        return min(1200, int(base * 0.5))
    if length == "long":
        return min(2250, base)
    return min(2100, base)
