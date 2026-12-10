"""1.76 : porte de provenance (cahier de sécurité des envois, § 2 et § 10 ; lot prévu 1.73, livré en 1.76).

Quand du contenu de tiers a été lu (écran, notification, pièce jointe, mémoire relue, Drive, dossier copilote), un geste
qui fait sortir une donnée (SMS, réponse, appel, appui d'envoi, Entrée, lien, fond d'écran, presse-papiers, recherche
musicale, guidage) garde sa carte d'accord SAUF si la demande de l'utilisateur l'ordonne elle-même (règles pures de
`policy` : destinataire nommé et texte dicté mot pour mot, appel nommé, lien nu, requête dictée).

Le marqueur est posé par le CODE seulement : jamais un argument d'outil ni un texte. Les drapeaux sont ceux de l'agent
(`_third_party`, `_screen_read`, `_attachment_read`, `_recalled`) ; la fenêtre est le champ privé `_tiers` des messages
de l'historique. Des fonctions qui reçoivent l'agent ; `agent_cards.gate` appelle `gate_reason` (étape 2).
Relecture adverse (notes internes, cahier § 11) : texte « dicté » limité aux caractères latins (C1) ; à
l'écran, en-tête fiable seulement dans les messageries au carnet (C2) ; aucun texte tapé = carte (C3) ; le TEXTE RÉEL du
champ est jugé au moment de l'appui (C4) ; un texte non dicté en attente rend « envoi » tout geste qui peut le faire
partir (H1) ; un bloc mémoire né de tiers ouvre le contexte `memoire` (H3).
Journaux : jamais un texte, un numéro ni une adresse.
"""
from __future__ import annotations

import logging
from dataclasses import dataclass
from typing import TYPE_CHECKING

from . import agent_briefing, copilot_rules, policy

if TYPE_CHECKING:  # pragma: no cover
    from .agent import Agent

log = logging.getLogger("clovis.provenance")

PORTE_REASON = "contenu de tiers lu : envoi non dicté"
TIERS = "_tiers"                       # champ privé d'un message de l'historique (jamais envoyé au modèle)
CONTEXT_TOUR, CONTEXT_DOSSIER, CONTEXT_HISTORY, CONTEXT_MEMORY = "tour", "dossier", "historique", "memoire"
DIRECT_CONTEXTS = frozenset({CONTEXT_TOUR, CONTEXT_DOSSIER})   # lecture directe : règle stricte, et seul cas qui marque
ORDER_SOURCES = frozenset({"page", "voix"})
MESSAGING_SCREENS = policy.MESSAGING_PACKAGES | copilot_rules.DEFAULT_APPS
# Écrans où un appui d'envoi part vers une PERSONNE (messageries, courriel) : le destinataire doit être vérifié (C2).
NAMED_SCREENS = MESSAGING_SCREENS | copilot_rules.EXCLUDED_APPS
# H3 : Maps, musique et presse-papiers local ne sont pas des canaux de l'attaquant : gardés seulement après une lecture
# directe (tour, dossier), jamais pour la seule fenêtre historique ou mémoire.
LOCAL_QUERY_TOOLS = frozenset({"device", "media", "place"})
CALLBACK_SOURCES = frozenset({"appel", "sms"})
LEAVING_TOOLS = frozenset({"send_sms", "reply_message", "call", "tap", "press", "open_link", "set_wallpaper", "device",
                           "media", "place"})
BEFORE_STYLE = policy.BEFORE_STYLE   # texte d'avant la réécriture au style, posé par le serveur seul (§ 10.3)


# ---------------------------------------------------------------- le marqueur

def read_this_turn(agent: "Agent") -> bool:
    """Vrai si l'échange en cours a lu du contenu de tiers : notification, agenda, tâches, titre de morceau, Drive, écoute
    (`_third_party`), écran de n'importe quel paquet (`_screen_read`), pièce jointe chargée, mémoire relue."""
    return bool(getattr(agent, "_third_party", False) or getattr(agent, "_screen_read", False)
                or getattr(agent, "_attachment_read", False) or getattr(agent, "_recalled", False))


def in_context(agent: "Agent") -> frozenset[str]:
    """Sous-ensemble de {"tour", "dossier", "historique", "memoire"} ; vide = tour sans tiers, rien ne change.
    `memoire` (H3) : le bloc mémoire envoyé dans ce tour contient un sujet né de tiers ; traité comme `historique`."""
    found = set()
    if read_this_turn(agent):
        found.add(CONTEXT_TOUR)
    if agent_briefing.visible(agent):
        found.add(CONTEXT_DOSSIER)
    if any(message.get(TIERS) for message in agent._history):
        found.add(CONTEXT_HISTORY)
    if getattr(agent, "_memory_tiers", False):
        found.add(CONTEXT_MEMORY)
    return frozenset(found)


def note_memory_block(agent: "Agent", tiers: bool) -> None:
    """Le bloc mémoire part avec la demande (`agent_loop.memory_messages`) ; `tiers` : il contient un sujet marqué.
    Remis à faux à chaque tour (`Agent._begin_turn`) ; jamais une contagion de l'historique (`exposed`)."""
    agent._memory_tiers = bool(getattr(agent, "_memory_tiers", False) or tiers)


def exposed(agent: "Agent") -> bool:
    """Ce tour a vu du contenu de tiers directement (lecture ou dossier) : sa demande et sa réponse sont marquées.
    Un tour qui ne voit que l'historique n'est pas marqué (pas de contagion : la fenêtre se fermerait jamais)."""
    return bool(in_context(agent) & DIRECT_CONTEXTS)


def flag_history(history: list[dict], exchange: str) -> list[dict]:
    """Copie de `history` où la demande ET la réponse de l'échange portent `_tiers: True`."""
    return [{**m, TIERS: True} if m.get("_turn") == exchange and m.get("role") in ("user", "assistant") else m
            for m in history]


# ---------------------------------------------------------------- la porte

_USER_SEND_CALL_VERBS = (
    policy.SEND_VERBS | policy.CALL_VERBS | {
        "reponds", "repond", "repondre", "dis", "dites", "dire", "ecris", "ecrire",
        "transmets", "transmettre", "transfere", "transferer", "partage", "partager",
        "confirme", "confirmer", "contacte", "contacter", "previens", "prevenir",
        "avertis", "avertir", "appelle", "appeler", "telephone", "telephoner",
        "reply", "tell", "send", "call", "envoie", "envoyer", "envoies",
        "forward", "share", "notify", "ping", "dial", "ring", "phone",
    }
)
_DESTRUCTIVE_INTENT_WORDS = frozenset({
    "supprime", "supprimer", "supprimez", "efface", "effacer", "effacez",
    "delete", "remove", "corbeille", "trash", "vide", "vider", "nettoie",
    "nettoyer", "clean", "archive", "archiver",
})


def _has_user_intent(request_text: str) -> bool:
    """Vrai si la demande de l'utilisateur contient un ordre d'envoi/réponse/appel/partage explicite."""
    words = set(policy.normalize_words(request_text or ""))
    return bool(words & _USER_SEND_CALL_VERBS)


def _has_destructive_intent(request_text: str) -> bool:
    """Vrai si la demande de l'utilisateur contient un ordre explicite de suppression/nettoyage."""
    words = set(policy.normalize_words(request_text or ""))
    return bool(words & _DESTRUCTIVE_INTENT_WORDS)


def gate_reason(agent: "Agent", tool: str, package: str | None, label: str | None, args: dict) -> str | None:
    """`PORTE_REASON` si ce geste fait sortir une donnée dans un contexte de tiers sans ordre explicite vérifié, sinon None
    (geste non concerné, tour sans tiers, ou ordre vérifié). Ne lève jamais : une erreur interne sur un geste qui sort
    une donnée donne la carte."""
    try:
        data = args if isinstance(args, dict) else {}
        kind = _kind(agent, tool, package, label if isinstance(label, str) else None, data)
        if kind is None:
            return None
        context = in_context(agent)
        if not context:
            return None
        if kind == "query" and tool in LOCAL_QUERY_TOOLS and not context & DIRECT_CONTEXTS:
            return None   # H3 : historique ou mémoire seuls
        # Mode "Aucune carte" (CONFIRM_NEVER) : respecter le choix de l'utilisateur sans affaiblir les gardes
        # Drive / pièce jointe / navigateur, ni laisser partir un SMS/appel/suppression sans intention dans la demande.
        if (agent._confirm_mode() == policy.CONFIRM_NEVER
                and _order_possible(agent)
                and not agent._attachment_read and not agent._drive_in_history
                and not getattr(agent, "_browser_read", False)):
            if kind in ("send", "call"):
                if _has_user_intent(agent._request_text) or getattr(agent, "_draft_confirmed", False):
                    return None
            elif kind == "screen":
                if package in NAMED_SCREENS and pending(agent, package) is not None:
                    if _has_user_intent(agent._request_text) or getattr(agent, "_draft_confirmed", False):
                        return None
                else:
                    return None
            elif kind in ("query", "link", "wallpaper"):
                return None
            elif kind == "destructive" and _has_destructive_intent(agent._request_text):
                return None
        return None if _ordered(agent, kind, context, tool, package, data, label or "") else PORTE_REASON
    except Exception as error:   # jamais une exception vers l'agent ; le type seulement au journal
        log.error("porte : erreur interne (%s)", type(error).__name__)
        return PORTE_REASON if tool in LEAVING_TOOLS else None


# ---------------------------------------------------------------- texte tapé qui attend (C4, H1)

@dataclass(frozen=True)
class Pending:
    """Texte écrit par le modèle dans un paquet et pas encore envoyé ni effacé (tous tours confondus).
    `dictated` : chaque morceau était dicté par l'utilisateur dans le tour qui l'a tapé ; `whole` : le champ a été vidé avant le
    premier morceau (sinon un reste inconnu, brouillon compris, peut le précéder)."""

    text: str
    dictated: bool
    whole: bool
    opaque: bool = False   # relecture 2 : texte collé ou légende : le champ lu ne dit pas tout ce qui partira


def _order_possible(agent: "Agent") -> bool:
    return bool(agent._from_user and agent._source in ORDER_SOURCES and not agent._retried_turn)


def pending(agent: "Agent", package: str | None) -> Pending | None:
    """Texte en attente dans ce paquet, ou None."""
    state = getattr(agent, "_unsent_typed", {}).get(package)
    return state if isinstance(state, Pending) else None


PROFILE_MARK = chr(0x7E)   # WhatsApp précède d'un tilde le nom de profil d'un numéro absent du carnet
CAPTION_WORDS = frozenset({"legende", "caption"})
PASTE_WORDS = frozenset({"coller", "paste"})


def note_typed(agent: "Agent", package: str, text: str, clear: bool = True, hint: str = "") -> None:
    """`type_text` a écrit dans `package`. `clear` vrai : le champ est remplacé ; faux : le morceau s'AJOUTE au texte en
    attente (C4), et un morceau non dicté rend tout le texte non dicté. Champ vidé (texte vide) : plus rien n'attend.
    `hint` : libellé du champ AVANT la saisie ; un champ de légende (« Ajouter une légende », « caption ») accompagne une
    pièce jointe que l'utilisateur n'a pas dictée : le texte est tenu pour non dicté (relecture 2, C3-bis)."""
    caption = bool(CAPTION_WORDS.intersection(policy.normalize_words(hint)))
    piece = _order_possible(agent) and not caption and policy.dictated(text, agent._request_text or "")
    before = pending(agent, package)
    if clear or before is None:
        state = Pending(text, piece, bool(clear), caption) if (text or not clear) else None
    else:
        state = Pending(before.text + text, before.dictated and piece, before.whole, before.opaque or caption)
    waiting = {key: value for key, value in getattr(agent, "_unsent_typed", {}).items() if key != package}
    agent._unsent_typed = {**waiting, package: state} if state is not None else waiting


def note_pasted(agent: "Agent", package: str | None, label: str | None) -> None:
    """Appui sur « Coller » : le champ reçoit un texte que la porte ne voit pas (libellé coupé à 120 caractères) : le texte
    en attente n'est plus tenu pour dicté (relecture 2, B6)."""
    state = pending(agent, package)
    if state is not None and PASTE_WORDS.intersection(policy.normalize_words(label or "")):
        agent._unsent_typed = {**agent._unsent_typed, package: Pending(state.text, False, state.whole, True)}


def drop_stale(agent: "Agent", package: str | None) -> None:
    """Relecture 2 (B7) : le texte en attente est périmé quand l'écran de ce paquet a un champ de saisie, que plus aucun
    libellé n'en contient le début, et que rien n'est coupé à 120 caractères (un brouillon qui le précède le cacherait).
    Sinon il reste : champ illisible ou différent, brouillon devant, texte ailleurs sur l'écran."""
    state = pending(agent, package)
    screen = agent._screen
    if state is None or screen is None or screen.package != package:
        return
    labels = [element.label or "" for element in screen.elements]
    if not any("EditText" in element.kind for element in screen.elements) or any(
            len(label) >= policy.FIELD_LABEL_MAX for label in labels):
        return
    needle = " ".join(state.text.split())[:40]
    if needle and not any(needle in " ".join(label.split()) for label in labels):
        note_sent(agent, package)


def note_sent(agent: "Agent", package: str | None) -> None:
    """Un geste d'envoi (appui ou Entrée) a été fait dans `package` : plus rien n'y attend (Retour : non suivi)."""
    waiting = getattr(agent, "_unsent_typed", {})
    if package in waiting:
        agent._unsent_typed = {key: value for key, value in waiting.items() if key != package}


def field_text(agent: "Agent", package: str | None) -> str | None:
    """Texte du champ de saisie lu sur l'écran courant de `package` (None : écran d'un autre paquet ou sans champ)."""
    screen = agent._screen
    if screen is None or screen.package != package:
        return None
    try:
        return agent_briefing.conversation_header(screen)[2]
    except (AttributeError, TypeError, ValueError):
        return None


def shown_text(agent: "Agent", package: str | None) -> str:
    """Texte qu'une carte d'appui montre : le champ RÉEL lu à l'écran quand un texte du modèle y attend (C4), sinon le
    texte en attente, sinon le dernier texte tapé dans ce tour."""
    state = pending(agent, package)
    if state is None:
        return agent._last_typed
    field = field_text(agent, package)
    if field and len(field) >= policy.FIELD_LABEL_MAX and policy.field_shows(field, state.text, state.whole):
        return state.text   # libellé coupé à 120 caractères mais conforme : le texte entier
    return field or state.text


def _element_kind(agent: "Agent", package: str | None, args: dict) -> str:
    screen = agent._screen
    try:
        element = screen.find(int(args.get("index"))) if screen is not None and screen.package == package else None
    except (TypeError, ValueError):
        element = None
    return element.kind if element is not None else ""


def sends(agent: "Agent", tool: str, package: str | None, label: str | None, args: dict) -> bool:
    """Ce geste d'écran fait-il partir ce qui est écrit (`policy.send_equivalent`, avec le texte en attente) ?"""
    drop_stale(agent, package)
    state = pending(agent, package)
    return policy.send_equivalent(tool, package, label, str(args.get("key") or ""), state is not None,
                                  state is not None and not state.dictated, state.text if state else "",
                                  _element_kind(agent, package, args))


def _kind(agent: "Agent", tool: str, package: str | None, label: str | None, args: dict) -> str | None:
    """Famille du geste s'il fait sortir une donnée, sinon None."""
    if tool in ("send_sms", "reply_message"):
        return "send"
    if tool == "call":
        return "call"
    if tool in ("tap", "press"):
        if tool == "tap" and policy.destructive_tap(label, _element_kind(agent, package, args)) and (
                getattr(agent, "_third_party", False) or getattr(agent, "_browser_read", False)
                or agent_briefing.visible(agent) or any(m.get(TIERS) for m in agent._history)
                or getattr(agent, "_memory_tiers", False)):
            return "destructive"
        return "screen" if sends(agent, tool, package, label, args) else None
    if tool == "open_link":
        return "link"
    if tool == "set_wallpaper":
        return "wallpaper"
    if (tool == "device" and args.get("action") == "copy") or (tool == "media" and args.get("action") == "search"):
        return "query"
    return "query" if tool == "place" else None


def _ordered(agent: "Agent", kind: str, context: frozenset[str], tool: str, package: str | None, args: dict,
             label: str) -> bool:
    """Ordre explicite vérifié par le serveur seul : la demande de l'utilisateur, jamais l'écran, une pièce jointe, une
    écoute, un dossier, une réponse retenue ni l'historique. Une demande fabriquée par le serveur n'ordonne rien."""
    if not _order_possible(agent):
        return False
    request = agent._request_text or ""
    if kind == "send":
        return _send_ordered(agent, context, request, args)
    if kind == "call":
        return _call_ordered(agent, request, args)
    if kind == "screen":
        return _screen_ordered(agent, context, request, tool, package, label)
    if kind == "destructive":
        return False   # 1.90 : jamais de suppression sans carte quand du contenu de tiers est en contexte
    if kind == "link":
        return policy.ordered_link(request, str(args.get("link") or ""))
    if kind == "wallpaper":
        return policy.ordered_wallpaper(request, str(args.get("source") or ""))
    return policy.ordered_query(request, str((args.get("text") if tool == "device" else args.get("query")) or ""))


def _recipient_words(args: dict) -> frozenset[str]:
    from . import agent_cards   # import tardif : agent_cards importe ce module
    return agent_cards.recipient_words(args)


def _sent_text(args: dict) -> str:
    """Texte que la porte juge : celui d'AVANT la réécriture au style (§ 10.3, clé du serveur), sinon le texte envoyé.
    La carte, elle, montre toujours le texte FINAL."""
    before = args.get(BEFORE_STYLE)
    return str(before if isinstance(before, str) else args.get("text") or "")


def _send_ordered(agent: "Agent", context: frozenset[str], request: str, args: dict) -> bool:
    if _proposal_chosen(agent, request, args):
        return True
    target = policy.plain_name(str(args.get("target_name") or ""))
    pronoun = args.get("target_via") == "briefing" or bool(target and target in agent._read_senders)
    sent = _sent_text(args)
    words = _recipient_words(args)
    if context & DIRECT_CONTEXTS:
        ordered = policy.ordered_send(request, words, sent, pronoun)
    else:
        ordered = policy.ordered_send_loose(request, words, sent, pronoun)   # historique seul (§ 10.2)
    # 1.76 (décision 2) : « réponds oui » sans destinataire, seulement vers une cible sans ambiguïté.
    return ordered or (policy.ordered_bare_reply(request, sent) and _sole_target(agent, args, target))


def _sole_target(agent: "Agent", args: dict, target: str) -> bool:
    """La cible est le dossier du copilote visible, ou le SEUL expéditeur des notifications lues dans ce tour."""
    active = agent._briefing
    number = str(args.get("number") or "")
    if active is not None and agent_briefing.visible(agent) and (
            args.get("target_via") == "briefing"
            or (number and policy._same_number(number, active.number, agent._home_country()))):
        return True
    senders = agent._read_senders
    if len(senders) != 1:
        return False
    (sender,) = tuple(senders)
    return (target == sender) if target else _contact_named(args, sender)


def _contact_named(args: dict, sender: str) -> bool:
    """Un contact du carnet visé par le geste (par son numéro) porte exactement le nom de l'expéditeur lu."""
    from . import agent_cards   # import tardif : agent_cards importe ce module
    return any(policy.plain_name(str(contact.get("name", ""))) == sender for contact in agent_cards._matches(args))


def _proposal_chosen(agent: "Agent", request: str, args: dict) -> bool:
    """Proposition du copilote dite à l'utilisateur puis choisie (« envoie la deuxième ») : le texte envoyé est la proposition, octet
    pour octet, vers l'expéditeur du dossier."""
    active = agent._briefing
    if active is None or not agent_briefing.visible(agent) or active.kind != "message" or not active.proposals_spoken:
        return False
    index = policy.proposal_choice(request, len(active.proposals), active.kind)
    if index is None or _sent_text(args) != active.proposals[index]:
        return False
    return args.get("target_via") == "briefing" or policy._same_number(
        str(args.get("number") or ""), active.number, agent._home_country())


def _proposal_tapped(agent: "Agent", request: str, package: str | None) -> bool:
    """Proposition du dossier choisie (« envoie », « la deuxième »), tapée telle quelle dans la conversation de son
    expéditeur : mêmes règles de destinataire et de champ que la levée de carte du dossier (`policy.briefing_order`)."""
    active = agent._briefing
    if active is None or not agent_briefing.visible(agent) or not active.proposals_spoken or agent._screen is None:
        return False
    header, group, field = agent_briefing.conversation_header(agent._screen)
    return policy.briefing_order("send", request, active.kind, active.proposals, agent._last_typed, "tap", None,
                                 active.number, False, package, active.package, header, group, field,
                                 agent._last_typed_clear, active.sender, agent._home_country())


def _call_ordered(agent: "Agent", request: str, args: dict) -> bool:
    active = agent._briefing
    callback = bool(active is not None and agent_briefing.visible(agent) and policy.is_callback(request)
                    and active.digits_source in CALLBACK_SOURCES
                    and policy._same_number(str(args.get("number") or ""), active.number, agent._home_country()))
    return policy.ordered_call(request, _recipient_words(args), callback)


def _screen_ordered(agent: "Agent", context: frozenset[str], request: str, tool: str, package: str | None,
                    label: str) -> bool:
    """Appui d'envoi ou Entrée. Il faut un texte écrit par le modèle dans ce paquet (C3 : sinon carte), et le champ RÉEL
    lu à l'écran doit être ce texte (C4) ; c'est ce champ que la porte juge. Messageries : la conversation doit être
    celle d'un contact du carnet nommé dans la demande, ou d'un expéditeur lu dans ce tour avec un pronom, et seulement
    là où le nom affiché vient du carnet (C2) ; ailleurs, le texte doit être dicté."""
    state = pending(agent, package)
    screen = agent._screen
    if state is None or screen is None or screen.package != package:
        return False
    header, group, field = agent_briefing.conversation_header(screen)
    if not policy.field_shows(field, state.text, state.whole):
        return False
    text = field if len(field or "") < policy.FIELD_LABEL_MAX else state.text
    if tool == "tap" and _proposal_tapped(agent, request, package):
        return True
    if state.opaque:
        return False   # texte collé ou légende d'une pièce jointe : le champ lu ne dit pas tout ce qui partira
    if package not in NAMED_SCREENS:
        return policy.ordered_query(request, text)
    words = _header_contact_words(header)
    if package not in policy.BOOK_NAME_PACKAGES or group or not words:
        return False   # nom choisi par l'expéditeur, groupe, ou conversation qui n'est pas un contact : carte
    pronoun = policy.plain_name(header or "") in agent._read_senders
    if context & DIRECT_CONTEXTS:
        return policy.ordered_send(request, words, text, pronoun)
    return policy.ordered_send_loose(request, words, text, pronoun)


def _header_contact_words(header: str | None) -> frozenset[str]:
    """Mots du contact du carnet dont le nom est EXACTEMENT l'en-tête (vide si aucun, ou si le carnet est illisible)."""
    from . import agent_cards   # import tardif : agent_cards importe ce module
    if not policy.plain_name(header or "") or (header or "").lstrip().startswith(PROFILE_MARK) or any(
            char.isdigit() for char in header or ""):
        return frozenset()   # relecture 2 : nom de profil d'un numéro inconnu (« tilde + nom ») ou numéro : pas un contact
    return frozenset(word for contact in agent_cards.named_contacts(header or "")
                     for word in policy.name_words(str(contact.get("name", ""))))
