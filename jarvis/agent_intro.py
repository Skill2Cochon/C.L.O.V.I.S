"""Second accueil côté agent (cahier 4 et 9) : signaux d'un tour, jugement des déclencheurs, événement `intro`.

Des fonctions qui reçoivent l'agent, comme `agent_access`. Rien dans le prompt. Les mots de la demande servent à juger
puis sont oubliés ; seuls l'id de la carte, des compteurs et le numéro de tour sont écrits (`intro_store`).
Jamais d'exception vers l'agent : une panne du second accueil ne doit ni bloquer un tour ni changer une réponse.
"""
from __future__ import annotations

import json
import logging
import time
from typing import TYPE_CHECKING

from . import intro, notif_levels, policy

if TYPE_CHECKING:
    from .agent import Agent

log = logging.getLogger("jarvis.intro")

LOCKED_READ_REASON = "controle_eteint"   # lecture bloquée faute d'empreinte du locuteur ; jamais « refus »


# ---------------------------------------------------------------- signaux d'un tour

def begin_turn(agent: "Agent", text: str, attached: bool) -> None:
    """Début d'un tour : remet à zéro les signaux, et reconnaît une reprise après accord (jamais reprise d'une reprise)."""
    agent._cards_shown = 0
    agent._access_cards = 0
    agent._style_rewrote = False
    agent._attached = bool(attached)
    marker = getattr(agent, "_replay_marker", "")
    agent._is_replay = bool(marker) and marker == text
    agent._replay_marker = ""


def _tools(agent: "Agent") -> tuple[frozenset, frozenset, bool]:
    """(outils appelés, outils réussis, une note a été écrite) d'après les gestes du tour."""
    called, ok, wrote = set(), set(), False
    for gesture in agent._gestures:
        called.add(gesture.tool)
        status = str(gesture.status)
        if status in ("refusé", "sans réponse", "non exécuté", "arrêté") or status.startswith("erreur"):
            continue
        ok.add(gesture.tool)
        if gesture.tool == "notes":
            try:
                action = json.loads(gesture.args).get("action")
            except (ValueError, AttributeError):
                action = None
            wrote = wrote or action in intro.NOTES_WRITES
    return frozenset(called), frozenset(ok), wrote


def facts(agent: "Agent") -> intro.Facts:
    """État utile aux déclencheurs, lu dans la configuration et dans l'état de Google (jamais de réseau)."""
    config = agent._get_config()
    status: dict = {}
    hub = getattr(agent, "_google", None)
    if hub is not None:
        try:
            status = hub.status() or {}
        except Exception as error:
            log.info("accueil : état de Google illisible (%s)", type(error).__name__)
    return intro.facts_from(config, status, time.localtime(agent._clock()).tm_hour)


def _ready(agent: "Agent") -> "object | None":
    """Le magasin du second accueil, si l'accueil est fini et si ce tour peut porter une carte (demande de l'utilisateur,
    ni tour du copilote, ni carte d'accord en attente)."""
    store = getattr(agent, "intro", None)
    if store is None or not store.onboarding_done():
        return None
    if agent.awaiting_confirmation:
        return None
    return store


def after_turn(agent: "Agent") -> None:
    """Fin d'un tour (appelée par `Agent._finish_turn`, après la réponse finale) : au plus UNE carte, événement `intro`."""
    try:
        _after_turn(agent)
    except Exception as error:
        log.warning("accueil : jugement du tour en échec (%s)", type(error).__name__)


def _after_turn(agent: "Agent") -> None:
    store = _ready(agent)
    if store is None or not agent._from_user or agent._briefing_alive():
        return
    called, ok, wrote = _tools(agent)
    turn = intro.Turn(source=agent._source, phrase=intro.padded(agent._request_text), tools_called=called, tools_ok=ok,
                      notes_written=wrote, plain_card=agent._cards_shown > agent._access_cards,
                      style_rewrote=bool(agent._style_rewrote))
    state = facts(agent)
    voice = turn.source == "voix"
    skip_card = agent._access_cards > 0   # une seule carte par demande : la carte d'accès passe seule

    def change(ledger: dict, today: str) -> tuple[dict, str | None]:
        ledger = intro.settle_pending(ledger, store.now())
        if voice:
            ledger = {**ledger, "voice_today": min(ledger["voice_today"] + 1, intro.VOICE_TODAY_MAX)}
        item = None if skip_card else intro.judge_turn(ledger, turn, state, today)
        if item is not None:
            ledger = intro.propose(ledger, item, voice, agent._turn, store.now())
        return ledger, item

    item = store.mutate(change)
    if item is not None:
        _announce(agent, item, voice)


def _announce(agent: "Agent", item: str, voice: bool) -> None:
    log.info("accueil : carte %s proposée", item)
    agent._emit("intro", {"id": item, "voice": bool(voice), "exchange": agent._turn})


# ---------------------------------------------------------------- cartes d'accès, « bonjour », livraisons

def note_access_card(agent: "Agent") -> None:
    """Une carte d'accès (1.24) vient d'être levée : aucune présentation pour ce tour, une seule ce jour-là."""
    agent._access_cards = getattr(agent, "_access_cards", 0) + 1
    store = getattr(agent, "intro", None)
    if store is None:
        return
    try:
        store.mutate(lambda ledger, today: (intro.note_access_card(ledger), None))
    except Exception as error:
        log.warning("accueil : carte d'accès non notée (%s)", type(error).__name__)


def after_bonjour(agent: "Agent", text: str, source: str) -> None:
    """Moment (c) : « bonjour » seul, pris par le topo dans `_chat` (il n'atteint jamais l'agent). Jamais d'exception."""
    try:
        if policy.normalize_words(text) != ["bonjour"]:
            return
        store = _ready(agent)
        if store is None:
            return
        state, voice = facts(agent), source == "voix"

        def change(ledger: dict, today: str) -> tuple[dict, str | None]:
            ledger = intro.settle_pending(ledger, store.now())
            item = intro.judge_bonjour(ledger, state, today)
            if item is not None:
                ledger = intro.propose(ledger, item, voice, agent._turn, store.now())
            return ledger, item

        item = store.mutate(change)
        if item is not None:
            _announce(agent, item, voice)
    except Exception as error:
        log.warning("accueil : jugement de « bonjour » en échec (%s)", type(error).__name__)


def note_wake_delivery(agent: "Agent") -> None:
    """2e livraison `POST /api/copilot/deliver` avec `via = wake` (202) : carte `parle`. Compteur serveur, jamais de texte."""
    try:
        store = _ready(agent)
        if store is None:
            return

        def change(ledger: dict, today: str) -> tuple[dict, str | None]:
            ledger = intro.settle_pending(ledger, store.now())
            count = min(ledger["parle_wake"] + 1, intro.PARLE_WAKE_MAX)
            ledger = {**ledger, "parle_wake": count}
            if (count == intro.PARLE_WAKE_MAX and ledger["pending"] is None and intro.room(ledger)
                    and intro.eligible(ledger, "parle", today)):
                return intro.propose(ledger, "parle", True, agent._turn, store.now()), "parle"
            return ledger, None

        if store.mutate(change):
            _announce(agent, "parle", True)
    except Exception as error:
        log.warning("accueil : livraison non notée (%s)", type(error).__name__)


def _hold_signal(agent: "Agent", item: str, daily: bool) -> None:
    """Signal sans demande (lecture bloquée, paquet inconnu) : la carte attend dans `held` pour le moment (b)."""
    store = getattr(agent, "intro", None)
    if store is None or not store.onboarding_done():
        return

    def change(ledger: dict, today: str) -> tuple[dict, None]:
        row = ledger["items"][item]
        if not intro.eligible(ledger, item, today) or (daily and row["until"] == today and row["state"] == "todo"):
            return ledger, None
        held = intro.hold(ledger, item)
        if daily:   # « une fois par jour au plus » : la date du dernier signal reste dans `until`
            held = {**held, "items": {**held["items"], item: {**held["items"][item], "until": today}}}
        return held, None

    store.mutate(change)


def note_locked_read(agent: "Agent", reason: str) -> None:
    """Lecture du topo ou d'un dossier bloquée téléphone verrouillé. Seule la raison `controle_eteint` compte : jamais
    `refus` (une autre voix a été refusée, ce n'est pas un défaut de réglage)."""
    if reason != LOCKED_READ_REASON:
        return
    try:
        _hold_signal(agent, "speaker_check", daily=True)
    except Exception as error:
        log.warning("accueil : lecture bloquée non notée (%s)", type(error).__name__)


def note_unknown_package(agent: "Agent", package: str) -> None:
    """Première notification poussée d'un paquet absent de `notif_levels` : carte `notif_levels` mise de côté. Le paquet
    n'est PAS gardé (il sert à décider, puis il est oublié)."""
    try:
        if package in notif_levels.levels_of(agent._get_config()):
            return
        _hold_signal(agent, "notif_levels", daily=False)
    except Exception as error:
        log.warning("accueil : paquet inconnu non noté (%s)", type(error).__name__)
