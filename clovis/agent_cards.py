"""Cartes d'accord : décider s'il en faut une, l'émettre, attendre et rendre la réponse.

Déplacé de `agent.py` sans changement. Le délai vient de `agent._wait_timeout()`, resté dans `agent.py` (les tests
remplacent `agent.CONFIRM_TIMEOUT_S`).
"""
import dataclasses
import re
import secrets
import time
from typing import TYPE_CHECKING

from . import agent_briefing, agent_drive, agent_queue, agent_reply, phone, policy, trace
from .agent_prompt import agent_lang
from .agent_queue import ABANDON_NO_REPLY, ABANDON_REPLACED
from .i18n import tr

if TYPE_CHECKING:
    from .agent import Agent


REFUSED = "Refusé par l'utilisateur. N'insiste pas."
NO_ANSWER = ("Pas de réponse de l'utilisateur dans le délai : rien n'a été fait. "
             "Dis-lui seulement que rien n'a été fait faute de réponse, sans reposer la question.")


def answer_confirmation(agent: "Agent", confirm_id: int, accepted: bool) -> bool:
    """Répond à la carte `confirm_id`. La première réponse gagne : une seconde ne l'écrase jamais.

    Renvoie Vrai si la réponse a été prise en compte (bonne carte, encore en attente, pas déjà répondue).
    """
    with agent._confirm_lock:
        if confirm_id != agent._confirm_id or not agent._awaiting_confirmation or agent._confirm_event.is_set():
            return False
        agent._confirm_answer = accepted
        agent._confirm_event.set()
        return True


SPOKEN_MAX = 160          # une carte plus longue est dite coupée : la parole n'est jamais le seul affichage
SPOKEN_HEAD = 120
SPOKEN_TAIL = " … Le texte entier est sur la carte."
NONCE_BYTES = 8
# Clés posées par le serveur seul (agent_reply._gate) : sur un autre outil elles viennent du modèle et sont écartées.
SERVER_KEYS = ("target_via", "target_name")
TEXT_MARK = "[texte, %d car.]"
NUMBER_MARK = "[numéro]"


def spoken_summary(summary: str) -> str:
    """Ce que Clovis dit d'une carte : le résumé s'il est court, sinon son début coupé au mot et un renvoi à la carte."""
    if len(summary) <= SPOKEN_MAX:
        return summary
    head = summary[:SPOKEN_HEAD]
    if not summary[SPOKEN_HEAD].isspace() and len(head.split()) > 1:
        head = head.rsplit(None, 1)[0]
    return head.rstrip() + SPOKEN_TAIL


def masked_summary(summary: str, text: str = "", number: str = "") -> str:
    """Résumé écrit au journal : jamais le texte envoyé (`[texte, N car.]`) ni le numéro (`[numéro]`)."""
    text, number = str(text or ""), str(number or "").strip()
    if text.strip():
        summary = summary.replace("« %s »" % text, TEXT_MARK % len(text))
    if number:
        summary = summary.replace(number, NUMBER_MARK)
    return summary


def _logged_summary(agent: "Agent", summary: str, args: dict) -> str:
    """Journal d'une carte dont l'appelant n'a pas fourni de résumé : texte et numéro de l'envoi masqués."""
    masked = summary
    for text in (args.get("text"), args.get("query"), agent._last_typed):
        masked = masked_summary(masked, text or "")
    return agent._text_for_disk(masked_summary(masked, "", args.get("number") or ""))


def nonce_of(agent: "Agent") -> str:
    """Nonce de la carte en attente ("" sans carte : `confirm` l'efface dès qu'elle est close)."""
    return str(getattr(agent, "_confirm_nonce", ""))


def confirm(agent: "Agent", reason: str, summary: str, disk_summary: str | None = None) -> str | None:
    """Demande l'accord de l'utilisateur. Renvoie None s'il le donne, sinon la phrase à rendre au modèle.
    `disk_summary` : résumé écrit au journal à la place de `summary` (réponse dictée à un tiers, jamais journalisée).

    Chaque carte a son nonce (`agent._confirm_nonce`, 8 octets au hasard) : l'app le lie à sa preuve de voix, qui ne
    vaut donc ni pour une autre carte ni pour un rejeu. La carte est dite bornée (`spoken_summary`), affichée entière ;
    un caractère invisible ou de sens d'écriture y est montré « ⟨U+XXXX⟩ » (relecture M6)."""
    summary = policy.visible_text(summary)
    logged = agent._text_for_disk(summary) if disk_summary is None else disk_summary
    agent._cards_shown += 1  # accueil v2 : signal « une carte d'accord a été montrée ce tour » (déclencheur `confirm`)
    nonce = secrets.token_hex(NONCE_BYTES)
    with agent._confirm_lock:
        agent._confirm_id += 1
        agent._confirm_answer = False
        agent._confirm_nonce = nonce
        agent._confirm_event.clear()
        agent._awaiting_confirmation = True  # avant d'émettre la carte : qui la voit peut déjà y répondre
    spoken = spoken_summary(summary)
    # Dit à voix haute (et affiché) avant la carte : l'app écoute ensuite la réponse, sans mot d'éveil.
    agent._emit("reply", {"text": tr("card_beep", agent_lang(agent), summary=spoken), "expects_answer": False})
    agent._emit("confirm", {"id": agent._confirm_id, "reason": reason, "summary": summary, "spoken": spoken,
                            "voice_nonce": nonce})
    waited = time.perf_counter()
    try:
        agent._confirm_event.wait(agent._wait_timeout())
    finally:
        agent._trace = agent._trace.with_card(trace.ms_since(waited))
        with agent._confirm_lock:  # après ceci, plus aucune réponse ni aucun remplacement n'est accepté
            answered = agent._confirm_event.is_set()
            agent._awaiting_confirmation = False
            agent._confirm_nonce = ""
        agent.bump_work("")
    if agent._abandon == ABANDON_REPLACED:
        agent._log("carte", summary=logged, answer="remplacee")
        return REFUSED
    if not answered:
        agent._abandon = ABANDON_NO_REPLY
        agent._stop.set()  # rien d'autre de cette demande ne s'exécute
        agent._log("carte", summary=logged, answer="expiree")
        agent_queue.dropped(agent, ABANDON_NO_REPLY, agent._request_text, agent._source, agent._exchange)
        return NO_ANSWER
    accepted = agent._confirm_answer and not agent._stop.is_set()
    agent._log("carte", summary=logged, answer="oui" if accepted else "non")
    return None if accepted else REFUSED


def gate(agent: "Agent", reason: str | None, summary: str, tool: str, package: str | None,
         label: str | None, args: dict, screen_text: str | None = None,
         disk_summary: str | None = None) -> str | None:
    """Carte d'accord, sauf ordre explicite vérifié par le serveur. None = on exécute.

    Ordre (1.76) : Drive ; PORTE de provenance (même en `never`, même sans `reason`) ; puis les règles d'avant."""
    if tool != "reply_message":   # `target_via` / `target_name` : posées par agent_reply._gate seulement, jamais du modèle
        args = {key: value for key, value in args.items() if key not in SERVER_KEYS}
    if disk_summary is None:
        disk_summary = _logged_summary(agent, summary, args)   # journal : jamais le texte envoyé ni le numéro
    if agent_drive.forces_card(agent, tool, package, label):   # 1.54 : après une lecture du Drive, jamais sans carte
        return agent._confirm(reason or "après une lecture du Drive", summary, disk_summary)
    from . import agent_provenance   # import tardif : agent_provenance importe ce module (recipient_words)
    # Accord explicite sur un brouillon que Clovis vient de proposer à l'utilisateur (sans contenu navigateur/pièce/Drive ce tour) :
    # ne pas redemander une 2e carte Oui/Non par-dessus la validation vocale/écrite de l'utilisateur (y compris rebond écran).
    draft_ok = (bool(getattr(agent, "_draft_confirmed", False))
                and not getattr(agent, "_browser_read", False)
                and not agent._attachment_read and not agent._drive_in_history
                and (policy.action_category(tool, label, package) in ("send", "call")
                     or agent_provenance.sends(agent, tool, package, label, args)))
    if draft_ok:
        if tool not in ("reply_message", "send_sms"):
            agent._draft_confirmed = False   # un seul usage final (garde actif si reply_message rebondit sur l'écran)
        agent._emit("auto", {"summary": summary, "reason": "proposition validée"})
        return None
    door = agent_provenance.gate_reason(agent, tool, package, label, args)
    if door:
        return agent._confirm(door, summary, disk_summary)
    if not reason:
        return None
    recipient = recipient_words(args) if tool in policy.CONFIRM_TOOLS else None
    category = policy.action_category(tool, label, package)
    active = agent._briefing
    if agent_briefing.forces_card(agent, active, tool, category, package, label):
        refusal = agent._confirm(reason, summary, disk_summary)  # un accord nu après « parle » ne vaut jamais envoi
        if refusal is None and agent._briefing is not None:
            agent._briefing = dataclasses.replace(agent._briefing, used=True)
        return refusal
    if not policy.needs_confirmation(tool, package, label, agent._confirm_mode(), _checked_number(agent, args),
                                     bool(recipient), screen_text, agent._home_country()):
        agent._emit("auto", {"summary": summary, "reason": "cartes désactivées"})
        return None
    if not agent._retried_turn and policy.may_skip_card(
            tool, package, label, agent._request_text, args.get("user_ordered"), args.get("order_quote"), recipient):
        agent._emit("auto", {"summary": summary, "reason": "ordre explicite"})
        return None
    if agent_briefing.allows(agent, tool, package, label, args, recipient):
        agent._briefing = dataclasses.replace(agent._briefing, used=True)
        agent._emit("auto", {"summary": summary, "reason": "proposition validée"})
        return None
    return agent._confirm(reason, summary, disk_summary)


# ---------------------------------------------------------------- destinataire

def _digits(number: object) -> str:
    return re.sub(r"[^0-9]", "", str(number or ""))[-9:]


def _matches(args: dict) -> list[dict]:
    """Contacts du carnet visés par le geste : par le numéro (9 derniers chiffres) ; sans numéro lisible, par le nom
    du destinataire posé par le serveur (`target_name`, égalité de noms simples). Ni numéro ni nom : aucun appel au
    carnet (un geste sans destinataire ne lit pas les contacts, comme avant la 1.76)."""
    digits, wanted = _digits(args.get("number")), policy.plain_name(str(args.get("target_name") or ""))
    if len(digits) < 6 and not wanted:
        return []
    try:
        book = [c for c in phone.contacts() if isinstance(c, dict)]
    except (phone.PhoneError, OSError, ValueError):
        return []
    if len(digits) >= 6:
        return [c for c in book if _digits(c.get("number")) == digits]
    return [c for c in book if policy.plain_name(str(c.get("name", ""))) == wanted]


def named_contacts(name: str) -> list[dict]:
    """Contacts du carnet dont le nom simple est EXACTEMENT `name` (jamais par un numéro écrit dans ce nom)."""
    wanted = policy.plain_name(str(name or ""))
    if not wanted:
        return []
    try:
        book = [c for c in phone.contacts() if isinstance(c, dict)]
    except (phone.PhoneError, OSError, ValueError):
        return []
    return [c for c in book if policy.plain_name(str(c.get("name", ""))) == wanted]


def recipient_words(args: dict) -> frozenset[str]:
    """Mots du nom des contacts visés par le geste : prénom ou nom entier, jamais un mot outil (« de », « la » :
    relecture M3) ; vide si inconnu ou illisible."""
    return frozenset(w for c in _matches(args) for w in policy.name_words(str(c.get("name", ""))))


def recipient_label(number: str) -> str:
    """Nom du contact du carnet dont c'est le numéro, sinon vide (la carte écrit « nom (numéro) »)."""
    found = _matches({"number": number})
    return str(found[0].get("name", "")).strip() if found else ""


def _checked_number(agent: "Agent", args: dict) -> str:
    """Numéro que `needs_confirmation` juge (code court, surtaxé). Un geste sans numéro (réponse dans une messagerie)
    prend celui du contact retrouvé par son nom ; le premier numéro surtaxé l'emporte s'il y en a un."""
    number = str(args.get("number", ""))
    if len(_digits(number)) >= 6:
        return number
    numbers = [str(c.get("number", "")) for c in _matches(args)]
    home = agent._home_country()
    return next((n for n in numbers if policy.is_premium_or_short_number(n, home)), numbers[0] if numbers else number)


# ---------------------------------------------------------------- résumés d'appui

def _header(agent: "Agent") -> str:
    """En-tête de la conversation affichée (vide si l'écran est inconnu ou illisible)."""
    if agent._screen is None:
        return ""
    try:
        return (agent_briefing.conversation_header(agent._screen)[0] or "").strip()
    except (AttributeError, TypeError, ValueError):
        return ""


def _shown(agent: "Agent", package: str) -> str:
    from . import agent_provenance   # import tardif : agent_provenance importe ce module
    return agent_provenance.shown_text(agent, package)


def tap_summary(agent: "Agent", label: str, package: str, disk: bool = False) -> str:
    """Phrase d'une carte d'accord sur un appui : texte du champ RÉEL (relecture C4) et en-tête de conversation ENTIERS
    (jamais coupés). `disk` : forme du journal, sans l'en-tête (titre de page, nom : relecture B4) ni le texte."""
    app, typed, header = agent_reply.label_of(package), _shown(agent, package), "" if disk else _header(agent)
    shown = TEXT_MARK % len(typed) if disk else typed
    label = (label or "").strip()
    if not label:
        return "Appuyer sur un bouton sans nom dans %s%s" % (app, " après avoir écrit « %s »" % shown if typed else "")
    if typed and policy.SEND_LABEL_WORDS & set(policy.normalize_words(label)):
        return "Envoyer « %s »%s dans %s" % (shown, " à %s" % header if header else "", app)
    return "Appuyer sur « %s » dans %s%s" % (label, app, " (conversation : %s)" % header if header else "")


def enter_summary(agent: "Agent", package: str) -> str:
    """Phrase d'une carte d'accord sur la touche Entrée après une saisie."""
    return "Valider « %s » dans %s (touche Entrée)" % (agent._last_typed, agent_reply.label_of(package))
