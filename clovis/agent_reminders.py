"""Rappels datés dans l'agent : l'action `remind` de l'outil `notes`, le filet du tour, la livraison du copilote.

Sur le modèle d'`agent_briefing.py` : des fonctions qui reçoivent l'agent ; l'état est dans `Reminders`.
Règles de sécurité (toutes tenues par le code) :
- l'échéance vient de la demande de l'utilisateur seule (`reminders.parse_when`), jamais d'un argument du modèle ;
- le texte doit être fait des mots de la demande (même règle assouplie que `write_note`), ou d'une demande de
  l'utilisateur lui-même des 3 dernières minutes (`notes.text_source`, correctif de la 1.31) ; jamais dans un tour de
  copilote, un tour demandé par le serveur ou un tour qui a lu des messages de tiers ;
- jamais de secret dans le texte ; jamais de promesse d'une heure exacte ;
- journal : id, état, écart en secondes, jamais le texte ; sur disque, la réponse qui dit un rappel est un marqueur.
"""
from __future__ import annotations

import logging
from typing import TYPE_CHECKING

from . import note_claim, note_tally, notes, own_requests, policy, reminders
from .agent_prompt import HISTORY_LIMIT, agent_lang
from .i18n import tr
from .memory import Exchange, clean_reply, repair_history

if TYPE_CHECKING:
    from .agent import Agent

log = logging.getLogger("clovis.agent")

SAID_MARK = "[rappel dit, %d car.]"
USER_MARK = "(rappel à l'heure, dit par le serveur)"
OFF_REPLY = "Les rappels sont coupés dans les réglages."
SOURCE = "rappel"
HEAD_MAX = 3   # rappels dits en tête d'un même tour (le suivant attend le tour d'après)

# Messages au modèle propres aux rappels (1.44 : plus ceux des notes) ; `pas_demande` : R3.
REFUSALS = {**notes.REFUSALS,
            "pas_demande": "Refusé : l'utilisateur n'a pas demandé de noter. Ne dis pas que c'est noté."}
ERRORS = {
    "vide": "Erreur : texte du rappel manquant.",
    "trop_long": "Erreur : texte du rappel trop long.",
    "plein": "Erreur : nombre maximal de rappels en attente atteint.",
    "fichier": "Erreur : fichier des rappels illisible, aucun rappel n'a été écrit.",
    "ecriture": "Erreur : écriture du rappel impossible.",
    "relecture": "Échec : écriture non relue. Ne dis pas que c'est noté ni programmé.",
}


def _log(agent: "Agent", event: str, status: str, reminder_id: str = "", gap_s: int = 0) -> None:
    try:
        agent._log("rappel", event=event, status=status, rappel_id=reminder_id, gap_s=int(gap_s))
    except Exception as error:   # le journal ne fait jamais échouer un rappel
        log.warning("rappels : journal en échec (%s)", type(error).__name__)


def when_text(due: float, now: float) -> str:
    """« 16 h 45 », ou « demain à 9 h » quand ce n'est pas le même jour."""
    from datetime import datetime
    same_day = datetime.fromtimestamp(due).date() == datetime.fromtimestamp(now).date()
    return reminders.hour_text(due, now) if same_day else "demain à " + reminders.hour_text(due)


def set_outcome(agent: "Agent", value: str, detail: str = "") -> None:
    """Résultat du dernier appel `remind` de CE tour : "ok" ou la raison du refus ; `detail` : la phrase exacte d'une
    heure refusée. Lié à l'échange en cours : un tour suivant ne le voit jamais (`note_claim` le relit en fin de tour)."""
    agent._remind_outcome = (agent._exchange, value, detail)


def outcome(agent: "Agent") -> tuple[str, str]:
    """(résultat, détail) des rappels pour le tour en cours ; ("", "") si l'outil n'a pas été appelé dans ce tour."""
    stored = getattr(agent, "_remind_outcome", None)
    if not stored or stored[0] != agent._exchange:
        return "", ""
    return stored[1], stored[2]


def _attempt(agent: "Agent", reason: str, text: str) -> None:
    """R1 : un essai du bilan du tour (mots en mémoire vive seulement ; rien n'est journalisé)."""
    note_tally.record(agent, note_tally.Attempt(note_tally.REMIND, "", reason, tuple(notes.words(text))))


def _time_answer(agent: "Agent", source: object) -> bool:
    """1.44 : la demande du tour ne dit qu'une heure lisible en réponse à Clovis (« dans trente secondes »), et le texte
    vient d'une demande d'avant qui, elle, parlait de rappel. Un « oui » nu n'a pas d'heure : refusé (D4)."""
    store = agent._reminders
    if store is None or not notes.is_earlier(agent, source) or not note_claim.asks_to_save(source.text):
        return False
    return reminders.parse_when(agent._request_text, store.now())[0] is not None


def refusal(agent: "Agent", text: str) -> str:
    """Clé de refus de l'écriture d'un rappel (celles de `notes.REFUSALS`), "" si permise. Ordre : systeme, copilote,
    tiers, mots de la demande, secret ; l'heure se lit après."""
    request = agent._request_text
    if not agent._from_user or not request.strip():
        return "systeme"
    if agent._briefing_alive():
        return "copilote"
    if agent._third_party or getattr(agent, "_browser_read", False):
        return "tiers"
    # Correctif de la 1.31 : le texte peut venir d'une demande de l'utilisateur des 3 dernières minutes, jugée seule
    # (« non, rappelle-le-moi dans trente secondes ») ; l'heure, elle, se lit toujours dans la demande du tour.
    source = notes.text_source(agent, text) if text else None
    if not notes.usable_source(agent, source):
        return "hors_demande"
    if not note_claim.asks_to_save(request) and not _time_answer(agent, source):   # 1.44 R3, après les gardes de source
        return "pas_demande"
    if notes.looks_secret(text):
        return "secret"
    return ""


def run(agent: "Agent", args: dict) -> str:
    """Action `remind` de l'outil `notes` : phrase pour le modèle."""
    store = agent._reminders
    text = notes._clean(args.get("text"))
    if store is None or not store.enabled():
        set_outcome(agent, "coupe")
        _attempt(agent, "coupe", text)   # reprise 1.44 (G2) : un rappel coupé reste au bilan, une note écrite ne le cache pas
        _log(agent, "remind", "coupe")
        return tr("reminders_off", agent_lang(agent))
    key = refusal(agent, text)
    if key:
        set_outcome(agent, key)   # le résultat de l'outil fait foi (`note_claim`)
        _attempt(agent, key, text)
        _log(agent, "remind", key)
        return REFUSALS[key]
    now = store.now()
    due, reason = reminders.parse_when(agent._request_text, now)
    if due is None:
        set_outcome(agent, "heure", reminders.REASONS[reason])
        _attempt(agent, "heure", text)
        _log(agent, "remind", "heure")
        return "Refusé : " + reminders.REASONS[reason]
    entry, failure = store.add(due, text)
    if entry is None:
        set_outcome(agent, failure)
        _attempt(agent, failure, text)
        _log(agent, "remind", failure)
        return ERRORS.get(failure, ERRORS["ecriture"])
    set_outcome(agent, "ok")
    _attempt(agent, note_tally.OK, text)
    due = entry["due"]   # R6 : un rappel déjà écrit (doublon évité) se dit avec SON échéance
    source = notes.text_source(agent, text)
    notes._mask_request(agent, source)   # demandes dictées : un marqueur sur disque
    agent._notes_read = True      # la réponse peut reprendre le texte : pas écrite sur disque
    _log(agent, "remind", "ok", entry["id"], due - now)
    own_requests.consume(agent, (source,))   # la demande qui a fourni le texte ne sert qu'une fois
    when = when_text(due, now)
    if policy.copilot_mode(agent._get_config().get("copilot")) == policy.COPILOT_ON:
        return ("Rappel enregistré pour %s. Je te demanderai « Monsieur ? » vers cette heure ; en silencieux, je te le "
                "dirai à ta prochaine demande. Ne promets pas l'heure exacte." % when)
    return ("Rappel enregistré, mais je ne pourrai te le dire qu'à ta prochaine demande après %s. Ne promets pas "
            "l'heure exacte." % when)


# ---------------------------------------------------------------- dire un rappel

def speech(agent: "Agent", row: dict) -> str:
    """« <adresse>, votre rappel de 16 h 45 : <texte> » (adresse du réglage `address_form`, aucune = pas d'adresse)."""
    from . import copilot_analysis   # import tardif : copilot_analysis importe l'agent
    word = copilot_analysis.ADDRESS_WORDS.get(policy.read_setting("address_form",
                                                                  agent._get_config().get("address_form")))
    body = "votre rappel de %s : %s" % (reminders.hour_text(row["due"], row.get("created")), row["text"])
    return (word + ", " + body) if word else body[0].upper() + body[1:]


def deliver(agent: "Agent", row: dict, locked: bool = False) -> int:
    """Livre un rappel prêt à voix haute (chemin du copilote) : 202 dit, 409 agent occupé (le rappel reste prêt), 404
    déjà dit ou inconnu. Un seul « dit » au total, par l'un ou l'autre chemin (`mark_said` ne réussit qu'une fois).
    `locked` est ignoré (comme en 1.39) : un rappel se lit quel que soit le verrou, ce que 1.41 ne change pas."""
    with agent._state_lock:
        if agent._starting or agent._awaiting_confirmation or not agent._busy.acquire(blocking=False):
            return 409
        try:
            said = agent._reminders.mark_said(row["id"]) if agent._reminders is not None else None
            if said is None:
                return 404
            text = clean_reply(speech(agent, said))
            listening = agent._follow_up_mode() == policy.FOLLOW_UP_ALWAYS
            exchange = agent._new_exchange_id()
            marker = SAID_MARK % len(text)
            user = {"role": "user", "content": USER_MARK, "_turn": exchange}
            reply = {"role": "assistant", "content": marker, "_turn": exchange}
            agent._history = repair_history([*agent._history, user, reply], HISTORY_LIMIT)
            agent._emit("reply", {"text": text, "expects_answer": listening})
            _record(agent, exchange, marker, said)
        finally:
            agent._busy.release()
        agent._emit("idle", {})
    return 202


def _record(agent: "Agent", exchange: str, marker: str, said: dict) -> None:
    """Journal et mémoire d'une livraison : l'id, l'écart et un marqueur, jamais le texte."""
    try:
        gap = agent._clock() - said["due"]
        if agent._journal is not None:
            agent._journal.write("rappel", {"turn": exchange, "event": "dit_copilote", "status": "ok",
                                            "rappel_id": said["id"], "gap_s": int(gap)}, src=SOURCE)
            agent._journal.write("reponse", {"turn": exchange, "text": marker, "expects_answer": False}, src=SOURCE)
        if agent._memory is not None:
            agent._memory.end_turn(agent._history, Exchange(exchange, SOURCE, agent._clock(), USER_MARK, marker, False))
    except Exception as error:   # le rappel a été dit : la mémoire ne doit pas le défaire
        log.error("rappels : mémoire de la livraison en échec (%s)", type(error).__name__)


def head(agent: "Agent", text: str) -> str:
    """Filet par le code : les rappels prêts et pas encore dits passent devant la réponse du tour, puis sont marqués
    « dit ». Aucun effet sur le prompt. Le texte dit sur disque devient un marqueur (`agent._reminder_said`)."""
    store = agent._reminders
    if store is None or not store.enabled() or not agent._from_user:
        return text
    spoken = []
    for row in store.ready()[:HEAD_MAX]:
        said = store.mark_said(row["id"])
        if said is None:
            continue   # dit entre-temps par le chemin du copilote
        _log(agent, "dit_filet", "ok", said["id"], agent._clock() - said["due"])
        spoken.append("Rappel de %s : %s." % (reminders.hour_text(said["due"], said.get("created")), said["text"].rstrip(".")))
    if not spoken:
        return text
    agent._reminder_said = len(" ".join(spoken))
    agent._notes_read = True   # historique : la réponse devient un marqueur
    return " ".join(spoken) + " " + text


def reply_mark(text: str) -> str:
    """Ce qui remplace sur disque la réponse d'un tour qui a dit un rappel."""
    return SAID_MARK % len(text or "")



def pending_rows(store: "reminders.Reminders | None") -> list[dict]:
    """Rappels prêts, sous la forme d'un dossier `message` de `/api/copilot/pending` (l'app n'accepte que `message` et
    `call`, et des ids `b` + chiffres) : jamais le texte, des nombres seulement."""
    if store is None or not store.enabled():
        return []
    now = store.now()
    return [{"id": r["id"], "kind": "message", "rev": 1, "age_s": int(max(0.0, now - r["due"]))}
            for r in store.ready(now)]
