"""Routes du second accueil (cahier section 8) : `/api/intro*` et `/api/onboarding/trial`. Aiguillage seulement.

GET  /api/intro?moment=open|poll
POST /api/intro/shown {"id"} · /api/intro/decide {"id","choice"} · /api/intro/ask {"id":"voice"} ·
     /api/intro/reduced_later · /api/onboarding/trial {"on": bool}
`handle` rend `(statut, charge utile)`, ou None si le chemin n'est pas une de ces routes. La clé d'appairage est
contrôlée par le serveur avant l'appel. Journal : identifiants et nombres seulement.
"""
from __future__ import annotations

import logging
from typing import TYPE_CHECKING
from urllib.parse import parse_qs

from . import copilot_analysis, intro, policy, whatsnew

if TYPE_CHECKING:
    from .agent import Agent
    from .onboarding_trial import TrialLock

log = logging.getLogger("jarvis.intro")

PATH = "/api/intro"
TRIAL_PATH = "/api/onboarding/trial"
MOMENTS = ("open", "poll")
Reply = tuple[int, dict]


def is_route(path: str) -> bool:
    return path == PATH or path.startswith(PATH + "/") or path == TRIAL_PATH


def _address_word(config: dict) -> str:
    return copilot_analysis.ADDRESS_WORDS.get(policy.read_setting("address_form", config.get("address_form")), "")


def _pending_view(ledger: dict, config: dict) -> dict | None:
    pending = ledger["pending"]
    if pending is None:
        return None
    return {"id": pending["id"], "voice": pending["voice"], "exchange": pending["exchange"],
            "subject": intro.SUBJECTS.get(pending["id"], ""),
            "spoken": intro.spoken_line(pending["id"], _address_word(config))}


def _view(ledger: dict, config: dict) -> dict:
    return {"pending": _pending_view(ledger, config), "items": intro.items_view(ledger), "per_day": intro.INTRO_PER_DAY,
            "shown_today": ledger["shown_today"], "reduced_later": ledger["reduced_later"],
            "whatsnew": whatsnew.view(policy.setting(config, "whatsnew_seen"))}


def _get(agent: "Agent", query: str) -> Reply:
    store, config = agent.intro, agent._get_config()
    moment = (parse_qs(query).get("moment") or ["poll"])[0]
    if moment not in MOMENTS:
        return 400, {"error": "moment inconnu (open ou poll)"}
    if moment == "open" and store.onboarding_done():
        from . import agent_intro   # import tardif : agent_intro importe l'agent
        state = agent_intro.facts(agent)

        def judge(ledger: dict, today: str) -> tuple[dict, dict]:
            ledger = intro.settle_pending(ledger, store.now())
            item, ledger = intro.judge_open(ledger, state, today)
            if item is not None:
                ledger = intro.propose(ledger, item, False, 0, store.now())
                log.info("accueil : carte %s proposée", item)
            return ledger, ledger

        return 200, _view(store.mutate(judge), config)

    def settle(ledger: dict, today: str) -> tuple[dict, dict]:
        settled = intro.settle_pending(ledger, store.now())
        return settled, settled

    return 200, _view(store.mutate(settle), config)


def _item_id(body: dict) -> str | None:
    item = body.get("id")
    return item if isinstance(item, str) and item in intro.IDS else None


def _shown(agent: "Agent", body: dict) -> Reply:
    item = _item_id(body)
    if item is None:
        return 400, {"error": "id inconnu"}
    store = agent.intro
    result: dict = {}

    def change(ledger: dict, today: str) -> tuple[dict, str]:
        updated, status = intro.mark_shown(ledger, item)
        result["shown_today"] = updated["shown_today"]
        return updated, status

    status = store.mutate(change)
    log.info("accueil : carte %s %s", item, {"ok": "montrée", "conflit": "montrée refusée (pas en attente)",
                                              "plafond": "montrée refusée (plafond du jour)"}[status])
    if status == "conflit":
        return 409, {"error": "ce n'est pas la carte en attente"}
    if status == "plafond":
        return 429, {"error": "deux cartes par jour", "held": True}
    return 200, {"ok": True, "shown_today": result["shown_today"]}


def _decide(agent: "Agent", body: dict) -> Reply:
    item, choice = _item_id(body), body.get("choice")
    if item is None or choice not in intro.CHOICES:
        return 400, {"error": "id ou choix inconnu"}
    only_voice_reset = body.get("reset") is True   # app remise à zéro : jamais un id éteint (`never`)

    def change(ledger: dict, today: str) -> tuple[dict, list[dict]]:
        if choice == "reopen" and only_voice_reset:
            updated = intro.reset_voice_state(ledger, (item,))
        else:
            updated = intro.decide(ledger, item, choice, today)
        return updated, intro.items_view(updated)

    items = agent.intro.mutate(change)
    if choice == "never" and item in intro.ACCESS_IDS:
        for access_id in intro.ACCESS_BEHIND[item]:
            agent.access.note_never(access_id)   # comme l'action `never_ask` de `phone_access`
    if choice == "reopen" and not only_voice_reset and item in intro.ACCESS_IDS:
        for access_id in intro.ACCESS_BEHIND[item]:
            agent.access.forget_never(access_id)   # 1.61 : « Rallumer » défait le « ne plus proposer »
    log.info("accueil : carte %s %s", item, choice)
    return 200, {"items": items}


def _ask(agent: "Agent", body: dict) -> Reply:
    if body.get("id") != "voice":
        return 400, {"error": "seul « voice » est permis"}
    allowed = agent.intro.mutate(lambda ledger, today: intro.ask_voice(ledger, today)) if agent.intro.onboarding_done() else False
    log.info("accueil : lien voice %s", "permis" if allowed else "refusé")
    return 200, {"allowed": bool(allowed)}


def _reduced_later(agent: "Agent") -> Reply:
    count = agent.intro.mutate(lambda ledger, today: _bump(ledger))
    return 200, {"reduced_later": count}


def _bump(ledger: dict) -> tuple[dict, int]:
    updated = intro.reduced_later(ledger)
    return updated, updated["reduced_later"]


def _trial(trial: "TrialLock", body: dict) -> Reply:
    if type(body.get("on")) is not bool:
        return 400, {"error": "corps invalide"}
    trial.set(body["on"])
    return 200, {"ok": True}


def handle(agent: "Agent | None", trial: "TrialLock | None", method: str, path: str, query: str = "",
           body: dict | None = None) -> Reply | None:
    """Réponse de la route, ou None si le chemin n'en est pas une. 503 si le magasin n'est pas monté."""
    if not is_route(path):
        return None
    if path == TRIAL_PATH:
        if method != "POST":
            return 404, {"error": "inconnu"}
        return (503, {"error": "essai indisponible"}) if trial is None else _trial(trial, body or {})
    if agent is None or getattr(agent, "intro", None) is None:
        return 503, {"error": "accueil indisponible"}
    if method == "GET":
        return _get(agent, query) if path == PATH else (404, {"error": "inconnu"})
    routes = {PATH + "/shown": lambda: _shown(agent, body or {}), PATH + "/decide": lambda: _decide(agent, body or {}),
              PATH + "/ask": lambda: _ask(agent, body or {}), PATH + "/reduced_later": lambda: _reduced_later(agent)}
    action = routes.get(path)
    return action() if action else (404, {"error": "inconnu"})
