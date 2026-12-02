"""Demandes de l'utilisateur lui-même des trois dernières minutes, en mémoire vive seulement (correctif de la 1.31).

Pourquoi : une note ou un rappel corrigé au tour suivant (« non, rappelle-le-moi dans trente secondes ») était refusé,
car le texte devait venir de la demande du tour en cours. `notes.text_source` accepte aussi le texte d'UNE de ces
demandes, jugée seule.

Ce qui est gardé : le texte brut d'une demande passée par `Agent.handle`, seulement si elle vient de l'utilisateur
(`_from_user` : jamais une demande créée par le serveur), d'une source de SOURCES (page ou voix) et d'un échange connu.
Ne passent jamais par ici : les livraisons du copilote, les rappels dits par le serveur, les verdicts de carte, un
texte lu à l'écran, une notification, une pièce jointe, un message de tiers.
Bornes : WINDOW_S secondes, KEEP_MAX demandes. Rien n'est écrit sur disque ni journalisé (type d'erreur seulement).
Après relecture : une demande qui annule (« laisse tomber ») écarte aussi toutes les plus anciennes (`until_cancelled`) ;
une demande qui a fourni le texte d'une note ou d'un rappel réussi ne sert qu'une fois (`consume`).
"""
from __future__ import annotations

import logging
from dataclasses import dataclass
from typing import TYPE_CHECKING, Callable

if TYPE_CHECKING:
    from .agent import Agent

log = logging.getLogger("jarvis.notes")

WINDOW_S = 180          # une demande plus vieille ne fournit plus de texte
KEEP_MAX = 5            # demandes gardées au plus
SOURCES = ("page", "voix")


@dataclass(frozen=True)
class OwnRequest:
    """Une demande de l'utilisateur : instant de sa ligne `demande`, source, texte brut, échange du journal."""
    at: float
    source: str
    text: str
    exchange: str
    tainted: bool = False   # 1.58 : le tour de cette demande a lu un contenu (écran, notification, pièce jointe…)


# ---------------------------------------------------------------- règles pures

def _fresh(record: OwnRequest, now: float) -> bool:
    return 0 <= now - record.at <= WINDOW_S


def add(records: tuple, entry: OwnRequest, now: float) -> tuple:
    """Nouvelle copie : `entry` ajoutée (sauf si son échange est déjà là), plus rien au-delà de WINDOW_S, les
    KEEP_MAX plus récentes gardées. `records` n'est jamais modifié."""
    kept = tuple(r for r in records if _fresh(r, now))
    if any(r.exchange == entry.exchange for r in kept):
        return kept[-KEEP_MAX:]
    return (*kept, entry)[-KEEP_MAX:]


def recent(records: tuple, now: float, exclude_exchange: str) -> tuple:
    """Demandes utilisables, de la plus récente à la plus ancienne : fenêtre WINDOW_S incluse, source dans SOURCES,
    échange différent du tour en cours."""
    usable = [r for r in records if _fresh(r, now) and r.source in SOURCES and r.exchange != exclude_exchange]
    return tuple(sorted(usable, key=lambda r: r.at, reverse=True))


def until_cancelled(newest_first: tuple, cancels: Callable[[str], bool]) -> tuple:
    """Demandes (de la plus récente à la plus ancienne) jusqu'à la première qui annule, exclue : une annulation dite
    dans un tour intermédiaire écarte cette demande et toutes les plus anciennes."""
    kept = []
    for entry in newest_first:
        if cancels(entry.text):
            break
        kept.append(entry)
    return tuple(kept)


def without(records: tuple, exchanges: frozenset) -> tuple:
    """Nouvelle copie sans les demandes de ces échanges (une demande qui a fourni un texte ne sert qu'une fois)."""
    return tuple(r for r in records if r.exchange not in exchanges)


# ---------------------------------------------------------------- fonctions de l'agent

def record(agent: "Agent", text: str) -> None:
    """Fin de `Agent.handle` : garde la demande du tour si elle vient de l'utilisateur ; ne lève jamais."""
    try:
        value = str(text or "")
        exchange = str(getattr(agent, "_exchange", "") or "")
        source = getattr(agent, "_source", "")
        if not getattr(agent, "_from_user", False) or source not in SOURCES or not value.strip() or not exchange:
            return
        if getattr(agent, "_own_used", "") == exchange:   # cette demande a déjà fourni un texte écrit : une seule fois
            return
        entry = OwnRequest(float(getattr(agent, "_asked_at", 0.0) or 0.0), source, value, exchange,
                           bool(getattr(agent, "_read_data", False) or getattr(agent, "_third_party", False)))
        agent._own_requests = add(tuple(getattr(agent, "_own_requests", ()) or ()), entry, agent._clock())
    except Exception as error:   # la fin de tour ne doit jamais échouer ici ; jamais de texte au journal
        log.warning("demandes récentes : enregistrement en échec (%s)", type(error).__name__)


def consume(agent: "Agent", sources: tuple) -> None:
    """Après une note ou un rappel réussi : chaque demande qui a servi est retirée (nouvelle copie du tuple) ; si c'est
    la demande du tour en cours, elle ne sera pas gardée en fin de tour. Ne lève jamais."""
    try:
        exchanges = frozenset(str(s.exchange) for s in sources if s is not None and s.exchange)
        if not exchanges:
            return
        agent._own_requests = without(tuple(getattr(agent, "_own_requests", ()) or ()), exchanges)
        current = str(getattr(agent, "_exchange", "") or "")
        if current in exchanges:
            agent._own_used = current
    except Exception as error:   # jamais de texte au journal
        log.warning("demandes récentes : retrait en échec (%s)", type(error).__name__)


def forget(agent: "Agent") -> None:
    """« Nouvelle conversation » : plus aucune demande gardée ; ne lève jamais."""
    try:
        agent._own_requests = ()
    except Exception as error:
        log.warning("demandes récentes : oubli en échec (%s)", type(error).__name__)
