"""Outils `reply_message` et `screenshot_share` de l'agent (lot 1.17, notes internes §1 à §3).

Ce module prolonge `Agent` (il reçoit l'agent en paramètre et se sert de sa carte d'accord `_gate` / `_confirm`) sans
l'importer. Rien ici ne déverrouille le téléphone, n'accorde une autorisation ni ne lance d'activité : une réponse part
par l'action « Répondre » de la notification (tâche `reply` de la boîte d'envoi, exécutée par l'app), sinon par SMS,
sinon elle est retenue (verrouillé) ou rendue au modèle comme consigne de gestes (déverrouillé).

Journaux : ids, types, statuts, paquets ; jamais le texte d'une réponse ni les clés de notification.
"""
from __future__ import annotations

import logging
import re
import secrets
import time
from dataclasses import dataclass
from typing import TYPE_CHECKING, Callable

from .agent_prompt import agent_lang
from .i18n import tr
from . import agent_briefing, agent_style, copilot_rules, lock_check, outbox, people, phone, policy, reply_route

if TYPE_CHECKING:
    from .agent import Agent

log = logging.getLogger("clovis.reply")

SMS_PACKAGE = copilot_rules.GOOGLE_MESSAGES
SYSTEM_UI = "com.android.systemui"
APPROVED_S = 120.0
CAPTURE_DELETE_AFTER_S = 60.0
CAPTURE_LIFE_S = 600.0
CAPTURE_NAME = re.compile(r"clovis-capture-\d{8}-\d{6}\.png")
# Pendant une capture active, un appui « Envoyer » dans l'une de ces applis lève la carte de la capture.
CAPTURE_GUARDED_PACKAGES = policy.MESSAGING_PACKAGES | copilot_rules.DEFAULT_APPS
ON = "on"

LOCKED_CAPTURE = "Déverrouillez le téléphone, puis redemandez la capture."
SELF_CAPTURE = ("La page Clovis est au premier plan : la capture la montrerait elle. Ouvrez l'écran à capturer, puis "
                "redemandez par le mot d'éveil.")
PORTAL_TOO_OLD ="Le Portal ne sait pas faire de capture : mettez-le à jour."
APP_TOO_OLD = "Cette version de l'app Clovis ne sait pas encore faire de capture : mettez l'app Clovis à jour."
NO_APP = "L'app Clovis ne répond pas : la capture n'a pas été enregistrée dans la galerie."
NOT_SAVED = "La capture n'a pas pu être enregistrée dans la galerie."
HELD_SPOKEN = ("Je ne peux pas répondre dans %s sans déverrouillage. Votre réponse est prête : je l'enverrai quand "
               "vous aurez déverrouillé.")
UNCERTAIN_SPOKEN = "Je n'ai pas la confirmation de l'envoi à %s. Vérifiez dans %s."
SENT_SPOKEN = "Message envoyé à %s."
EXPIRED_SPOKEN = "Votre réponse à %s n'a pas été envoyée."
ERASED_SPOKEN = "D'accord, votre réponse à %s est effacée."
HELD_CARD = "Envoyer votre réponse à %s dans %s : « %s »"
REPLY_CARD = "Répondre à %s%s dans %s : « %s »"
# Relecture M2 : hors messageries au carnet, un nom affiché égal à un nom du carnet n'est pas ce contact.
NOT_A_CONTACT = " (nom affiché par l'appli, pas dans vos contacts)"
HELD_REQUEST = "Envoie maintenant à %s dans %s la réponse retenue (accord déjà donné). %s"
CAPTURE_CARD = "Envoyer la capture d'écran à %s dans %s"


@dataclass(frozen=True)
class ApprovedSend:
    """Accord déjà donné pour CE texte à CETTE personne dans CETTE appli : l'appui « Envoyer » suivant passe sans 2e carte
    (une fois), seulement si l'écran montre la conversation de `name` et un champ qui contient `text` (relecture H2)."""

    package: str
    text: str
    at: float
    name: str = ""


@dataclass(frozen=True)
class CaptureShare:
    """Capture enregistrée dans la galerie et en cours d'envoi : tout appui « Envoyer » dans `package` a sa carte."""

    package: str
    name: str
    file_name: str
    saved_at: float


class ReplyDesk:
    """État partagé du lot 1.17 : boîte d'envoi, verrouillage, réponses retenues, index des messages reçus."""

    def __init__(self, clock: Callable[[], float] = time.time, people_store: people.People | None = None,
                 book: Callable[[], list[dict]] | None = None) -> None:
        self.clock = clock
        self.lock = outbox.DeviceLock(clock)
        self.outbox = outbox.Outbox(clock, lock_state=self.lock)
        self.held = outbox.HeldReplies(clock)
        self.recent = reply_route.RecentIndex()
        self.people = people_store
        self._book = book

    def set_book(self, book: Callable[[], list[dict]] | None) -> None:
        self._book = book

    def book(self) -> list[dict]:
        """Carnet : cache du copilote s'il existe, sinon Termux (fil de l'agent) ; [] si illisible."""
        try:
            cached = self._book() if self._book is not None else []
            return list(cached) if cached else phone.contacts()
        except (phone.PhoneError, OSError, ValueError):
            return []

    def people_channels(self) -> dict[str, dict[str, str]]:
        if self.people is None:
            return {}
        try:
            return self.people.channels_map()
        except Exception as error:  # le fichier des personnes ne doit jamais bloquer une réponse
            log.warning("réponse : canaux des personnes illisibles (%s)", type(error).__name__)
            return {}

    def touch(self, target: reply_route.ReplyTarget, book: list[dict]) -> None:
        if self.people is None or not target.package:
            return
        try:
            identity = people.resolve(target.name, target.number, target.package, book or None)
            self.people.touch_channel(identity, label_of(target.package))
        except Exception as error:
            log.warning("réponse : canal non daté (%s)", type(error).__name__)


def label_of(package: str) -> str:
    return copilot_rules.APP_LABELS.get(package, package.rsplit(".", 1)[-1].capitalize() if package else "l'appli")


def _on(config: dict, key: str) -> bool:
    return policy.setting(config, key) == ON


# ---------------------------------------------------------------- destinataire

def _briefing_target(agent: "Agent", name: str, app: str) -> reply_route.ReplyTarget | None:
    """Le dossier copilote vivant, si `name` est vide ou désigne son expéditeur (et que l'appli nommée est la sienne)."""
    active = agent._briefing if agent_briefing.visible(agent) else None   # 1.57 (M3) : masqué = pas de dossier
    if active is None or active.kind != "message":
        return None
    wanted, sender = policy.plain_name(name), policy.plain_name(active.sender)
    if wanted and sender and wanted not in (sender, sender.split()[0]):
        return None
    if app.strip() and reply_route.app_package(app) not in (None, active.package):
        return None
    return reply_route.ReplyTarget(name=active.sender, person_id="briefing:" + active.briefing_id,
                                   package=active.package, keys=tuple(active.reply_keys)[:outbox.MAX_KEYS],
                                   number=active.number, via="briefing")


def _target(agent: "Agent", name: str, app: str, book: list[dict]) -> reply_route.ReplyTarget:
    found = _briefing_target(agent, name, app)
    if found is not None:
        return found
    if not name.strip():
        return reply_route.ReplyTarget(question="À qui dois-je répondre ?")
    config, desk = agent._get_config(), agent.desk
    return reply_route.choose_channel(name, app, desk.recent, desk.people_channels(), book, desk.clock(),
                                      policy.setting(config, "reply_channel_hours"),
                                      auto=_on(config, "reply_auto_channel"))


def _ask(target: reply_route.ReplyTarget) -> str:
    return ("Rien n'est envoyé. Pose seulement cette question à l'utilisateur, puis attends sa réponse : « %s »"
            % target.question)


# ---------------------------------------------------------------- reply_message

def reply_message(agent: "Agent", args: dict, token: str) -> str:
    text = str(args.get("text") or "").strip()[:outbox.MAX_TEXT]
    if not text:
        return "Erreur : texte de la réponse vide."
    book = agent.desk.book()
    target = _target(agent, str(args.get("name") or ""), str(args.get("app") or ""), book)
    if target.question:
        return _ask(target)
    text = _chosen_proposal(agent, target) or text   # « envoie la deuxième » : le texte part tel que le serveur l'a gardé
    prep = agent_style.prepare(agent, target.name, target.number, target.package, text, book)   # 1.35 : style
    if prep.ask:
        return prep.ask   # NEED_REGISTER : rien n'est envoyé, aucune carte
    final = prep.text[:outbox.MAX_TEXT]
    # § 10.3 : la porte juge le texte AVANT réécriture de style (`_before_style` = `text`) ; la carte et les règles
    # d'avant (dossier, ordre cité) voient le texte FINAL (`final`), comme en 1.73.
    refusal = _gate(agent, target, final, {**args, "text": final, policy.BEFORE_STYLE: text})
    if refusal:
        return refusal
    return _send(agent, target, final, str(args.get("order_quote") or ""), book, prep)


def _chosen_proposal(agent: "Agent", target: reply_route.ReplyTarget) -> str:
    """Texte de la proposition du dossier que l'utilisateur vient de choisir par son numéro (copie du serveur), sinon vide.

    Seulement pour une réponse au dossier visible ; quel que soit le texte écrit par le modèle."""
    active = agent._briefing
    if target.via != "briefing" or active is None or not agent_briefing.visible(agent):
        return ""
    choice = policy.proposal_choice(agent._request_text, len(active.proposals), active.kind)
    return active.proposals[choice][:outbox.MAX_TEXT] if choice is not None else ""


def _gate(agent: "Agent", target: reply_route.ReplyTarget, text: str, args: dict) -> str | None:
    """Même accord pour toute réponse : outil `reply_message`, destinataire posé par le SERVEUR (après les clés du
    modèle). SMS : règles de send_sms ; autre appli : même condition de destinataire (contact connu non surtaxé),
    sinon carte. `text` : texte final montré sur la carte ; `args["text"]` : texte contrôlé par la porte."""
    from . import agent_cards   # import tardif : agent_cards importe ce module
    number = (" (%s)" % target.number) if target.number else ""
    app = label_of(target.package)
    linked = name_is_contact(agent, target)
    summary = REPLY_CARD % (target.name + ("" if linked else NOT_A_CONTACT), number, app, text)
    disk = agent_cards.masked_summary(summary, text, target.number)   # journal : ni le texte ni le numéro
    # M2 : un nom non relié au carnet n'est jamais passé comme nom de destinataire : contact inconnu, donc carte.
    asked = {**args, "number": target.number, "target_name": target.name if linked else "", "target_via": target.via}
    if not linked:
        asked.pop("user_ordered", None)   # cible inconnue : un ordre cité du modèle ne dispense jamais de la carte
    if target.package == SMS_PACKAGE:
        reason = policy.needs_confirmation("reply_message") or "SMS"
    else:
        reason = policy.needs_confirmation("tap", target.package, "Envoyer") or "envoi d'un message"
    return agent._gate(reason, summary, "reply_message", target.package, None, asked, disk_summary=disk)


def name_is_contact(agent: "Agent", target: reply_route.ReplyTarget) -> bool:
    """Relecture M2 : le nom de la cible désigne-t-il vraiment le contact du carnet qui porte ce nom ? Oui par SMS et
    dans les messageries où le nom affiché vient du carnet (`policy.BOOK_NAME_PACKAGES`) ; ailleurs (Telegram, Signal,
    Messenger…), seulement si le numéro DU MESSAGE (`target.number`, jamais recopié du carnet : `reply_route`) est celui
    d'un contact. Un canal connu de la personne (`people_channels`) ne suffit plus (relecture 2, M2-bis)."""
    if target.package == SMS_PACKAGE or target.package in policy.BOOK_NAME_PACKAGES:
        return True
    digits = re.sub(r"\D", "", target.number or "")[-9:]
    return len(digits) >= 6 and any(re.sub(r"\D", "", str(c.get("number", "")))[-9:] == digits
                                    for c in agent.desk.book() if isinstance(c, dict))


def _by_notification(agent: "Agent", package: str, keys: tuple[str, ...], text: str, voice_checked: bool = True) -> str:
    """Tâche `reply` et attente de son sort (TAKE_S + RESULT_S au plus) ; `disabled` si elle n'a pas lieu d'être.

    `voice_checked` faux (demande hors dossier copilote, donc sans « parle » vérifié) : téléphone verrouillé, rien ne
    part par la notification (comme en 1.16 : la réponse est retenue jusqu'au déverrouillage)."""
    config, box = agent._get_config(), agent.desk.outbox
    if not voice_checked and agent.desk.lock.locked is True:
        return outbox.DISABLED
    if (not keys or not _on(config, "reply_when_locked")
            or policy.copilot_mode(config.get("copilot")) != policy.COPILOT_ON or not box.watcher_alive()):
        return outbox.DISABLED
    job = box.add_reply(package, keys, text)
    status = box.wait_outcome(job)
    log.info("réponse : tâche %s -> %s (%s)", job, status, package)
    return status


def _send(agent: "Agent", target: reply_route.ReplyTarget, text: str, quote: str, book: list[dict],
          prep: agent_style.Prepared | None = None) -> str:
    agent_style.note_typed(agent, target.package, text)   # marqué AVANT l'envoi : même incertain, jamais récolté
    status = _by_notification(agent, target.package, target.keys, text, voice_checked=target.via == "briefing")
    app = label_of(target.package)
    if status == "sent":
        _succeeded(agent, target, book, prep)
        return "Message envoyé à %s par la notification. Dis seulement : « %s »" % (target.name, tr("reply_sent", agent_lang(agent), name=target.name))
    if status in (outbox.UNKNOWN, "error"):
        spoken = tr("reply_uncertain", agent_lang(agent), name=target.name, app=app)
        return "Envoi incertain : ne réessaie pas. Dis seulement : « %s »" % spoken
    if target.package == SMS_PACKAGE and target.number:
        try:
            phone.send_sms(target.number, text)
            _succeeded(agent, target, book, prep)
            return "SMS envoyé à %s. Dis seulement : « %s »" % (target.name, tr("reply_sent", agent_lang(agent), name=target.name))
        except phone.PhoneError as error:
            if getattr(error, "code", "") != "permission":
                raise
            log.info("réponse : send_sms indisponible (%s), bascule sur l'écran Messages", getattr(error, "need", ""))
    if _on(agent._get_config(), "reply_when_locked") and agent.desk.lock.locked is True and not _really_unlocked(agent):
        return _hold(agent, target, text, quote)
    agent._approved = ApprovedSend(target.package, text, agent.desk.clock(), target.name)
    return gestures_instruction(target, text if prep is not None and prep.restyled else "")


def note_unlocked(agent: "Agent", screen: object, since: float | None = None) -> None:
    """Un écran vient d'être lu par le pont (il refuse la lecture quand le téléphone est verrouillé) : si le serveur
    se croyait verrouillé, il lève le verrou. Ne prouvent rien : l'écran du système (clavier de verrouillage, volet),
    un écran lu par l'ancien chemin (Portal : il lit aussi un écran verrouillé), un état posté par l'app PENDANT la
    lecture (`since` : instant pris avant la lecture)."""
    lock = agent.desk.lock
    if lock.locked is True and lock_check.lift_by_screen(lock, screen, lock.stamp() if since is None else since):
        log.info("verrou : levé (écran lisible)")


def _really_unlocked(agent: "Agent") -> bool:
    """Demande l'état RÉEL à l'app avant de retenir une réponse. Seul un écran rendu lève le verrou : erreur, délai,
    réponse vide ou inattendue = on garde le verrou (et on retient)."""
    since = agent.desk.lock.stamp()
    try:
        screen = phone.read_screen(agent._get_config().get("portal_token", ""))
    except Exception:  # noqa: BLE001 - toute réponse non positive garde le verrou
        return False
    note_unlocked(agent, screen, since)
    return agent.desk.lock.locked is False


def gestures_instruction(target: reply_route.ReplyTarget, text: str = "") -> str:
    """Consigne de gestes. `text` (1.35) : texte réécrit à taper tel quel (sinon le modèle retaperait le sien)."""
    app = label_of(target.package)
    exact = " Texte exact à taper : « %s »." % text if text else ""
    return ("Pas d'envoi possible par la notification. Envoie à l'écran : open_app « %s », ouvre la conversation de %s "
            "(pas un groupe), type_text du texte exact de la réponse avec clear vrai, puis tap sur Envoyer (l'accord "
            "est déjà donné). Si l'écran de verrouillage s'affiche, dis qu'il faut déverrouiller.%s" % (
                app, target.name, exact))


def _hold(agent: "Agent", target: reply_route.ReplyTarget, text: str, quote: str) -> str:
    held = outbox.HeldReply("h" + secrets.token_hex(4), target.person_id or "?" + target.name, target.name,
                            target.package, target.keys, text, quote[:200], agent.desk.clock(), target.number)
    replaced = agent.desk.held.hold(held)
    log.info("réponse : retenue %s (%s%s)", held.id, target.package, ", remplace la précédente" if replaced else "")
    spoken = HELD_SPOKEN % label_of(target.package)
    if replaced:
        spoken += " Elle remplace votre réponse précédente à %s." % target.name
    return "Réponse retenue, rien n'est parti. Dis seulement : « %s »" % spoken


def _succeeded(agent: "Agent", target: reply_route.ReplyTarget, book: list[dict],
               prep: agent_style.Prepared | None = None) -> None:
    agent.desk.touch(target, book)
    if prep is not None:
        agent_style.after_send(agent, target.package, prep)   # 1.35 : SMS de Clovis non récolté, texte dicté gardé
    active, hook = agent._briefing, agent._on_briefing_reply
    if hook is None or active is None or target.via != "briefing" or not agent._briefing_alive():
        return
    try:
        hook(active.briefing_id)
    except Exception as error:  # le copilote ne doit jamais faire échouer un envoi déjà fait
        log.error("copilote : signal de réponse en échec (%s)", type(error).__name__)


# ---------------------------------------------------------------- appui « Envoyer » : capture et accord déjà donné

def _same_typed(a: str, b: str) -> bool:
    if a == b:
        return True
    na = " ".join(str(a or "").replace("’", "'").replace("‘", "'").split())
    nb = " ".join(str(b or "").replace("’", "'").replace("‘", "'").split())
    return bool(na and na == nb)


def tap_override(agent: "Agent", package: str, label: str) -> str | None:
    """Avant un appui : None = règles habituelles ; "" = appui libre (accord déjà donné) ; sinon le refus.

    Pendant une capture active, l'appui « Envoyer » de l'appli cible, ou de toute messagerie (le modèle peut changer
    d'appli), lève TOUJOURS sa carte (même en `never`)."""
    if not policy.SEND_LABEL_WORDS & set(policy.normalize_words(label or "")):
        return None
    now = agent.desk.clock()
    capture = agent._capture
    if (capture is not None and now - capture.saved_at < CAPTURE_LIFE_S
            and (package == capture.package or package in CAPTURE_GUARDED_PACKAGES)):
        refusal = agent._confirm("envoi d'une capture d'écran", CAPTURE_CARD % (capture.name, label_of(package)))
        return refusal or ""
    approved = agent._approved
    if (approved is not None and approved.package == package and now - approved.at < APPROVED_S
            and _same_typed(agent._last_typed, approved.text) and _approved_screen(agent, approved)):
        agent._approved = None   # un seul usage
        agent._emit("auto", {"summary": "Envoyer la réponse dans %s" % label_of(package), "reason": "accord déjà donné"})
        return ""
    return None


def enter_override(agent: "Agent", package: str) -> str | None:
    """Avant press('enter') : honore aussi l'accord déjà donné (évite une 2e carte quand le modèle valide par Entrée)."""
    now = agent.desk.clock()
    approved = agent._approved
    if (approved is not None and approved.package == package and now - approved.at < APPROVED_S
            and _same_typed(agent._last_typed, approved.text) and _approved_screen(agent, approved)):
        agent._approved = None
        agent._emit("auto", {"summary": "Envoyer la réponse dans %s" % label_of(package), "reason": "accord déjà donné"})
        return ""
    return None


def _header_matches(header: str, approved_name: str) -> bool:
    h = policy.plain_name(header or "")
    a = policy.plain_name(approved_name or "")
    if not h or not a:
        return False
    if h == a:
        return True
    hw, aw = h.split(), a.split()
    return bool(hw and aw and (hw[0] == aw[0] or h in a or a in h))


def _approved_screen(agent: "Agent", approved: ApprovedSend) -> bool:
    """Relecture H2 : l'écran lu avant l'appui montre la conversation de la personne de l'accord (en-tête correspondant
    à son nom, pas un groupe) et un champ de saisie qui contient exactement le texte accordé. Sinon : chemin normal (porte)."""
    screen = agent._screen
    if screen is None or screen.package != approved.package or not policy.plain_name(approved.name):
        return False
    header, group, field = agent_briefing.conversation_header(screen)
    return (not group and _header_matches(header or "", approved.name)
            and policy.field_shows(field, approved.text, agent._last_typed_clear))


# ---------------------------------------------------------------- screenshot_share

def capture_name(moment: float) -> str:
    return time.strftime("clovis-capture-%Y%m%d-%H%M%S.png", time.localtime(moment))


def too_old_message() -> str:
    """Capture absente (404) : en mode `app`, c'est l'app Clovis qu'il faut mettre à jour (route absente du pont,
    puis Portal trop ancien) ; en mode `termux`, le Portal."""
    return APP_TOO_OLD if phone.backend() == policy.PHONE_APP else PORTAL_TOO_OLD


def screenshot_share(agent: "Agent", args: dict, token: str) -> str:
    desk = agent.desk
    if desk.lock.locked is True:
        return LOCKED_CAPTURE
    screen = phone.read_screen(token)
    if policy.is_blocked(screen.package):
        return "Erreur : app protégée (%s) : Clovis n'en fait pas de capture." % screen.package
    if screen.package == SYSTEM_UI:
        return LOCKED_CAPTURE
    if screen.package in policy.SELF_PACKAGES:
        return SELF_CAPTURE
    target = _target(agent, str(args.get("name") or ""), str(args.get("app") or ""), desk.book())
    if target.question:
        return _ask(target)
    if not desk.outbox.watcher_alive():
        return NO_APP
    try:
        image = phone.screenshot(token)
    except phone.PortalNotFound:
        return too_old_message()
    saved_at = desk.clock()
    name = capture_name(saved_at)
    job = desk.outbox.add_save_image(image, name)
    del image
    status = desk.outbox.wait_outcome(job)
    log.info("capture : tâche %s -> %s", job, status)
    if status == outbox.UNKNOWN:
        desk.outbox.add_delete_image(name, saved_at + CAPTURE_DELETE_AFTER_S)
    if status != "saved":
        return NOT_SAVED
    agent._capture = CaptureShare(target.package, target.name, name, saved_at)
    return capture_instruction(target, name)


def capture_instruction(target: reply_route.ReplyTarget, file_name: str) -> str:
    app = label_of(target.package)
    digits = re.sub(r"\D", "", target.number or "")
    international = (target.number or "").strip().startswith(("+", "00"))
    if target.package in copilot_rules.WHATSAPP_PACKAGES and digits and international:
        opening = "open_link https://wa.me/%s" % digits.lstrip("0")
    else:
        opening = "open_app « %s », puis ouvre la conversation de %s (pas un groupe)" % (app, target.name)
    return ("Capture enregistrée dans la galerie (dossier Clovis, image %s). Pour l'envoyer à %s dans %s : %s ; "
            "appuie sur la pièce jointe (trombone ou +), choisis Galerie, la première image, puis Envoyer. L'appui sur "
            "Envoyer demandera l'accord de l'utilisateur. Dis-lui aussi qu'un écran protégé par son appli (banque, "
            "vidéo, navigation privée) ressort noir sur la capture." % (file_name, target.name, app, opening))


# ---------------------------------------------------------------- fin de tour, déverrouillage

def end_of_turn(agent: "Agent"):
    """Fin d'un tour : effacement planifié de la capture, accord déjà donné oublié, réponses retenues annoncées puis
    proposées si le téléphone est déverrouillé. Rend la demande de gestes à mettre en tête de file, ou None."""
    capture, agent._capture = agent._capture, None
    agent._approved = None
    if capture is not None:
        agent.desk.outbox.add_delete_image(capture.file_name, capture.saved_at + CAPTURE_DELETE_AFTER_S)
    announce_expired(agent)
    if agent.desk.lock.locked is False and agent.desk.held.pending() and not agent._stop.is_set():
        return offer_held(agent)
    return None


def announce_expired(agent: "Agent") -> None:
    for held in agent.desk.held.expired():
        log.info("réponse : retenue %s expirée", held.id)
        agent._emit("reply", {"text": tr("reply_expired", agent_lang(agent), name=held.name), "expects_answer": False})


def offer_held(agent: "Agent"):
    """Carte pour chaque réponse retenue (téléphone déverrouillé). Rend la demande de gestes à exécuter ensuite
    (QueuedRequest) si une réponse acceptée ne peut partir que par l'écran, sinon None."""
    for held in agent.desk.held.pending():
        taken = agent.desk.held.take(held.id)   # retirée de la mémoire AVANT tout envoi
        if taken is None:
            continue
        from . import agent_cards   # import tardif : agent_cards importe ce module
        app = label_of(taken.package)
        summary = HELD_CARD % (taken.name, app, taken.text)
        if agent._confirm_mode() != policy.CONFIRM_NEVER:
            refusal = agent._confirm("réponse retenue", summary, agent_cards.masked_summary(summary, taken.text))
            if refusal is not None:
                if agent._abandon in ("sans_reponse", "remplacee"):   # pas de « non » : elle reste prête pour plus tard
                    agent.desk.held.hold(taken)
                    return None
                agent._emit("reply", {"text": tr("reply_erased", agent_lang(agent), name=taken.name), "expects_answer": False})
                continue
        follow = _send_held(agent, taken)
        if follow is not None:
            return follow
    return None


def _send_held(agent: "Agent", held: outbox.HeldReply):
    target = reply_route.ReplyTarget(name=held.name, person_id=held.person_id, package=held.package, keys=held.keys,
                                     number=held.number, via="held")
    status = _by_notification(agent, held.package, held.keys, held.text)
    book: list[dict] = []
    agent_style.note_typed(agent, held.package, held.text)   # 1.35 : un SMS de Clovis n'est jamais récolté
    if status == "sent":
        agent.desk.touch(target, book)
        agent._emit("reply", {"text": tr("reply_sent", agent_lang(agent), name=held.name), "expects_answer": False})
        return None
    if status in (outbox.UNKNOWN, "error"):
        agent._emit("reply", {"text": tr("reply_uncertain", agent_lang(agent), name=held.name, app=label_of(held.package)), "expects_answer": False})
        return None
    if held.package == SMS_PACKAGE and held.number:
        phone.send_sms(held.number, held.text)
        agent.desk.touch(target, book)
        agent._emit("reply", {"text": tr("reply_sent", agent_lang(agent), name=held.name), "expects_answer": False})
        return None
    agent._approved = ApprovedSend(held.package, held.text, agent.desk.clock(), held.name)
    # Le texte n'est PAS dans la demande : il part comme donnée (`data`), jamais comme ordre ; l'appui final est approuvé.
    request = HELD_REQUEST % (held.name, label_of(held.package), gestures_instruction(target))
    return agent.queued_request(request, "Envoi de la réponse retenue pour %s par l'écran" % held.name, data=held.text)
