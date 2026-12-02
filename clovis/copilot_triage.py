"""1.48 L1 et L2 : tri d'une poussée de notification AVANT tout appel au modèle, registre, avis sans modèle, rappels.

Fonctions qui reçoivent le copilote en premier argument (comme `agent_*`). Journaux : raisons, nombres et ids `n…` / `b…`
seulement ; jamais un titre, un texte ni un nom.
"""
from __future__ import annotations

import logging
from typing import TYPE_CHECKING

from . import copilot_rules, notif_levels, notif_triage, notif_ledger, policy

if TYPE_CHECKING:  # pragma: no cover
    from .copilot import Briefing, Copilot

log = logging.getLogger("clovis")

NOTICE_KIND = "notice"
NOTICE_TITLE_MAX = 120
HELD_MAX = 50


def messaging(package: str) -> bool:
    """Seules les messageries font un dossier analysé par le modèle (Discord et Outlook : jamais)."""
    return package in copilot_rules.DEFAULT_APPS and package not in copilot_rules.EXCLUDED_APPS


def _flags(cop: "Copilot", payload: dict, incoming: copilot_rules.Incoming, names: frozenset[str] | None,
           is_messaging: bool) -> notif_triage.Flags:
    package = payload["package"]
    sensitive = ""
    if cop._sensitive(incoming, names) or (not is_messaging and _loose_sensitive(incoming, names)):
        joined = "\n".join(incoming.texts)
        sensitive = "code_2fa" if policy.looks_sensitive_message("", joined, package, names) else "sensible"
    duplicate = bool(incoming.texts) and not incoming.own_last and cop.all_known(incoming)
    mail_unknown = False
    if package == copilot_rules.GMAIL and names is not None:
        mail_unknown = policy.plain_name(incoming.sender) not in names
    return notif_triage.Flags(
        blocked=policy.is_blocked(package), group=copilot_rules.push_is_group(payload, is_messaging),
        sensitive=sensitive, duplicate=duplicate, generic_title=copilot_rules.push_generic_title(payload),
        mail_unknown=mail_unknown, saver=bool(cop.power is not None and cop.power.saver))


def _loose_sensitive(incoming: copilot_rules.Incoming, names: frozenset[str] | None) -> bool:
    """Autre paquet que les messageries : le titre ET le texte comptent (un code, une banque)."""
    return any(policy.looks_sensitive_message(incoming.sender, text, incoming.package, names)
               for text in (incoming.sender, *incoming.texts))


def _note(cop: "Copilot", payload: dict, level: str, state: str, reason: str = "") -> str:
    if cop.ledger is None:
        return ""
    return cop.ledger.note(payload["key"], payload["package"], level, state, reason)


def push_posted(cop: "Copilot", payload: dict) -> None:
    """Une poussée `posted` : niveau, tri, puis dossier (messagerie), avis (autre paquet) ou rien. Rien ne part au
    modèle ici ; le dossier est analysé plus tard par le fil d'analyse seulement s'il passe tout le tri."""
    config = cop._get_config()
    package = payload["package"]
    replay = bool(payload.get("_replay"))
    level = notif_levels.level(config, package)
    is_messaging = messaging(package)
    now_ms, min_ms = int(cop._clock() * 1000), int((cop._started - 60) * 1000)
    incoming = copilot_rules.push_incoming(payload, min_ms, now_ms)
    checked = package in copilot_rules.NAME_CHECKED
    names = cop.cached_names() if checked else None
    google = bool(package == copilot_rules.GMAIL and cop.google_connected())
    early = notif_triage.decide(level, notif_triage.Flags(blocked=policy.is_blocked(package)), is_messaging)
    if early.action == notif_triage.DROP:
        cop.tally.count(early, replay)
        _note(cop, payload, level, notif_ledger.SORTED, early.reason)
        return
    if google:   # compte Google relié : `gmail.sync` range et trie ; aucun dossier par l'ancien chemin (décision 20)
        cop.tally.count(notif_triage.Verdict(notif_triage.NOTICE), replay)
        cop.request_gmail_sync()
        return
    retry = bool(payload.get("_book_retry"))   # rejouée après une relecture du carnet : on juge avec ce qu'on a
    if checked and names is None and not incoming.own_last and not retry:
        if cop.defer_for_book(payload, forced=False):   # poussée seule : pas de sondage derrière, le carnet est lu ici
            log.info("copilote : poussée remise en file après lecture du carnet (%s)", package)
            return
        log.info("copilote : poussée laissée au sondage (%s)", package)   # carnet jamais lu : le sondage juge
        return
    from .copilot import State   # import tardif : copilot importe ce module
    flags = _flags(cop, payload, incoming, names, is_messaging)
    if (checked and flags.sensitive and names is not None and not incoming.own_last and not retry
            and cop._maybe_new_contact(incoming.sender, names)):
        if cop.defer_for_book(payload, forced=True):
            log.info("copilote : poussée remise en file après relecture du carnet (%s)", package)
            return
        cop._expire_contacts()   # peut-être un contact trop récent pour le cache : le sondage relit le carnet et juge
        log.info("copilote : poussée laissée au sondage (%s)", package)
        return
    verdict = notif_triage.decide(level, flags, is_messaging)
    cop.tally.count(verdict, replay)
    if verdict.action == notif_triage.DROP:
        _note(cop, payload, level, notif_ledger.SORTED, verdict.reason)
        if flags.sensitive and is_messaging:
            with cop._cond:
                live = cop._live(incoming.conv_key)
                if live:
                    cop._finish(live, State.CANCELLED)
        return
    if verdict.action == notif_triage.HOLD:
        _note(cop, payload, level, notif_ledger.NEW, "economie")
        cop.hold(payload)
        return
    if verdict.action == notif_triage.NOTICE:
        create_notice(cop, payload, incoming, level)
        return
    model_path(cop, payload, incoming, names, checked)


def model_path(cop: "Copilot", payload: dict, incoming: copilot_rules.Incoming, names: frozenset[str] | None,
               checked: bool) -> None:
    """Ancien chemin de la messagerie (inchangé) : textes nouveaux, dossier créé ou complété."""
    from .copilot import PUSH_QUIET_S, State   # import tardif : copilot importe ce module
    number = (cop._number_from(cop.cached_contacts(), incoming.sender)
              if incoming.package == copilot_rules.GOOGLE_MESSAGES else "")
    with cop._cond:
        cop._adopt(incoming)
        fresh = cop._new_texts(incoming, "push")
        cop._remember(incoming, "push")
        if incoming.own_last:   # l'utilisateur a déjà répondu : le dossier vivant n'a plus d'objet
            live = cop._live(incoming.conv_key)
            if live:
                cop._finish(live, State.CANCELLED)
            return
        if not fresh:
            cop._refresh_keys(incoming)
            return
        cop._apply(incoming, fresh, False, number, names, quiet_s=PUSH_QUIET_S)


# ------------------------------------------------------------------ avis sans modèle (autre paquet que les messageries)

def create_notice(cop: "Copilot", payload: dict, incoming: copilot_rules.Incoming, level: str) -> None:
    """Dossier `notice` : prêt tout de suite, phrase fixe « Notification de <appli> : <titre> », aucun modèle."""
    from .copilot import Briefing, State   # import tardif
    from .copilot_analysis import Analysis, neutralize
    from .privacy import _defang
    with cop._cond:
        fresh = cop._new_texts(incoming, "push")
        cop._remember(incoming, "push")
        if not fresh or cop._live(incoming.conv_key):
            return
        now = cop._clock()
        label = neutralize(cop.label_of(incoming.package), 60, one_line=True)
        title = neutralize(_defang(incoming.sender), NOTICE_TITLE_MAX, one_line=True)   # liens et numéros retirés (1.14)
        summary = "Notification de %s : %s." % (label, title.rstrip(".")) if title else "Notification de %s." % label
        analysis = Analysis(False, "autre", "normal", summary, (), "notice")
        briefing = Briefing(
            id=cop._new_id(), kind=NOTICE_KIND, conv_key=incoming.conv_key, notif_keys=frozenset({incoming.notif_key}),
            package=incoming.package, sender=title, digits="", number="", missing=0, withheld=False, texts=(),
            missed=0, first_at=now, last_at=now, call_at=0.0, state=State.READY, dirty=False, analysis=analysis,
            rev=0, final_at=0.0, ready_at=now)
        cop._briefings[briefing.id] = briefing
        rev = cop._touch()
        cop._put(briefing, rev=rev)
        ident = _note(cop, payload, level, notif_ledger.NEW)
        if ident and cop.ledger is not None:
            cop.ledger.link(ident, briefing.id)
        log.info("copilote : avis sans modèle (%s)", briefing.id)
    cop._emit("copilot", {"id": briefing.id, "kind": NOTICE_KIND})


# ------------------------------------------------------------------ registre, accusé, rappels

def ledger_for_briefing(cop: "Copilot", incoming: copilot_rules.Incoming, briefing_id: str) -> None:
    """Dossier de messagerie créé ou complété : l'entrée du registre (niveau lu maintenant) lui est liée."""
    if cop.ledger is None or not incoming.notif_key:
        return
    level = notif_levels.level(cop._get_config(), incoming.package)
    ident = cop.ledger.note(incoming.notif_key, incoming.package, level, notif_ledger.NEW, fresh=True)
    cop.ledger.link(ident, briefing_id)


def awaiting_ack(cop: "Copilot", briefing: "Briefing") -> bool:
    """Un dossier livré dont l'accusé n'est pas reçu garde son contenu (rappels) au-delà des 10 minutes habituelles."""
    if cop.ledger is None:
        return False
    entry = cop.ledger.by_briefing(briefing.id)
    return bool(entry and entry["state"] == notif_ledger.SAID and entry["level"] == notif_levels.IMPORTANT)


def is_important(cop: "Copilot", briefing: "Briefing") -> bool:
    if cop.ledger is None:
        return False
    entry = cop.ledger.by_briefing(briefing.id)
    return bool(entry and entry["level"] == notif_levels.IMPORTANT)


def on_delivered(cop: "Copilot", briefing: "Briefing") -> None:
    """Lue à voix haute : `dite` (premier passage), et le premier rappel part de cet instant. Une relecture de rappel
    ne remet pas le compteur à zéro."""
    if cop.ledger is None:
        return
    entry = cop.ledger.by_briefing(briefing.id)
    if entry is None:
        return
    if entry["state"] != notif_ledger.SAID:
        cop.ledger.mark_said(entry["id"])
    else:
        cop.ledger.touch_said(entry["id"])   # relecture d'un rappel : l'accusé reste possible 120 s


def on_final(cop: "Copilot", briefing: "Briefing", state: object) -> None:
    """Dossier clos sans lecture : l'entrée suit (`retiree` si la notification est partie, `expiree` après 3 h)."""
    from .copilot import State
    if cop.ledger is None:
        return
    entry = cop.ledger.by_briefing(briefing.id)
    if entry is None or entry["state"] != notif_ledger.NEW:
        return
    if state is State.EXPIRED:
        cop.ledger.set_state(entry["id"], notif_ledger.EXPIRED)
    elif state in (State.CANCELLED, State.IGNORED):
        cop.ledger.set_state(entry["id"], notif_ledger.SORTED, "retiree")


def settle_ack(cop: "Copilot", ident: str) -> None:
    """Accusé reçu : un rappel déjà reposé en `ready` est retiré."""
    from .copilot import State
    if cop.ledger is None:
        return
    entry = cop.ledger.get(ident)
    log.info("registre : accusé reçu (%s)", ident)
    if entry is None or not entry["briefing"]:
        return
    with cop._cond:
        briefing = cop._briefings.get(entry["briefing"])
        if briefing is not None and briefing.state is State.READY:
            cop._finish(briefing, State.CANCELLED, record=False)


def tick_reminders(cop: "Copilot") -> None:
    """Rappels d'accusé : +5 min, +20 min, +1 h après la lecture ; jamais quand l'économiseur est actif (l'app écarte
    en plus appel et Ne pas déranger) ; après le 3e, `expiree`."""
    from .copilot import State
    ledger = cop.ledger
    if ledger is None:
        return
    if cop.power is not None and cop.power.saver:
        ledger.drop_important_reminders()
        return
    for entry in ledger.due_reminders():
        outcome, count = ledger.advance(entry["id"])
        if outcome == notif_ledger.EXPIRED:
            log.info("registre : expirée (%s)", entry["id"])
            continue
        if outcome != "rappel":
            continue
        log.info("registre : rappel %d/%d (%s)", count, notif_ledger.MAX_REMINDERS, entry["id"])
        ready = None
        with cop._cond:
            briefing = cop._briefings.get(entry["briefing"]) if entry["briefing"] else None
            if briefing is not None and briefing.state is State.DELIVERED:
                cop._put(briefing, state=State.READY, final_at=0.0, rev=cop._touch(), ready_at=cop._clock())
                ready = {"id": briefing.id, "kind": briefing.kind}
        if ready:
            cop._emit("copilot", ready)


# ------------------------------------------------------------------ mails triés par `gmail.sync` (compte Google relié)

def _mail_incoming(item: object, sender: str, texts: tuple[str, ...]) -> copilot_rules.Incoming:
    return copilot_rules.Incoming(
        conv_key=copilot_rules.title_key(copilot_rules.GMAIL, sender), notif_key="gmail|" + str(item.id),
        package=copilot_rules.GMAIL, sender=copilot_rules.plain_title(sender)[:copilot_rules.MAX_SENDER], texts=texts,
        when=0)


def queue_mail(cop: "Copilot", item: object) -> None:
    """Mail PERSONNEL : un dossier du copilote, comme un message Gmail (expéditeur du carnet : déjà vérifié)."""
    from .copilot import PUSH_QUIET_S
    if not cop.enabled():
        return
    sender = str(item.sender).split("<", 1)[0].strip().strip('"') or str(item.sender)
    body = (str(item.subject) + (" : " + str(item.snippet) if str(item.snippet).strip() else "")).strip()
    incoming = _mail_incoming(item, sender, (copilot_rules.norm_text(body),) if body else ())
    names = cop.cached_names()
    sensitive = cop._sensitive(incoming, names)
    with cop._cond:
        fresh = cop._new_texts(incoming, "push")
        if fresh:
            cop._apply(incoming, fresh, sensitive, "", names, quiet_s=PUSH_QUIET_S)


def queue_mail_notice(cop: "Copilot", item: object, key: str, level: str) -> None:
    """Mail de catégorie notification, niveau Gmail `important` : un avis dit, sans modèle."""
    subject = copilot_rules.norm_text(item.subject)
    if not cop.enabled() or not subject:
        return
    incoming = _mail_incoming(item, subject, (subject,))
    if cop._sensitive(incoming, cop.cached_names()):
        if cop.ledger is not None:
            cop.ledger.note(key, copilot_rules.GMAIL, level, notif_ledger.SORTED, "sensible")
        return
    create_notice(cop, {"key": key, "package": copilot_rules.GMAIL}, incoming, level)
