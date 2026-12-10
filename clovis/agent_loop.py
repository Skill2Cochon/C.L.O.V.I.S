"""Boucle d'un tour : messages envoyés, appel au modèle, appels d'outils, budget d'actions du tour et anti-boucle.

Déplacé de `agent.py` sans changement. `_follow_up_mode`, `_say`, `_tools`, `_budget_line` restent des méthodes de
l'agent, appelées par `agent.<nom>()`.
"""
import dataclasses
import logging
import time
from dataclasses import dataclass
from typing import TYPE_CHECKING

from . import (access_claim, agent_access, agent_briefing, agent_budget, agent_calendar, agent_capacites, agent_connector,
               agent_contacts, agent_drive, agent_gmail, agent_home, agent_kept, agent_media, agent_notifs,
               agent_provenance, agent_pending, agent_reminders, agent_routines, agent_settings, agent_style,
               agent_tasks, agent_tools, agent_topo, agent_weather, agent_web, agent_workspace, agent_youtube,
               fragment_guard, journal, llm, llm_failover, note_claim, note_tally, notes, policy, trace)
from .memory import (Gesture, _flatten_tool_history, _since_last_user, merge_same_roles, notes_in_context, reduce_turn,
                     repair_history, strip_private)
from .agent_prompt import HISTORY_LIMIT, RECALL_TOOL, TOOLS, agent_lang, current_context, system_prompt
from .i18n import tr
from .agent_text import TEXT_ARG_TOOLS, _args_text, _is_tool_history_error, _parsed_args, follow_up_expected
from .agent_briefing import BRIEFING_CONTEXT_S, BRIEFING_SECTION
from .agent_queue import (ABANDON_ALL, ABANDON_NO_REPLY, ABANDON_REPLACED, ABANDON_SILENCE, ABANDON_STOP,
                          CANCEL_ALL_SPOKEN, NO_ANSWER_SPOKEN, STOPPED_SPOKEN, abandon_spoken, dropped)

if TYPE_CHECKING:
    from .agent import Agent

log = logging.getLogger("clovis.agent")   # même nom de journal qu'avant la découpe


NOT_RUN = "Non exécuté : limite d'actions atteinte."
NOT_RUN_LOOP = "Non exécuté : arrêt, je tournais en rond."
END_OF_LIST_NOTE = ("[Note du serveur, pas de l'utilisateur : fin de la liste atteinte, l'écran ne change plus. Réponds "
                    "maintenant avec ce que tu as lu, sans aucun geste.]")
CONTINUATION_S = 600  # un « oui » relance la demande arrêtée au plafond pendant ce délai
# 1.87 : textes FIXES des refus de l'agenda, des tâches et du Drive. Un appel refusé n'a rien lu : il ne marque pas le
# tour « lu » (sinon le refus suivant dit « ce tour a lu un contenu » à tort). Égalité EXACTE avec un texte du serveur :
# un contenu de tiers ne peut pas s'y faire passer (un résultat lu porte toujours un en-tête et des délimiteurs).
FIXED_REFUSALS = frozenset({*agent_calendar.REFUSALS.values(), *agent_tasks.REFUSALS.values(),
                            *agent_drive.REFUSALS.values(), *agent_web.REFUSALS.values(),
                            *agent_gmail.REFUSALS.values(), *agent_workspace.REFUSALS.values(),
                            *agent_home.REFUSALS.values()})


@dataclass(frozen=True)
class TurnBudget:
    """Budget d'actions du tour (cahier 1.15 §7) : `limit` part de min(start, ceiling) en mode auto."""

    mode: str       # policy.ACTION_AUTO | policy.ACTION_FIXED
    klass: str
    start: int
    limit: int
    ceiling: int
    planned: int = 0      # cible absolue (actions du tour) issue de la dernière estimation acceptée ; 0 = aucune
    asked: int = 0        # dernière estimation valide reçue (acceptée ou refusée) ; 0 = aucune
    granted: int = 0      # limite accordée par la dernière estimation acceptée ; 0 = aucune
    estimates: int = 0    # estimations prises en compte (acceptées ou refusées faute de progrès)
    next_check: int = 0   # prochain point d'étape (en actions comptées) ; 0 = aucun
    strikes: int = 0      # points d'étape ratés à la suite (0 ou 1)


@dataclass(frozen=True)
class Continuation:
    """Demande arrêtée au plafond : un « oui » strict la relance avec un budget neuf (décision 6)."""

    text: str
    klass: str
    start: int
    turn: str
    at: float


def say(agent: "Agent", text: str, expects: bool, quiet: bool = False) -> None:
    """Émet la réponse du tour (par `agent._say` : des tests la remplacent) puis note l'instant (écoute de suite).
    `quiet` (1.66) : réponse écrite dans le fil seulement, ni lue ni suivie d'une écoute."""
    if quiet:
        agent._say(text, expects, quiet=True)
    else:
        agent._say(text, expects)
    fragment_guard.note_said(agent, expects, text)


def take_continuation(agent: "Agent", text: str) -> Continuation | None:
    """La demande arrêtée au plafond, si CE tour est un oui strict dans les 10 min ; effacée dans tous les cas."""
    pending, agent._continuation = agent._continuation, None
    if pending is None or agent._clock() - pending.at > CONTINUATION_S or policy.spoken_verdict(text) is not True:
        return None
    return pending


def new_budget(agent: "Agent", klass: str, start: int) -> TurnBudget:
    config = agent._get_config()
    mode, ceiling = policy.setting(config, "action_mode"), policy.setting(config, "action_ceiling")
    if mode == policy.ACTION_FIXED:
        return TurnBudget(mode, klass, start, policy.setting(config, "action_fixed"), ceiling)
    return TurnBudget(mode, klass, start, min(start, ceiling), ceiling)


def split_turn(agent: "Agent") -> tuple[list[dict], list[dict]]:
    """(tours précédents, tour en cours) de `_history`, d'après l'étiquette `_turn`."""
    previous = [m for m in agent._history if m.get("_turn") != agent._exchange]
    return previous, [m for m in agent._history if m.get("_turn") == agent._exchange]


def outgoing(agent: "Agent") -> list[dict]:
    """Ce qu'on ENVOIE (copie, jamais rangée dans `_history`) : les tours précédents compactés (40 derniers
    messages, réparés, rôles fusionnés), puis le tour en cours réduit (la demande reste toujours)."""
    previous, current = split_turn(agent)
    if agent_briefing.is_hidden(agent):   # 1.57 (M3) : demande non attestée téléphone verrouillé : rien du dossier ne part
        previous = agent_briefing.hide_in_history(previous)
    before = merge_same_roles(notes_in_context(repair_history(previous, HISTORY_LIMIT)))
    return strip_private([*before, *(reduce_turn(current, agent._gestures) or _since_last_user(agent._history))])


def memory_messages(agent: "Agent") -> list[dict]:
    if agent._memory is None:
        return []
    both = getattr(agent._memory, "block_and_tiers", None)
    block, tiers = both() if both is not None else (agent._memory.block(), False)
    agent_provenance.note_memory_block(agent, bool(block) and tiers)   # relecture H3 : sujet né de tiers = contexte
    # rôle `user` (et non `system`) : ce que la mémoire résume vient aussi de tiers, donc une donnée ; llm.to_anthropic
    # fusionne les `user` voisins, les autres fournisseurs acceptent deux `user` de suite
    return [{"role": "user", "content": block}] if block else []


def tools(agent: "Agent") -> list[dict]:
    base = [*TOOLS, RECALL_TOOL] if agent._memory is not None and agent._memory.enabled() else TOOLS
    # `phone_access` : moteur app seulement (termux inchangé) ; `estimate_actions` : mode auto seulement
    extra = [*agent_weather.tools(agent),   # 1.86 : météo en lecture seule, offerte à chaque tour (en tête : préfixe stable)
             *agent_web.tools(agent),   # 1.90 : recherche web en lecture seule, sans clé (en tête : préfixe stable)
             *agent_access.tools(agent), *agent_budget.tools(agent), *notes.tools(agent),   # lot L4 : notes_mode
             *agent_style.tools(agent),   # 1.35 : style_mode
             *agent_notifs.tools(agent), *agent_calendar.tools(agent),   # 1.48 : registre ; agenda (Google relié)
             *agent_tasks.tools(agent),   # 1.62 : Google Tasks (portée `tasks` accordée)
             *agent_drive.tools(agent),   # 1.54 : Drive en lecture (drive_mode on et portée accordée)
             *agent_contacts.tools(agent),   # 2.0 : Google Contacts (portée `contacts`)
             *agent_gmail.tools(agent),   # 2.0 : Gmail recherche/lecture/brouillon (portée `gmail`)
             *agent_workspace.tools(agent),   # 2.0 : Google Docs & Sheets (portée `drivefile`, non sensible)
             *agent_youtube.tools(agent),   # 2.0 : YouTube lecture seule (portée `youtube`)
             *agent_home.tools(agent),   # 2.14 : Google Home & TV Cast (gratuit, Wi-Fi local, à la demande)
             *agent_media.tools(agent),   # 1.52 : musique et guidage, seulement si le hello de l'app les annonce
             *agent_routines.tools(agent),   # 1.58 : routines à la voix (routines_voice on, mot « routine » dans la demande)
             *agent_topo.tools(agent),   # 1.58 : topo du matin (réglage allumé et Drive relié), 0 sinon
             *agent_settings.tools(agent),   # 2.8 : lire/modifier ses propres réglages (hors verrous de sécurité)
             *agent_kept.tools(agent)]   # 1.72 : relire ce qu'une écoute a gardé (lecteur, sujet ET relecture dans la demande), 0 sinon
    return [*base, *extra] if extra else base


def ask_model(agent: "Agent", config: dict, retried: bool, no_tools: bool = False) -> tuple[dict, bool]:
    """Appelle le modèle sur un historique réparé. Un 400 « tool » repart de la dernière demande, une fois.
    `no_tools` : dernier appel après une fin de liste (aucun outil offert)."""
    sent = outgoing(agent)
    stamp = getattr(agent, "_turn_moment", None)
    if not stamp or stamp[0] != agent._exchange:   # heure figée au début du tour : le début du prompt reste réutilisable
        stamp = agent._turn_moment = (agent._exchange, time.localtime())
    offered = agent._tools()   # 1.71 : calculés une fois ; la ligne des absents suit les outils réellement offerts
    stable, absent = agent_capacites.capacites(agent), agent_capacites.absentes(agent, offered)
    system = (system_prompt(config) + "\n\n" + current_context(stamp[1], name=policy.assistant_name(config))
              + agent_access.system_extra(agent) + agent_budget.system_extra(agent) + notes.system_extra(agent)
              + agent_style.system_extra(agent) + agent_topo.system_extra(agent)
              + stable   # 1.71 : principe et ligne d'écoute (texte fixe), juste après le topo
              + agent_pending.system_extra(agent)
              + agent_connector.system_extra(agent)   # 1.62 C5 : agenda, connecteur ou écran (varie par tour)
              + agent_home.system_extra(agent)   # 2.14 : domotique/TV gratuite à la demande
              + absent)   # 1.71 : les absents, en tout dernier des sections (varie par tour)
    agent_capacites.note(agent, stable, absent, offered)
    active = agent._briefing
    if (active is not None and agent._clock() - active.delivered_at < BRIEFING_CONTEXT_S
            and not agent_briefing.is_hidden(agent)):
        system += "\n\n" + BRIEFING_SECTION
    messages = [{"role": "system", "content": system}, *memory_messages(agent), *sent]
    tools = [] if no_tools else offered
    started = time.perf_counter()  # 1.28 : durée de l'appel au modèle seul (le réessai a la sienne)
    try:
        # lot 4 : fournisseur choisi ; 1.62 : la phrase de bascule n'est dite que hors dossier copilote
        with llm_failover.speaking(not agent._briefing_alive()):
            message = llm.chat_config(config, messages, tools)
    except llm.LLMError as error:
        agent._trace = agent._trace.with_model(trace.ms_since(started), failed=True)
        if retried or not _is_tool_history_error(error):
            raise
        log.warning("historique refusé par le modèle (appels d'outils) : repart de la dernière demande")
        agent._retried_turn = True  # l'ordre explicite n'est plus accepté : la mémoire du tour est réduite
        previous, current = split_turn(agent)
        # 1.29 : la note de relance de la garde est un message `user` ; l'aplatir la prendrait pour la demande
        asked = [m for m in current if m.get("content") not in (access_claim.RETRY_NOTE, note_claim.RETRY_NOTE,
                                                                END_OF_LIST_NOTE)]
        flat = [{**m, "_turn": agent._exchange} for m in _flatten_tool_history(asked)]
        if no_tools or end_of_list_given(agent):   # la consigne de fin de liste survit à l'aplatissement
            flat = [*flat, {"role": "user", "content": END_OF_LIST_NOTE, "_turn": agent._exchange}]
        agent._history = [*previous, *flat]
        return ask_model(agent, config, True, no_tools)
    agent._trace = agent._trace.with_model(trace.ms_since(started))
    return message, retried


def run(agent: "Agent") -> None:
    config = agent._get_config()
    retried = False
    for step in range(policy.MAX_STEPS + 1):
        last_call = end_of_list_given(agent)   # une fois la note donnée, plus aucun outil pour cette demande
        if step == policy.MAX_STEPS and not last_call:   # un pas de plus seulement pour le dernier appel sans outils
            break
        if agent._stop.is_set():
            stopped(agent)
            return
        message, retried = ask_model(agent, config, retried, last_call)
        if last_call and message.get("tool_calls"):   # C4 : il redemande un geste, la phrase fixe d'avant reste
            say(agent, loop_phrase(agent), False)
            return
        if agent._stop.is_set() and not message.get("tool_calls"):  # arrêté pendant l'appel : réponse non dite
            stopped(agent)
            return
        agent._history = [*agent._history, {**message, "_turn": agent._exchange}]
        calls = message.get("tool_calls") or []
        if not calls:
            text = (message.get("content") or "").strip() or "C'est fait."
            guarded = saved_guard(agent, text)   # le résultat de l'outil fait foi, jamais les mots du modèle
            if guarded == note_claim.RETRY:
                continue
            text = guarded or text
            if agent_access.claim_contradicted(agent, text):   # 1.29 : réponse démentie par l'état des accès
                if not agent._claim_retried:
                    agent._claim_retried = True
                    log.info("accès : réponse démentie par l'état (relance)")
                    agent._history = [*agent._history, {"role": "user", "content": access_claim.RETRY_NOTE,
                                                      "_turn": agent._exchange}]
                    continue
                log.info("accès : réponse démentie par l'état (réponse remplacée)")
                text = access_claim.FALLBACK_REPLY
            # Seulement un tour sans geste ni contenu lu (pièce jointe comprise) : un compte rendu n'est jamais remplacé.
            fragment = (not agent._gestures and not agent._read_data and (fragment_guard.breaks_loop(
                agent._request_text, text, agent._source, getattr(agent, "_asked_at", 0.0),
                getattr(agent, "_question_at", 0.0)) or fragment_guard.repeated_clarify(
                    agent, agent._request_text, text, agent._source)))   # 22/11 : 2e question de reprise de suite
            if fragment:   # 17/11 : bruit ou bout de phrase capté après une question, le modèle n'a pas compris
                log.info("écoute de suite : fragment après une question, micro non rouvert")
                text = fragment_guard.fragment_reply(config)
            quiet, once = False, False
            if not fragment and not agent._gestures and not agent._read_data:   # 1.66 : réveil accidentel (cahier § 5)
                args = (agent._request_text, text, agent._source, getattr(agent, "_asked_at", 0.0),
                        getattr(agent, "_question_at", 0.0))
                quiet, once = fragment_guard.wake_misfire(*args), fragment_guard.wake_unclear(*args)
                if quiet:
                    log.info("écoute : réveil sans demande comprise, réponse muette")
                elif once:
                    log.info("écoute : réveil sans demande comprise, dite une fois, micro non rouvert")
            if not quiet:   # revue 1.66 : une réponse muette ne consomme pas un rappel échu (il resterait « dit » sans l'être)
                text = agent_reminders.head(agent, text)   # lot S1 : un rappel échu passe devant la réponse (filet)
            expects = False if fragment or quiet or once else follow_up_expected(text, agent._follow_up_mode())
            say(agent, text, expects, quiet=quiet)
            return
        if run_calls(agent, calls, config):
            return
    say(agent, tr("loop_max_steps", agent_lang(agent), steps=policy.MAX_STEPS), False)


def saved_guard(agent: "Agent", text: str) -> str | None:
    """Garde du faux « c'est noté » (lot S1) : None = réponse gardée ; RETRY = relance ajoutée à l'historique ; sinon
    la phrase fixe à dire. 1.44 : le bilan de TOUS les essais du tour (notes et rappels) fait foi, pas le dernier ; sans
    outil ni demande d'écriture, `note_claim.scope` décide (promesse de rappel jamais sautée, tour qui a lu gardé)."""
    remind, detail = agent_reminders.outcome(agent)
    result = note_tally.tally(note_tally.attempts(agent))
    touched = bool(agent._note_outcome or remind or result.ok or result.open_fail)
    if not touched:
        scoped = note_claim.scope(text, "", "", note_claim.request_is_about_saving(agent._request_text),
                                  policy.bare_agreement(agent._request_text), bool(agent._read_data))
        if scoped == note_claim.SKIP:
            return None   # 22/11 : « noté » dans un compte rendu de lecture n'est pas une promesse de noter
        if scoped != note_claim.FULL:
            log.info("notes : annonce adoucie (C3)")   # pas de relance : elle inviterait à écrire sans demande
            return scoped
    verdict = note_claim.judge(text, agent._note_outcome, remind, detail, result)
    if result.ok or result.open_fail:
        log.info(note_tally.log_line(agent._exchange, result, verdict is not None and verdict != note_claim.RETRY))
    if verdict is None:
        return None
    if verdict == note_claim.RETRY:
        return retry_or_fallback(agent, text, touched)
    log.info("notes : réponse remplacée (notes %s, rappels %s)", agent._note_outcome or "aucun outil",
             remind or "aucun outil")
    return verdict


def retry_or_fallback(agent: "Agent", text: str, touched: bool) -> str:
    """Promesse sans écriture : une relance (si l'outil notes est offert), puis la phrase fixe."""
    if not touched and notes.offered(agent) and not agent._claim_retried:
        agent._claim_retried = True
        log.info("notes : « c'est noté » sans écriture (relance)")
        agent._history = [*agent._history, {"role": "user", "content": note_claim.RETRY_NOTE,
                                          "_turn": agent._exchange}]
        return note_claim.RETRY
    store = agent._reminders
    verdict = note_claim.fallback(text, notes.offered(agent), store is not None and store.enabled())
    log.info("notes : réponse remplacée (notes %s, rappels %s)", agent._note_outcome or "aucun outil",
             agent_reminders.outcome(agent)[0] or "aucun outil")
    return verdict


def stopped(agent: "Agent") -> None:
    """Fin d'une demande arrêtée : une demande remplacée se tait, les autres disent une phrase courte."""
    with agent._state_lock:  # « annule tout » dit ici : `_settle_stop` ne le redira pas
        reason = agent._abandon
        if reason in (ABANDON_ALL, ABANDON_STOP, ABANDON_SILENCE):
            agent._abandon = ""
    if reason == ABANDON_REPLACED:
        return
    if reason == ABANDON_SILENCE:   # 1.66 : rien n'est dit ; la page voit seulement « Demande arrêtée »
        dropped(agent, "silence", agent._request_text, agent._source, agent._exchange)
        return
    lang = agent_lang(agent)
    spoken = {ABANDON_NO_REPLY: tr("queue_no_answer", lang), ABANDON_ALL: tr("queue_cancel_all", lang)}.get(reason)
    if spoken is None:   # ordre d'arrêt textuel : formule brève ; bouton STOP et /api/stop (raison vide) : « Arrêté. »
        spoken = abandon_spoken(agent) if reason == ABANDON_STOP else tr("queue_stopped", lang)
    say(agent, spoken, False)


def run_calls(agent: "Agent", calls: list[dict], config: dict) -> bool:
    """Exécute un lot d'appels ; vrai si le tour s'arrête (budget, plafond, boucle)."""
    for index, call in enumerate(calls):
        stop = budget_stop(agent)
        if stop is not None:
            skip(agent, calls[index:], NOT_RUN)
            say(agent, *stop)
            return True
        started, before = time.perf_counter(), agent._trace.card_total()
        agent._parts = trace.GestureParts()
        result = agent_tools.execute(agent, call, config)
        # 1.28 : durée du geste sans l'attente d'une carte ; nom de l'outil seulement (inconnu : « autre »).
        # Lot L3 : avec le détail lecture avant, attente, relecture (nombres seulement).
        ms = trace.gesture_ms(trace.ms_since(started), before, agent._trace.card_total())
        function = call.get("function") if isinstance(call, dict) else None
        name = function.get("name") if isinstance(function, dict) else None
        agent._trace = agent._trace.with_tool(name, ms, trace.tool_names(agent._tools()), agent._parts)
        record(agent, call, result)
        if policy.loop_detected(agent._records):
            skip(agent, calls[index + 1:], NOT_RUN_LOOP)
            agent._budget_line("boucle")
            if end_of_list(agent):   # fin de liste : un dernier appel sans outils rend ce qui a été lu
                agent._history = [*agent._history, {"role": "user", "content": END_OF_LIST_NOTE,
                                                  "_turn": agent._exchange}]
                log.info("boucle : fin de liste, dernier appel sans outils")
                return False
            say(agent, loop_phrase(agent, call), False)
            return True
    if agent_topo.started_this_turn(agent):   # 1.71 : lecture demandée = l'audio parle, Clovis se tait (ligne muette du fil)
        say(agent, agent_topo.STARTED_LINE, False, quiet=True)
        log.info("topo : tour fini sans phrase (lecture demandée)")
        return True
    return False


def loop_phrase(agent: "Agent", call: dict | None = None) -> str:
    return "Je tourne en rond sur %s : je m'arrête." % where(agent, call or {"function": {"name": "swipe"}})


def end_of_list_given(agent: "Agent") -> bool:
    return any(m.get("content") == END_OF_LIST_NOTE and m.get("_turn") == agent._exchange for m in agent._history)


def end_of_list(agent: "Agent") -> bool:
    """Trois défilements identiques de suite sur un écran inchangé, et pas déjà donné cette demande."""
    last = agent._records[-policy.LOOP_SAME_ACTION:]
    if len(last) < policy.LOOP_SAME_ACTION or any(r.key.split(" ", 1)[0] != "swipe" for r in last):
        return False
    if len({r.key for r in last}) != 1 or len({r.screen for r in last}) != 1 or last[0].screen is None:
        return False
    return not end_of_list_given(agent)


def skip(agent: "Agent", calls: list[dict], text: str) -> None:
    agent._history = [*agent._history, *[{"role": "tool", "tool_call_id": call.get("id"), "content": text,
                                        "_turn": agent._exchange} for call in calls]]


def record(agent: "Agent", call: dict, result: str) -> None:
    """Range le résultat (historique), le geste (statut court), l'action (anti-boucle) et la ligne du journal."""
    function = call.get("function") or {}
    name, args = str(function.get("name") or ""), _parsed_args(function)
    status = journal.tool_status(name, result, agent._screen.package if agent._screen else None)
    agent._history = [*agent._history, {"role": "tool", "tool_call_id": call.get("id"), "content": result,
                                      "_turn": agent._exchange}]
    shown = agent_budget.disk_args(args) if name == policy.ESTIMATE_TOOL else args   # entier validé, pas le brut
    shown = notes.public_args(args) if name == notes.TOOL_NAME else shown   # lot L4 : jamais le contenu
    shown = agent_style.public_args(args) if name == agent_style.TOOL_NAME else shown   # 1.35 : idem
    shown = agent_calendar.public_args(args) if name == agent_calendar.TOOL_NAME else shown   # 1.48 : idem
    shown = agent_tasks.public_args(args) if name == agent_tasks.TOOL_NAME else shown   # 1.62 : ni titre ni id
    shown = agent_drive.public_args(args) if name == agent_drive.TOOL_NAME else shown   # 1.54 : ni recherche ni id
    shown = agent_routines.public_args(args) if name == agent_routines.TOOL_NAME else shown   # 1.58 : l'action seulement
    shown = agent_topo.public_args(args) if name == agent_topo.TOOL_NAME else shown   # 1.58 : idem
    shown = agent_kept.public_args(args) if name == agent_kept.TOOL_NAME else shown   # 1.72 : rien de la demande
    shown = agent_weather.public_args(args) if name == agent_weather.TOOL_NAME else shown   # 1.86 : jamais la ville
    shown = agent_web.public_args(args) if name == agent_web.TOOL_NAME else shown   # 1.90 : jamais la requête web
    shown = agent_contacts.public_args(args) if name == agent_contacts.TOOL_NAME else shown   # 2.0 : jamais un nom
    shown = agent_gmail.public_args(args) if name == agent_gmail.TOOL_NAME else shown   # 2.0 : jamais un objet/dest
    shown = agent_workspace.public_args(args) if name == agent_workspace.TOOL_NAME else shown   # 2.0 : jamais un titre
    shown = agent_youtube.public_args(args) if name == agent_youtube.TOOL_NAME else shown   # 2.0 : l'action seulement
    shown = agent_home.public_args(args) if name == agent_home.TOOL_NAME else shown   # 2.14 : l'action seulement
    shown = agent_media.disk_args(name, args) if name in agent_media.PRIVATE_ARG_TOOLS else shown   # 1.52 : ni titre ni lieu
    agent._gestures = (*agent._gestures, Gesture(name, _args_text(shown, name), status))
    agent._records = (*agent._records, policy.ActionRecord(policy.action_key(name, args), fingerprint(agent),
                                                         name in policy.ACTING_TOOLS))
    if name in TEXT_ARG_TOOLS and isinstance(args.get("text"), str) and agent._quoted:
        agent._carried = True
    if (name not in (policy.ESTIMATE_TOOL, notes.TOOL_NAME, agent_style.TOOL_NAME, agent_notifs.TOOL_NAME,
                     agent_routines.TOOL_NAME, agent_topo.TOOL_NAME,   # notes, routine : marqués par leur `run` ; topo : des états seulement
                     agent_weather.TOOL_NAME)   # 1.86 : ville de l'utilisateur et libellés à nous, aucun texte de tiers
            and not agent_media.reads_nothing(name, args)
            and result not in FIXED_REFUSALS):   # 1.87 : un refus du serveur n'a rien lu (banc du 02/12, E09)
        agent._read_data = True   # lot L4 : tout autre outil peut rendre un contenu (écran, message, mémoire)
        if not (name == agent_tasks.TOOL_NAME and args.get("action") in ("list", "lists")):
            agent_connector.note_external_read(agent)
    disk = (agent_calendar.public_args(args) if name == agent_calendar.TOOL_NAME
            else agent_tasks.public_args(args) if name == agent_tasks.TOOL_NAME
            else agent_drive.public_args(args) if name == agent_drive.TOOL_NAME
            else agent_routines.public_args(args) if name == agent_routines.TOOL_NAME
            else agent_topo.public_args(args) if name == agent_topo.TOOL_NAME
            else agent_kept.public_args(args) if name == agent_kept.TOOL_NAME
            else agent_weather.public_args(args) if name == agent_weather.TOOL_NAME
            else agent_web.public_args(args) if name == agent_web.TOOL_NAME
            else agent_contacts.public_args(args) if name == agent_contacts.TOOL_NAME
            else agent_gmail.public_args(args) if name == agent_gmail.TOOL_NAME
            else agent_workspace.public_args(args) if name == agent_workspace.TOOL_NAME
            else agent_home.public_args(args) if name == agent_home.TOOL_NAME
            else agent_youtube.public_args(args) if name == agent_youtube.TOOL_NAME else agent._args_for_disk(name, args))
    agent._log("geste", tool=name, args=disk, result=status)
    agent_briefing.signal_reply(agent, name, args, result)


def fingerprint(agent: "Agent") -> str | None:
    screen = agent._screen
    if screen is None:
        return None
    return policy.screen_fingerprint(screen.package, screen.activity, [e.label for e in screen.elements])


def where(agent: "Agent", call: dict) -> str:
    if agent._screen is not None and agent._screen.package:
        return agent._screen.package.rsplit(".", 1)[-1].capitalize()
    return str((call.get("function") or {}).get("name") or "cette action")


def budget_line(agent: "Agent", reason: str) -> None:
    budget = agent._budget
    agent._log("budget", limit=budget.limit if budget else 0, used=policy.budget_used(agent._records), reason=reason,
              start=budget.start if budget else 0, asked=budget.asked if budget else 0,
              granted=budget.granted if budget else 0, planned=budget.planned if budget else 0)


def budget_stop(agent: "Agent") -> tuple[str, bool] | None:
    """None tant que le budget le permet (prolongé s'il y a du progrès), sinon (phrase d'arrêt, expects_answer)."""
    budget, used = agent._budget, policy.budget_used(agent._records)  # phone_access ne compte pas (lot 4)
    if budget is None:
        return None
    if budget.mode == policy.ACTION_AUTO and budget.next_check > 0:   # points d'étape : seulement après une estimation
        stop = agent_budget.checkpoint_stop(agent, budget, used)
        if stop is not None:
            return stop
        budget = agent._budget
    if used < budget.limit:
        return None
    if budget.mode == policy.ACTION_FIXED:
        agent._budget_line("fixe")
        return "J'ai atteint la limite de %d actions. Je m'arrête ici." % budget.limit, False
    if budget.limit >= budget.ceiling:
        agent._budget_line("plafond")
        agent._continuation = Continuation(agent._request_text, budget.klass, budget.start, agent._exchange,
                                          agent._clock())
        return "J'ai fait %d actions. Je continue ?" % used, True
    if policy.made_progress(agent._records):
        agent._budget = dataclasses.replace(budget, limit=agent_budget.release(budget.limit, budget.start,
                                                                             budget.ceiling, budget.planned))
        agent._budget_line("prolonge")
        return None
    agent._budget_line("sans_progres")
    return "Je n'avance plus : j'ai fait %d actions, je m'arrête ici." % used, False
