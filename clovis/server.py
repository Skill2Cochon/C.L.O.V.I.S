"""Serveur local de Clovis : sert l'interface et relie l'utilisateur au cerveau.

Écoute uniquement sur 127.0.0.1. Chaque appel à l'API exige la clé d'appairage,
que seule la page ouverte par `python -m clovis --open` connaît.
"""
import dataclasses
import errno
import hmac
import json
import logging
import math
import os
import re
import secrets
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Callable
from urllib.parse import parse_qs

from . import (agent_access, agent_briefing, agent_media, agent_notifs, agent_pending, agent_reminders, agent_style, reminders, attachments, copilot, copilot_analysis, copilot_rules, journal, llm, notes,
               fragment_guard, google_wiring, notif_ack, notif_ledger, notif_levels, notif_wait, outbox, pc_call, people,
               own_line, phone, phone_bridge, policy, power, privacy, providers, self_accounts, style, style_harvest, style_learn, style_store)
from . import handoff, i18n, lifecycle, pairing_pending, runtime
from . import agent_cards, voice_proof   # 1.76 : carte fidèle (nonce) et preuve du « oui » vocal
from . import listen, listen_notes, listen_routes   # 1.36 : écoute muette (aucun lien avec le journal ni la mémoire)
from . import copilot_voice, topo, topo_routes, topo_rules   # 1.51 : topo audio du matin (Drive en lecture seule)
from . import agent_intro, intro, intro_routes, intro_store, onboarding_trial, whatsnew   # accueil v2 (1.61)
from . import style_portrait
from . import version as version_file   # 1.65 : numéro de version unique (clovis/VERSION)
from . import key_health, llm_failover   # 1.62 : état des clés, fournisseur de secours
from . import audio_now, cloud_tts   # 1.60 : mini-lecteur ; 2.8 : voix studio gratuite Chirp 3 HD Charon
from . import lock_check   # 1.58 : preuve du déverrouillage par l'écran (topo)
from . import routine_routes, routines   # 1.53 : moteur de routines (serveur seul)
from . import cast_local   # 2.14 : découverte et commande Google Cast Wi-Fi locale (gratuite)
from .agent import Agent, current_context
from .copilot import Briefing, Copilot
from .memory import Memory

log = logging.getLogger("clovis.server")

HOST = "127.0.0.1"
PORT = 8765


def allowed_hosts(port: int) -> frozenset[str]:
    """En-têtes Host acceptés pour un serveur lié à `port` (8765 en production ; port libre dans les tests)."""
    return frozenset({"127.0.0.1:%d" % port, "localhost:%d" % port})


ALLOWED_HOSTS = allowed_hosts(PORT)
CONFIG_DIR = runtime.data_dir()
CONFIG_FILE = CONFIG_DIR / "config.json"
UI_FILE = Path(__file__).parent / "ui" / "index.html"
MAX_BODY_BYTES = 64 * 1024
MAX_EVENTS = 500
LONG_POLL_S = 20
NOTIFICATION_PERIOD_S = 15
FIRST_PASS_WAIT_S = 1
MAX_WAKE_S = 1.0     # la veille se réveille au moins toutes les secondes (arrêt, échéances de calme)
MIN_WAKE_S = 0.01
IDLE_WAKE_S = 5.0     # sans dossier vivant ni sondage : 5 s suffisent (rappels, échéances), au lieu de 1 s en continu
BRIEFING_ID = re.compile(r"b[0-9]{1,9}")
SELF_KEY = re.compile(r"[0-9a-f]{32}")
DELIVER_VIA = frozenset({"wake", "presence"})
# Notifications sans intérêt pour l'utilisateur : le système lui-même, Termux, Clovis et Portal.
QUIET_NOTIFICATION_PREFIXES = ("android", "com.android.systemui", "com.termux", "app.clovis.pocket", "com.mobilerun.portal")
UPLOAD_MAX_AGE_S = 24 * 3600
# Chaînes libres (secrets et modèle) : jamais rendues par /api/settings. Les autres clés : policy.SETTINGS (§2.1).
STRING_KEYS = frozenset({"deepseek_key", "portal_token", "model"})
EDITABLE_KEYS = STRING_KEYS | frozenset(policy.SETTINGS)
CHAT_SOURCES = frozenset({"page", "voix"})
MEMORY_FILE_NAME = "memory.json"
PEOPLE_FILE_NAME = "people.json"
JOURNAL_DIR_NAME = "journal"
KEY_MAX_CHARS = 400
PACKAGES_TTL_S = 600.0       # 1.48 L1 : cache de GET /api/packages
PACKAGES_RETRY_S = 600.0     # libellés : une relecture d'arrière-plan au plus toutes les 10 minutes
LEDGER_LIMIT_MAX = 200
LEDGER_LIMIT_DEFAULT = 50


# ---------------------------------------------------------------- configuration

def load_config() -> dict:
    try:
        config = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
    except (FileNotFoundError, json.JSONDecodeError):
        config = {}
    if not config.get("pair_key"):
        config = save_config({**config, "pair_key": secrets.token_urlsafe(24)})
    phone.set_backend(config)   # lot 3 : `phone_backend` relu à chaque requête
    return config


def sync_phone_backend() -> str:
    """Veille : relit `phone_backend` sans rien écrire (pas de clé d'appairage créée ici) ; `termux` si illisible."""
    try:
        config = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        config = {}
    return phone.set_backend(config)


_SCREEN_HINT_KEYS = {
    phone_bridge.A11Y_MESSAGE: "screen_a11y_off",
    phone_bridge.DOWN_MESSAGE: "screen_bridge_down",
    phone_bridge.PERMISSION_MESSAGE: "screen_permission_off",
    phone_bridge.LISTENER_MESSAGE: "screen_listener_off",
    phone_bridge.MIC_MESSAGE: "screen_mic_off",
    phone_bridge.POST_NOTIFICATIONS_MESSAGE: "screen_notif_off",
}


def screen_fields(config: dict) -> dict:
    """`has_portal` et `screen_hint` de /api/events. Mode `termux` : jeton du Portal exigé, comme avant. Mode `app` :
    pont prêt et accessibilité de Clovis active, sans jeton ; sinon phrase claire (accessibilité à activer)."""
    token = str(config.get("portal_token") or "")
    if policy.setting(config, "phone_backend") == policy.PHONE_APP:
        alive, hint = phone.screen_status(token)
        key = _SCREEN_HINT_KEYS.get(hint)
        if key:
            hint = i18n.tr(key, i18n.lang_of(config))
        return {"has_portal": bool(alive), "screen_hint": hint}
    return {"has_portal": bool(token) and phone.portal_alive(token), "screen_hint": ""}


def save_config(config: dict) -> dict:
    CONFIG_DIR.mkdir(mode=0o700, exist_ok=True)
    temporary = CONFIG_FILE.with_suffix(".tmp")
    temporary.write_text(json.dumps(config, indent=2), encoding="utf-8")
    os.chmod(temporary, 0o600)
    temporary.replace(CONFIG_FILE)
    return config


def migrate_notif_levels() -> None:
    """1.48 L1, UNE fois au démarrage : `notif_levels` absent -> défauts, puis `copilot_apps` valide appliqué (messageries
    non listées = `ignore`). Ensuite `copilot_apps` n'est plus lu."""
    updated, count, ignored = notif_levels.migrate(load_config())
    if updated is None:
        return
    save_config(updated)
    log.info("réglages : notif_levels migré (%d paquets, %d ignorés)", count, ignored)


def migrate_pro_apps() -> None:
    """1.69, UNE fois (marqueur `notif_levels_pro`) : Outlook et Teams décochés d'office ; l'utilisateur peut les recocher ensuite."""
    config = load_config()
    updated = notif_levels.migrate_pro(config)
    if updated is None:
        return
    save_config(updated)
    log.info("réglages : applis pro décochées (%d)", sum(1 for p in notif_levels.PRO_PACKAGES if notif_levels.handled(config, p)))


def settle_onboarding() -> str:
    """Premier démarrage du serveur 1.25 (§3.1) : `onboarding_done` absent -> écrit UNE fois (`on` si une clé
    DeepSeek existe, sinon `off`). Présent : jamais réécrit ici (seuls la page et « Rejouer l'accueil » le changent)."""
    config = load_config()
    if "onboarding_done" in config:
        return policy.setting(config, "onboarding_done")
    value = policy.onboarding_default(config)
    save_config({**config, "onboarding_done": value})
    log.info("accueil : onboarding_done écrit au premier démarrage (%s)", value)
    return value


def settle_welcome() -> None:
    """Accueil v2, section 8, UNE fois au démarrage : `welcome_read` et `whatsnew_seen` absents -> écrits. Utilisateur déjà
    installé (`onboarding_done` = on) : `welcome_read` = on et `whatsnew_seen` = version d'avant (la carte de mise à jour
    est due) ; installation neuve : seulement `whatsnew_seen` = version courante (rien n'est dû). Ensuite jamais dérivés :
    « Rejouer l'accueil » remet `onboarding_done` à off sans les toucher."""
    config = load_config()
    if "whatsnew_seen" in config and "welcome_read" in config:
        return
    installed = policy.setting(config, "onboarding_done") == "on"
    written = {}
    if installed and "welcome_read" not in config:
        written["welcome_read"] = "on"
    if "whatsnew_seen" not in config:
        written["whatsnew_seen"] = whatsnew.PREVIOUS if installed else whatsnew.RELEASE
    if not written:
        return
    save_config({**config, **written})
    log.info("accueil : réglages de suivi écrits au premier démarrage (%s)", ", ".join(sorted(written)))


def clean_key(value: object) -> str | None:
    """Clé saisie : chaîne de 0 à KEY_MAX_CHARS caractères visibles, sans espace intérieur ; None si invalide."""
    if not isinstance(value, str):
        return None
    key = value.strip()
    if len(key) > KEY_MAX_CHARS or any(c.isspace() or not c.isprintable() for c in key):
        return None
    return key


def config_changes(body: dict) -> tuple[dict, str | None]:
    """(réglages à écrire, None) ou ({}, erreur qui nomme la clé) : une seule valeur invalide et rien n'est écrit.

    Les clés inconnues (pair_key…) sont ignorées ; les chaînes libres restent des chaînes ; les autres clés sont
    validées par policy.check_setting (entier JSON borné, liste de choix, valeur d'une liste fermée)."""
    changes = {}
    for key, value in body.items():
        if key not in EDITABLE_KEYS:
            continue
        if key in STRING_KEYS:
            if not isinstance(value, str):
                return {}, "%s doit être une chaîne" % key
            changes = {**changes, key: value.strip()}
            continue
        cleaned, error = policy.check_setting(key, value)
        if error:
            return {}, error
        changes = {**changes, key: cleaned}
    return changes, None


# ---------------------------------------------------------------- fil d'événements

class EventBus:
    """File d'événements numérotés que l'interface lit par interrogation longue."""

    def __init__(self, clock: Callable[[], float] = time.monotonic) -> None:
        self._events: list[dict] = []
        self._next_id = 1
        self._changed = threading.Condition()
        self._clock = clock
        self._spoken: tuple[int, float] = (0, 0.0)   # 1.71 : (numéro, instant) du dernier `reply` non muet

    def emit(self, kind: str, data: dict) -> None:
        with self._changed:
            if kind == "reply" and not (isinstance(data, dict) and data.get("quiet")):
                self._spoken = (self._next_id, self._clock())
            self._events = [*self._events, {"id": self._next_id, "type": kind, "data": data}][-MAX_EVENTS:]
            self._next_id += 1
            self._changed.notify_all()

    def spoken_within(self, seconds: float) -> int:
        """1.71 : numéro du dernier `reply` NON muet s'il a moins de `seconds` secondes, sinon 0 (le topo attend sa fin)."""
        with self._changed:
            number, at = self._spoken
            return number if number and self._clock() - at < seconds else 0

    @property
    def last_id(self) -> int:
        """Numéro du dernier événement émis (0 s'il n'y en a aucun)."""
        with self._changed:
            return self._next_id - 1

    def since(self, last_id: int, wait_s: float) -> list[dict]:
        with self._changed:
            if not any(event["id"] > last_id for event in self._events):
                self._changed.wait(wait_s)
            return [event for event in self._events if event["id"] > last_id]


# ---------------------------------------------------------------- veille des notifications

class NotificationWatcher:
    """Boucle de veille : sondage Termux (filet et retraits) et poussées de l'app (temps réel, §5.3).

    Elle dort jusqu'au prochain sondage, à la prochaine fin de calme d'un dossier ou à l'arrivée d'une poussée. Les
    poussées sont traitées AVANT le sondage ; Termux n'est lancé que par ce fil, jamais par une requête HTTP."""

    def __init__(self, bus: EventBus, copilot_obj: Copilot | None,
                 reminders_obj: reminders.Reminders | None = None,
                 access_granted: Callable[[], bool] | None = None) -> None:
        self._bus = bus
        self._copilot = copilot_obj
        self._reminders = reminders_obj
        self._seen: set[str] = set()
        self._first_pass = True
        self._failures = 0
        self._call_failures = 0
        # 1.48 L3 : accès aux notifications de l'app accordé = la poussée est la seule source, aucun sondage périodique.
        self._access = access_granted
        self._push_only: bool | None = None
        self._dropped = 0        # dernier nombre de notifications écartées (application décochée) écrit au journal
        self._reread = ""        # « reconnexion » : une relecture unique demandée par le pont
        self._recheck = False    # l'accès a pu changer : relire le mode (jamais de période)

    def period(self) -> float | None:
        """Secondes avant le prochain sondage ; None = aucun (accès aux notifications accordé : poussée seule)."""
        if self._first_pass:   # première relecture échouée : attente croissante, jamais plus que la période normale
            return min(NOTIFICATION_PERIOD_S, FIRST_PASS_WAIT_S * (2 ** min(self._failures, 6)))
        if self._push_only:
            return None
        return copilot.COLLECT_POLL_S if self._copilot and self._copilot.collecting() else NOTIFICATION_PERIOD_S

    def request_reread(self, reason: str = "reconnexion") -> None:
        """Le pont vient de revenir : UNE relecture des notifications, sans période."""
        self._reread = reason
        self._wake()

    def request_check(self) -> None:
        """L'accès a pu changer (`/api/access/changed`) : le mode est relu à la prochaine boucle."""
        self._recheck = True
        self._wake()

    def _wake(self) -> None:
        if self._copilot is not None:
            self._copilot.wake()

    def _refresh_mode(self) -> None:
        granted = bool(self._access()) if self._access is not None else False
        if granted != self._push_only:
            log.info("veille : sondage coupé (accès aux notifications accordé)" if granted
                     else "veille : sondage gardé (accès absent)")
        self._push_only = granted
        if self._copilot is not None:
            self._copilot.push_only = granted   # la poussée n'a plus de sondage derrière : le copilote lit le carnet lui-même

    def _after_requests(self, next_poll: float | None) -> float | None:
        """Prise en compte d'une relecture demandée ou d'un changement d'accès ; rend l'échéance du prochain sondage."""
        if self._recheck:
            self._recheck = False
            self._refresh_mode()
            next_poll = None if self._push_only else time.monotonic()
        if self._reread:
            return time.monotonic()
        return next_poll

    def run(self, stop: threading.Event) -> None:
        first = self.period()
        next_poll: float | None = time.monotonic() + (first if first is not None else 0.0)
        while not stop.is_set():
            delay = MAX_WAKE_S if next_poll is None else max(0.0, next_poll - time.monotonic())
            if self._copilot is None:
                if stop.wait(min(delay, MAX_WAKE_S)):
                    return
            else:
                cap = MAX_WAKE_S if (next_poll is not None or self._copilot._has_live()) else max(MAX_WAKE_S, IDLE_WAKE_S)
                self._copilot.wait_push(max(MIN_WAKE_S, min(delay if next_poll is not None else cap,
                                                            self._copilot.quiet_deadline_s(), cap)))
                if stop.is_set():
                    return
                self._handle_pushes()
                self._wake_for_reminders()
            next_poll = self._after_requests(next_poll)
            if next_poll is not None and time.monotonic() >= next_poll:
                self._poll()
                period = self.period()
                next_poll = None if period is None else time.monotonic() + period

    def _wake_for_reminders(self) -> None:
        """Un rappel vient d'arriver à échéance : le long sondage de l'app se réveille et le voit dans `ready`."""
        if self._reminders is None:
            return
        try:
            if self._reminders.newly_due():
                self._copilot.bump()
        except Exception as error:   # la veille ne doit pas mourir pour un rappel
            log.error("rappels : veille en échec (%s)", type(error).__name__)

    # ------------------------------------------------------------ poussées
    def _handle_pushes(self) -> None:
        try:
            if self._copilot.process_pushes():
                self._read_calls()   # événement `call` : journal d'appels tout de suite, sans attendre CALL_LOG_MIN_S
            self._copilot.tick()
        except Exception as error:  # dernier rempart : la veille ne doit pas mourir
            log.error("copilote : poussée en échec (%s)", type(error).__name__)

    def _read_calls(self) -> None:
        sync_phone_backend()
        try:
            self._copilot.observe_calls(phone.call_log(30))
            self._copilot.mark_call_read()
            self._call_failures = 0
        except phone.PhoneError as error:
            self._call_failures += 1
            if self._call_failures == 1:
                log.warning("copilote : journal d'appels indisponible (%s)", type(error).__name__)

    # ------------------------------------------------------------ sondage
    def _poll(self) -> None:
        reason = self._reread or ("démarrage" if self._first_pass else "")
        self._reread = ""
        self._refresh_mode()
        if reason:
            log.info("veille : relecture des notifications (%s)", reason)
        sync_phone_backend()
        try:
            items = phone.notifications()
            self._failures = 0
        except phone.PhoneError as error:
            self._failures += 1
            if self._failures == 1:
                log.warning("veille des notifications indisponible : %s", error)
            self._tick_only()
            return
        keys = {str(item.get("key") or "%s:%s" % (item.get("packageName"), item.get("id"))) for item in items}
        # 1.69 : une appli décochée (niveau ignore) = silence complet ; défense en plus du filtre de l'app (paquets, nombres seuls)
        raw_empty = not items   # le copilote juge « liste vide suspecte » sur la liste COMPLÈTE, avant le filtre
        items, dropped = notif_levels.keep_handled(load_config(), items)
        if dropped != self._dropped:   # une ligne seulement quand le nombre change (sondage toutes les 15 s)
            self._dropped = dropped
            if dropped:
                log.info("veille : %d notifications écartées (application décochée)", dropped)
        for item in items:
            key = str(item.get("key") or "%s:%s" % (item.get("packageName"), item.get("id")))
            package = str(item.get("packageName") or "")
            if (key in self._seen or self._first_pass or policy.is_blocked(package)
                    or package.startswith(QUIET_NOTIFICATION_PREFIXES)):
                continue
            self._announce(item, items)
        if self._copilot:
            self._observe(items, raw_empty)
        self._seen = keys
        self._first_pass = False

    def _tick_only(self) -> None:
        if self._copilot:
            try:
                self._copilot.tick()
            except Exception as error:
                log.error("copilote : veille en échec (%s)", type(error).__name__)

    def _announce(self, item: dict, items: list[dict]) -> None:
        """Événement `notification` : `copilot` (pris en charge) et `messaging` (appli de messagerie, non sensible)."""
        handled, messaging = False, False
        try:
            if self._copilot:
                handled = self._copilot.handles(item, items)
                messaging = self._copilot.messaging(item)
            else:
                messaging = copilot_rules.messaging_item(load_config(), item, None)
        except Exception as error:
            log.error("copilote : veille en échec (%s)", type(error).__name__)
        self._bus.emit("notification", {
            "app": str(item.get("packageName") or ""), "title": str(item.get("title") or "")[:120],
            "text": str(item.get("content") or "")[:300], "copilot": handled, "messaging": messaging,
        })

    def _observe(self, items: list[dict], raw_empty: bool | None = None) -> None:
        """Passage du copilote sur une liste de notifications : jamais d'exception vers la boucle de veille.
        `raw_empty` : la liste du téléphone était vide AVANT le filtre des applications décochées (un booléen, jamais
        le contenu d'une appli décochée)."""
        try:
            self._copilot.observe_notifications(items, self._first_pass, raw_empty=raw_empty)
            if self._copilot.enabled() and self._copilot.wants_call_log(items):
                self._read_calls()
            self._copilot.tick()
        except Exception as error:  # dernier rempart : la veille des notifications ne doit pas mourir
            log.error("copilote : veille en échec (%s)", type(error).__name__)


def watch_notifications(bus: EventBus, stop: threading.Event, copilot_obj: Copilot | None = None,
                        reminders_obj: reminders.Reminders | None = None,
                        access_granted: Callable[[], bool] | None = None) -> None:
    NotificationWatcher(bus, copilot_obj, reminders_obj, access_granted).run(stop)


def _portraits_view(store: style_store.StyleStore) -> dict:
    """Portraits des 5 registres pour la page (null sans portrait) ; jamais un exemple, un nom, `fresh` ni `gen`."""
    found = store.portraits()
    return {r: ({"lines": list(found[r]["l"]), "n": found[r]["n"], "at": found[r]["at"], "how": found[r]["how"]}
                if r in found else None) for r in style.REGISTERS}


def _general_view(store: style_store.StyleStore) -> dict | None:
    """Portrait général (tous les textes, 1.63) pour la page ; null sans portrait ; même forme qu un registre."""
    entry = store.portraits().get(style_portrait.GENERAL)
    return {"lines": list(entry["l"]), "n": entry["n"], "at": entry["at"], "how": entry["how"]} if entry else None


def analyze_loop(copilot_obj: Copilot, stop: threading.Event, style_store: object | None = None) -> None:
    """Fil unique d'analyse des dossiers : jamais deux appels au modèle en parallèle. Il écrit aussi les notes par
    personne (next_job). `style_store` (1.35) : exemples de style pour les propositions."""
    while not stop.is_set():
        job = copilot_obj.next_job(stop)
        if job is None:
            return
        investigation, home = copilot_analysis.empty_investigation(), policy.DEFAULT_HOME_COUNTRY
        try:
            config = load_config()
            home = policy.setting(config, "home_country")
            cross = policy.setting(config, "copilot_cross") == "on"
            job = copilot_obj.confirm_sms(job)   # fiche « Moi » : adresse du SMS lue dans le système, jamais le titre
            investigation = copilot_analysis.investigate(job, copilot_obj.snapshot(), copilot_obj.contacts,
                                                         cross=cross, people_store=copilot_obj.people,
                                                         self_accounts=copilot_obj.self_accounts)
            batch = agent_style.job_batch(style_store, config, job, copilot_obj.contacts() or [])   # 1.35 : jamais d'exception
            analysis = copilot_analysis.analyze(config, job, investigation, copilot_obj.contact_names(), batch)
        except Exception as error:
            log.error("copilote : analyse en échec (%s, %s)", job.id, type(error).__name__)
            analysis = copilot_analysis.fallback(job, investigation, home=home)
        copilot_obj.finish_job(job.id, analysis)


# ---------------------------------------------------------------- HTTP

class _ReadyRows:
    """`rows()` : le rang du PC (`b9…`) puis la ligne du topo (`b7…`), même forme. Sert à `call_summary` et à
    `/api/copilot/pending` : une seule liste, sans toucher à `agent_pending`."""

    def rows(self) -> list[dict]:
        pc = ClovisHandler.pc_store.rows() if ClovisHandler.pc_store is not None else []
        desk = ClovisHandler.topo_desk.pending_rows() if ClovisHandler.topo_desk is not None else []
        return [*pc, *desk]


READY_ROWS = _ReadyRows()


class _PcRows:
    """Comme `READY_ROWS` sans la ligne du topo (sa propre proposition n'est pas une question à laquelle « bonjour » répond)."""

    def rows(self) -> list[dict]:
        return ClovisHandler.pc_store.rows() if ClovisHandler.pc_store is not None else []


PC_ROWS = _PcRows()


class ClovisHandler(BaseHTTPRequestHandler):
    server_version = "Clovis"
    bus: EventBus
    agent: Agent
    copilot: Copilot | None = None
    listen_desk: listen.ListenDesk | None = None   # 1.36 : écoute muette, en mémoire vive seulement
    reminder_store: reminders.Reminders | None = None   # lot S1 (partie B) : rappels datés (mêmes ids `b8…` dans la liste)
    pc_store: pc_call.PcCalls | None = None   # 1.41 f : annonces du PC, en mémoire vive (ids `b9` + 8 chiffres)
    ledger: notif_ledger.Ledger | None = None   # 1.48 L2 : registre des notifications
    power_state: power.PowerState | None = None   # 1.48 L7 : économiseur de batterie d'Android
    waker: notif_wait.Waker | None = None   # 1.48 L3 : réveil du canal d'attente unique
    google: google_wiring.GoogleHub | None = None   # 1.48 L6 : connecteurs Google (modules de serveur-google)
    trial = onboarding_trial.TrialLock()   # accueil v2 : verrou de l'essai « Hey Jarvis » (mémoire vive, 60 s)
    topo_desk: topo.TopoDesk | None = None   # 1.51 : topo audio du matin (MP3 privé, jamais au modèle)
    routine_desk: routines.RoutineDesk | None = None   # 1.53 : routines (fichier privé, phrase entière sans modèle)
    cloud_tts_client: cloud_tts.CloudTts | None = None   # 2.8 : synthèse Google Cloud TTS Chirp 3 HD Charon
    cast_store: tuple[Path, cast_local.CastRegistry] | None = None   # 2.14 : registre Cast local
    notif_watcher: "NotificationWatcher | None" = None
    packages_cache: tuple[float, list[dict]] | None = None
    packages_attempt: float = float("-inf")

    def log_message(self, fmt: str, *args: object) -> None:  # silence : pas de journal d'accès
        return

    def _send(self, status: int, body: bytes, content_type: str) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        self.wfile.write(body)

    def _json(self, status: int, payload: dict) -> None:
        self._send(status, json.dumps(payload).encode("utf-8"), "application/json; charset=utf-8")

    def _authorized(self) -> bool:
        hosts = allowed_hosts(self.server.server_address[1])   # port réellement lié (8765 en production)
        if self.headers.get("Host") not in hosts:
            return False
        origin = self.headers.get("Origin")
        if origin and origin not in {"http://" + host for host in hosts}:
            return False
        offered = self.headers.get("X-Clovis-Key") or ""
        return hmac.compare_digest(offered.encode("utf-8"), load_config()["pair_key"].encode("utf-8"))

    def _body(self) -> dict | None:
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            return None
        if not 0 < length <= MAX_BODY_BYTES:
            return {} if length == 0 else None
        try:
            payload = json.loads(self.rfile.read(length).decode("utf-8"))
        except (json.JSONDecodeError, UnicodeDecodeError):
            return None
        return payload if isinstance(payload, dict) else None

    def do_GET(self) -> None:
        if handoff.frozen(self):   # 503 pendant la passation
            return
        path, _, query = self.path.partition("?")
        if path == "/": return self._send(200, UI_FILE.read_bytes(), "text/html; charset=utf-8")
        if path == "/api/lang": return self._json(200, i18n.lang_route(query, load_config, save_config))   # langue résolue, lue avant le 1er affichage
        if not self._authorized():
            self._json(401, {"error": "clé d'appairage absente ou invalide", "host": runtime.server_host()})   # relecture 02 : l'application distingue ainsi son serveur de Termux
            return
        if path == "/api/events":
            params = dict(part.split("=", 1) for part in query.split("&") if "=" in part)
            try:
                last_id = int(params.get("since", 0))
                wait_s = min(max(float(params.get("wait", LONG_POLL_S)), 0.0), LONG_POLL_S)
            except ValueError:
                last_id, wait_s = 0, LONG_POLL_S
            events = self.bus.since(last_id, wait_s)
            config = load_config()  # lu APRÈS l'attente : un réglage enregistré pendant l'attente ne revient pas en arrière
            self._json(200, {
                "events": events,
                "last_id": self.bus.last_id,
                "busy": self.agent.busy,
                "queue": self.agent.queue_size,
                "awaiting": self.agent.awaiting_confirmation,
                "confirm_id": self.agent.confirm_id,
                "confirm_mode": policy.confirm_mode(config.get("confirm_mode")),
                "follow_up_mode": policy.follow_up_mode(config.get("follow_up_mode")),
                "copilot": policy.copilot_mode(config.get("copilot")),
                "has_key": llm.has_key(config),   # lot 4 : clé du fournisseur choisi (DeepSeek : deepseek_key)
                **screen_fields(config),
                "phone_backend": policy.setting(config, "phone_backend"),
                "power_saver": bool(self.power_state is not None and self.power_state.saver),   # 1.48 L7
                "copilot_ready": self._ready_count(),   # 1.48 L9 : dossiers prêts et non livrés (carte « En attente »)
                "audio": audio_now.view(self.topo_desk),   # 1.60 : audio en cours (mini-lecteur) ou null, calculé après l'attente
            })
            return
        if path == "/api/copilot/pending":
            self._copilot_pending(query)
            return
        if path == "/api/wait":
            self._wait(query)
            return
        if path == "/api/packages":
            self._packages()
            return
        if path == "/api/notifications/ledger":
            self._ledger_view(query)
            return
        if path == "/api/google/status":
            self._json(200, self.google.status() if self.google is not None else google_wiring.GoogleHub.offline_status())
            return
        if path == "/api/google/profile":
            if self.google is None:
                self._json(200, {"connected": False, "profile": {}})
            else:
                st, pl = self.google.profile_status()
                self._json(st, pl)
            return
        if path == "/api/google/mail/log":
            self._google_mail_log(query)
            return
        if path.startswith(listen_routes.PREFIX):
            self._listen("GET", path, query)
            return
        if intro_routes.is_route(path):   # accueil v2 : second accueil
            self._intro("GET", path, query)
            return
        if path.startswith(topo_routes.PREFIX):
            self._topo("GET", path, query)
            return
        if path == routine_routes.ROOT or path.startswith(routine_routes.ROOT + "/"):
            self._routines("GET", path, query)
            return
        if path == "/api/voice/cloud_status":
            self._json(200, self._cloud_tts().status(load_config()))
            return
        if path == "/api/home/cast/devices":
            self._home_cast_devices()
            return
        if path == "/api/settings":
            config = load_config()
            has_keys = providers.keys_present(config, policy.setting(config, "llm_base_url"))
            self._json(200, {"settings": policy.settings_view(config), "schema": policy.settings_schema(),
                             "has_keys": has_keys, "version": version_file.VERSION, "host": runtime.server_host(),   # 1.65 : même numéro que l'app
                             # 1.62 (A3, A9) : aperçu et état des SEULES clés présentes, ici et nulle part ailleurs
                             "key_previews": providers.key_previews(config, policy.setting(config, "llm_base_url")),
                             "key_health": key_health.view([pid for pid, present in has_keys.items() if present])})
            return
        if path == "/api/self":
            self._self_view()
            return
        if path == "/api/style":
            self._style_view()
            return
        if path == "/api/outbox":
            self._outbox_jobs(query)
            return
        if path == "/api/outbox/file":
            self._outbox_file(query)
            return
        self._json(404, {"error": "inconnu"})

    # ------------------------------------------------------------ style d'écriture (1.35)
    def _style_view(self) -> None:
        """Compteurs par registre et par source, portraits, seuil (`need`) et textes sans registre ; jamais un SMS récolté ni un nom."""
        store = getattr(self.agent, "_style", None)
        if store is None:
            self._json(503, {"error": "style indisponible"})
            return
        try:
            view = {"mode": policy.setting(load_config(), "style_mode"), "counts": store.counts(),
                    "portraits": _portraits_view(store), "general": _general_view(store),
                    "total": store.total(), "learn": {"at": int(store.learn_info()["at"])},
                    "need": style_portrait.MIN_TEXTS, "unsorted": store.unsorted_count()}
        except Exception as error:
            log.error("style : lecture en échec (%s)", type(error).__name__)
            self._json(500, {"error": "style illisible"})
            return
        self._json(200, view)

    def _style_forget(self, body: dict) -> None:
        """« Tout oublier » (1.63) : exemples et portraits effacés ; la trace des SMS déjà lus reste."""
        store = getattr(self.agent, "_style", None)
        if store is None:
            self._json(503, {"error": "style indisponible"})
            return
        try:
            done = store.forget_all()
        except Exception as error:
            log.error("style : oubli en échec (%s)", type(error).__name__)
            done = False
        if not done:
            self._json(500, {"error": "style illisible"})
            return
        self.agent._style_cache = None
        log.info("style : tout oublié")
        self._json(200, {"ok": True, "counts": store.counts()})

    def _style_examples(self, body: dict) -> None:
        store = getattr(self.agent, "_style", None)
        if store is None:
            self._json(503, {"error": "style indisponible"})
            return
        register, examples = body.get("register"), body.get("examples")
        if (register not in style.REGISTERS or not isinstance(examples, list) or len(examples) > style.MANUAL_LINES_MAX
                or not all(isinstance(item, str) for item in examples)):
            self._json(400, {"error": "corps invalide"})
            return
        try:
            kept, rejected = store.replace_manual(register, examples)
            reply = {"ok": True, "kept": kept, "rejected": rejected, "counts": store.counts()}
        except Exception as error:
            log.error("style : écriture en échec (%s)", type(error).__name__)
            self._json(500, {"error": "style illisible"})
            return
        self._json(200, reply)

    # ------------------------------------------------------------ boîte d'envoi (lot 1.17)
    def _outbox_jobs(self, query: str) -> None:
        params = parse_qs(query)
        try:
            since = int((params.get("since") or ["0"])[0])
            wait_s = float((params.get("wait") or ["0"])[0])
            if since < 0 or not math.isfinite(wait_s) or wait_s < 0:
                raise ValueError
        except ValueError:
            self._json(400, {"error": "paramètres invalides"})
            return
        self._json(200, self.agent.desk.outbox.jobs(since, min(wait_s, LONG_POLL_S)))

    def _outbox_file(self, query: str) -> None:
        job_id = (parse_qs(query).get("id") or [""])[0]
        data = self.agent.desk.outbox.file(job_id) if outbox.JOB_ID.fullmatch(job_id) else None
        if data is None:
            self._json(404, {"error": "aucune image"})
            return
        self._send(200, data, "image/png")

    def _outbox_take(self, body: dict) -> None:
        job_id = body.get("id")
        if not isinstance(job_id, str) or not outbox.JOB_ID.fullmatch(job_id):
            self._json(400, {"error": "corps invalide"})
            return
        status, payload = self.agent.desk.outbox.take(job_id)
        self._json(status, payload)

    def _outbox_result(self, body: dict) -> None:
        status, payload = self.agent.desk.outbox.result(body.get("id"), body.get("status"), body.get("locked"))
        self._json(status, payload)

    def _device_lock(self, body: dict) -> None:
        locked = body.get("locked")
        if not isinstance(locked, bool):
            self._json(400, {"error": "corps invalide"})
            return
        self.agent.desk.lock.update(locked)
        log.info("appareil : %s", "verrouillé" if locked else "déverrouillé")
        if not locked:
            self.agent.offer_held_replies()   # occupé : à la fin du tour en cours
        self._json(202, {"ok": True})

    def _access_changed(self, body: dict) -> None:
        """Lot 4 (§2.2, §3.4) : l'app signale qu'un accès a pu changer. 202 tout de suite ; l'état est relu dans un fil
        (moteur `app` seulement), puis `access_changed {missing}` et, au besoin, « C'est bon, j'ai accès… »."""
        version = body.get("access_version")
        if type(version) is not int or version < 0:
            self._json(400, {"error": "corps invalide"})
            return
        self._json(202, {"ok": True})
        if self.notif_watcher is not None:
            self.notif_watcher.request_check()   # 1.48 L3 : sondage coupé ou repris selon l'accès aux notifications
        if phone.backend() == policy.PHONE_APP:
            threading.Thread(target=agent_access.announce_change, args=(self.agent, self.bus.emit), daemon=True,
                             name="clovis-access").start()

    def _said(self, body: dict) -> None:
        """1.69 : l'app a dit une phrase de sa propre initiative (question du copilote) : une ligne grise dans le fil.
        Journal : source et longueur, jamais le texte."""
        checked = own_line.check(body)
        if isinstance(checked, str):
            self._json(400, {"error": checked})
            return
        text, source = checked
        self.bus.emit("reply", own_line.payload(text))
        log.info("fil : ligne de l'app (%s, %d caractères)", source, len(text))
        self._json(202, {"ok": True})

    # ------------------------------------------------------------ fournisseurs (lot 4, §3.4)
    def _llm_key(self, body: dict) -> None:
        """Écrit la clé de CE fournisseur ; rend seulement `has_key`. La clé n'est jamais renvoyée ni journalisée."""
        provider = body.get("provider")
        if provider in policy.LLM_PROVIDERS and body.get("forget") is True:   # 1.62 (A5) : seul moyen d'effacer une clé
            saved = save_config(providers.with_key(load_config(), provider, ""))
            key_health.forget(provider)
            log.info("fournisseur : clé effacée pour %s", provider)
            self._json(200, {"has_key": bool(providers.key_for(saved, provider, policy.setting(saved, "llm_base_url")))})
            return
        key = clean_key(body.get("key"))
        if provider not in policy.LLM_PROVIDERS or key is None:
            self._json(400, {"error": "corps invalide"})
            return
        if not key:   # 1.62 (A5) : un envoi vide n'efface jamais rien
            self._json(400, {"error": "clé vide"})
            return
        base = ""
        if provider == providers.CUSTOM:
            base = providers.clean_base_url(body.get("base_url"))
            if not base:
                self._json(400, {"error": "base_url doit être une URL https"})
                return
        saved = save_config(providers.with_key(load_config(), provider, key, base))
        key_health.reset(provider)   # 1.62 (A7c) : une nouvelle clé n'a pas encore été essayée
        log.info("fournisseur : clé enregistrée pour %s", provider)
        self._json(200, {"has_key": bool(providers.key_for(saved, provider, policy.setting(saved, "llm_base_url")))})

    def _llm_test(self, body: dict) -> None:
        """Essai de la clé enregistrée POUR ce fournisseur (`custom` : l'URL liée à la clé, jamais celle du corps)."""
        provider, model = body.get("provider"), body.get("model")
        if provider not in policy.LLM_PROVIDERS:
            self._json(400, {"error": "corps invalide"})
            return
        config = load_config()
        if model is None or model == "":
            model = (llm.model_of(config) if provider == policy.setting(config, "llm_provider")
                     else providers.get(provider).default_model)
        model, error = policy.check_setting("llm_model", model) if model else (None, "llm_model manquant")
        if error:
            self._json(400, {"error": error})
            return
        key = providers.key_for(config, provider, policy.setting(config, "llm_base_url"))
        try:
            code = providers.check_key(provider, key, model, providers.custom_base(config),
                                       fetch=providers.http_fetch)
        except ValueError:   # garde d'hôte : ne devrait jamais arriver
            code = providers.NETWORK
        key_health.note(provider, code)   # 1.62 (A7a) : `no_key` n'est pas un essai, ignoré par `note`
        log.info("fournisseur : essai de clé %s -> %s", provider, code)
        self._json(200, {"ok": code == providers.OK, "code": code})

    def _copilot_pending(self, query: str) -> None:
        if self.copilot is None:
            self._json(503, {"error": "copilote indisponible"})
            return
        params = parse_qs(query)
        try:
            since = int((params.get("since") or ["0"])[0])
            wait_s = float((params.get("wait") or [str(LONG_POLL_S)])[0])
            if since < 0 or not math.isfinite(wait_s):
                raise ValueError
        except ValueError:
            self._json(400, {"error": "paramètres invalides"})
            return
        self._json(200, self._pending_body(since, min(max(wait_s, 0.0), LONG_POLL_S)))

    def _pending_body(self, since: int, wait_s: float) -> dict:
        """Corps exact de `/api/copilot/pending` (aussi la section `copilot` de `/api/wait`)."""
        body = self.copilot.pending(since, wait_s)
        if body.get("enabled"):   # lot S1 : les rappels prêts passent en tête, avec le type `message`
            pc_rows = READY_ROWS.rows()   # 1.41 f : le rang du PC, puis (1.51) la proposition du topo, en dernier
            body = {**body, "ready": [*agent_reminders.pending_rows(self.reminder_store), *body.get("ready", []), *pc_rows]}
        return {**body, "busy": self.agent.busy, "awaiting": self.agent.awaiting_confirmation}

    def _ready_count(self) -> int:
        """Dossiers, rappels et messages du PC prêts et pas encore dits (`/api/events`, carte « En attente »)."""
        if self.copilot is None:
            return 0
        try:
            return int(agent_pending.call_summary(self.copilot, self.reminder_store, READY_ROWS)[0])
        except Exception as error:
            log.warning("copilote : compte des dossiers prêts illisible (%s)", type(error).__name__)
            return 0

    # ------------------------------------------------------------ 1.48 : canal d'attente unique (L3)
    def _wait(self, query: str) -> None:
        """`GET /api/wait` : UNE requête longue (300 s) pour le copilote, la boîte d'envoi et les niveaux. Rend dès qu'un
        numéro de révision diffère de celui donné, sinon à l'échéance. Aucun réveil périodique."""
        if self.copilot is None or self.waker is None:
            self._json(503, {"error": "copilote indisponible"})
            return
        parsed = notif_wait.parse(parse_qs(query))
        if parsed is None:
            self._json(400, {"error": "paramètres invalides"})
            return
        given, wait_s = parsed
        log.debug("attente : canal ouvert (copilote %d, boîte %d, niveaux %d)", given["copilot"], given["outbox"], given["levels"])
        box = self.agent.desk.outbox

        desk = self.topo_desk if "topo" in given else None   # 1.51 : sans `topo=<rev>`, la partie n'entre pas dans la comparaison
        work_watched = "work" in given

        def read() -> dict[str, int]:
            revs = {"copilot": self.copilot.rev, "outbox": box.rev,
                    "levels": notif_wait.levels_rev(notif_levels.active_apps(load_config()))}
            if desk is not None:
                revs["topo"] = desk.rev
            if work_watched:
                revs["work"] = self.agent._work_rev
            return revs

        box.watch_begin()
        try:
            notif_wait.wait_for_change(self.waker, given, read, wait_s, box.next_due_s)
            box.promote_due()
            apps = notif_levels.active_apps(load_config())
            body = {"boot": self.copilot.boot, "copilot": self._pending_body(-1, 0.0), "outbox": box.jobs(-1, 0.0),
                    "levels": {"rev": notif_wait.levels_rev(apps), "apps": apps},
                    "power_saver": bool(self.power_state is not None and self.power_state.saver),
                    "busy": self.agent.busy, "awaiting": self.agent.awaiting_confirmation}
            if desk is not None:
                body["topo"] = desk.wait_part()
            if work_watched:
                body["work"] = self.agent.work_state()
        finally:
            box.watch_end()
        self._json(200, body)

    # ------------------------------------------------------------ 1.48 : applis installées (L1) et registre (L2)
    def _packages(self) -> None:
        """`GET /api/packages` : toutes les applis que `/v1/packages` voit (libellé, paquet, système), triées par libellé,
        cache de 10 minutes. 503 si le moteur n'est pas l'app ou si le pont échoue."""
        cached = ClovisHandler.packages_cache
        if cached is not None and time.monotonic() - cached[0] < PACKAGES_TTL_S:
            rows = cached[1]
        else:
            rows = self._read_packages()
            if rows is None:
                self._json(503, {"error": "pont indisponible"})
                return
        self._json(200, {"apps": rows, "count": len(rows)})

    def _read_packages(self) -> list[dict] | None:
        config = load_config()
        sync_phone_backend()
        if policy.setting(config, "phone_backend") != policy.PHONE_APP:
            return None
        try:
            found = phone.list_apps(str(config.get("portal_token") or ""))
        except phone.PhoneError as error:
            log.warning("applis : liste indisponible (%s)", type(error).__name__)
            return None
        rows = {}
        for app in found:
            package = str(app.get("packageName") or app.get("package") or "")
            if notif_levels.valid_package(package):
                rows[package] = {"package": package, "label": str(app.get("label") or app.get("name") or package)[:120],
                                 "system": bool(app.get("isSystemApp", app.get("system", False)))}
        ordered = sorted(rows.values(), key=lambda r: (r["label"].lower(), r["package"]))
        ClovisHandler.packages_cache = (time.monotonic(), ordered)
        return ordered

    @staticmethod
    def label_of(package: str) -> str:
        """Libellé d'une appli pour les avis et le registre : le cache de `/api/packages`, sinon un libellé connu ou le
        dernier mot du paquet. Ne lit JAMAIS le téléphone ici ; une relecture part en arrière-plan (10 min au plus)."""
        cached = ClovisHandler.packages_cache
        if cached is not None:
            for row in cached[1]:
                if row["package"] == package:
                    return row["label"]
        now = time.monotonic()
        if cached is None and now - ClovisHandler.packages_attempt >= PACKAGES_RETRY_S:
            ClovisHandler.packages_attempt = now
            threading.Thread(target=lambda: ClovisHandler._warm_packages(), daemon=True, name="clovis-packages").start()
        return copilot_rules.APP_LABELS.get(package) or package.rsplit(".", 1)[-1].capitalize()

    @staticmethod
    def _warm_packages() -> None:
        try:
            handler = ClovisHandler.__new__(ClovisHandler)
            handler._read_packages()
        except Exception as error:
            log.warning("applis : relecture en échec (%s)", type(error).__name__)

    def _ledger_view(self, query: str) -> None:
        if self.ledger is None:
            self._json(503, {"error": "registre indisponible"})
            return
        params = parse_qs(query)
        state = (params.get("state") or [None])[0]
        try:
            limit = int((params.get("limit") or [str(LEDGER_LIMIT_DEFAULT)])[0])
        except ValueError:
            limit = -1
        if (state is not None and state not in notif_ledger.STATES) or not 1 <= limit <= LEDGER_LIMIT_MAX:
            self._json(400, {"error": "paramètres invalides"})
            return
        entries = [{"id": e["id"], "package": e["package"], "label": self.label_of(e["package"]), "level": e["level"],
                    "state": e["state"], "at": e["at"], "reminders": e["reminders"], "reason": e["reason"]}
                   for e in self.ledger.entries(state, limit)]
        self._json(200, {"counts": self.ledger.counts(), "entries": entries})

    # ------------------------------------------------------------ 1.48 : économiseur de batterie (L7)
    def _device_power(self, body: dict) -> None:
        saver = body.get("saver")
        if not isinstance(saver, bool) or self.power_state is None:
            self._json(400, {"error": "corps invalide"})
            return
        self.power_state.set(saver)
        if self.waker is not None:
            self.waker.poke()
        self._json(202, {"ok": True})

    # ------------------------------------------------------------ 1.48 : connecteurs Google (L6)
    def _google_mail_log(self, query: str) -> None:
        try:
            limit = int((parse_qs(query).get("limit") or ["50"])[0])
        except ValueError:
            limit = -1
        if not 1 <= limit <= 100:
            self._json(400, {"error": "paramètres invalides"})
            return
        status, payload = self.google.mail_log(limit) if self.google is not None else (200, {"connected": False, "entries": []})
        self._json(status, payload)

    def _google_post(self, path: str, body: dict) -> None:
        if self.google is None:
            self._json(503, {"error": "google indisponible"})
            return
        self._json(*self.google.post(path, body))

    @classmethod
    def _cast_registry(cls) -> cast_local.CastRegistry:
        if cls.cast_store is None or cls.cast_store[0] != CONFIG_DIR:
            cls.cast_store = (CONFIG_DIR, cast_local.CastRegistry(CONFIG_DIR))
        return cls.cast_store[1]

    def _home_cast_devices(self) -> None:
        config = load_config()
        enabled = policy.setting(config, "home_mode") == "on"
        manual = policy.setting(config, "home_cast_manual")
        reg = self._cast_registry()
        devices = [d.to_dict() for d in reg.list_devices(manual)]
        self._json(200, {"enabled": enabled, "devices": devices, "manual": manual})

    def _home_cast_scan(self) -> None:
        config = load_config()
        reg = self._cast_registry()
        probed = cast_local.probe_mdns()
        if probed:
            reg.report_devices(probed, source="wifi")
        devices = [d.to_dict() for d in reg.list_devices(policy.setting(config, "home_cast_manual"))]
        self._json(200, {"ok": True, "devices": devices})

    def _home_cast_report(self, body: dict) -> None:
        raw = body.get("devices") if isinstance(body, dict) else None
        if not isinstance(raw, list):
            self._json(400, {"error": "corps invalide"})
            return
        count = self._cast_registry().report_devices(raw, source="wifi")
        self._json(200, {"ok": True, "count": count})

    def _copilot_deliver(self, body: dict) -> None:
        """« parle » : livre le dossier prêt à voix haute. Les statuts sont ceux du contrat (§1.2)."""
        self.agent.note_request()   # accueil v2 (section 6, garde 3)
        if self.trial.active():   # accueil v2 : essai « Hey Jarvis » en cours, rien n'atteint le copilote
            self._json(409, {"error": "essai en cours"})
            return
        if self.copilot is None:
            self._json(503, {"error": "copilote indisponible"})
            return
        briefing_id, locked, via = body.get("id"), body.get("locked"), body.get("via")
        if (not isinstance(briefing_id, str) or not BRIEFING_ID.fullmatch(briefing_id)
                or not isinstance(locked, bool) or via not in DELIVER_VIA):
            self._json(400, {"error": "corps invalide"})
            return
        # Le verrou annoncé par l'app vaut pour CETTE livraison seulement : l'état du serveur reste celui de
        # `DeviceLockReporter` (deux mesures différentes, un « faux » du copilote n'écrase pas un « vrai »).
        if pc_call.RANK_RE.fullmatch(briefing_id):   # 1.41 d : AVANT les dossiers (`b9` + 8 chiffres n'est jamais un dossier)
            status, payload = self._deliver_pc(briefing_id, locked or self.agent.desk.lock.assumed_locked)
        elif re.fullmatch(topo_rules.TOPO_ID_RE, briefing_id):   # 1.51 : AVANT les rappels
            status, payload = self._deliver_topo(briefing_id, None, body.get("voice_check"), locked)
        elif reminders.ID_RE.fullmatch(briefing_id):
            status, payload = self._deliver_reminder(briefing_id, locked)
        else:
            status, payload = self._deliver_briefing(briefing_id, locked, via, body.get("voice_check"))
        self._json(status, payload)
        if status == 202 and via == "wake":
            agent_intro.note_wake_delivery(self.agent)   # accueil v2 : la 2e livraison par « Hey Jarvis » propose « parle »

    def _deliver_topo(self, ident: str, before=None, check: object = None, locked: bool = False) -> tuple[int, dict]:
        """1.51 : « parle » sur la proposition du topo : 202 (lecture demandée à l'app), 403, 404, 409 `apres_midi`, 503.
        Reprise 2 : 409 aussi quand l'agent travaille ou attend un accord (comme les dossiers), la proposition reste vivante."""
        if self.topo_desk is None:
            return 503, {"error": "topo indisponible"}
        if policy.copilot_mode(load_config().get("copilot")) != policy.COPILOT_ON:
            return 403, {"error": "copilote désactivé"}
        if self.agent.busy or self.agent.awaiting_confirmation:
            return 409, {"error": "Je termine d'abord la demande en cours."}
        # `check` : attestation de CETTE requête (corps authentifié) ; `locked` : « verrouillé » dit par l'app dans ce corps.
        return self.topo_desk.deliver(ident, before, check, locked)

    def _deliver_reminder(self, reminder_id: str, locked: bool = False) -> tuple[int, dict]:
        """« parle » sur un rappel prêt : 202, 403 (copilote coupé), 404 (déjà dit, périmé, inconnu) ou 409 (agent occupé,
        le rappel reste prêt). Le verrou ne change rien : un rappel se lit toujours (comme en 1.39)."""
        if policy.copilot_mode(load_config().get("copilot")) != policy.COPILOT_ON:
            return 403, {"error": "copilote désactivé"}
        store = self.reminder_store
        row = next((r for r in store.ready() if r["id"] == reminder_id), None) if store is not None else None
        if row is None:   # inconnu, pas encore échu, déjà dit ou périmé
            return 404, {"error": "aucun message en attente", "state": "none"}
        status = agent_reminders.deliver(self.agent, row, locked)
        if status == 202:   # 17/11 : Clovis vient de parler (un « vas-y » qui suit n'est plus une réponse à l'appel)
            fragment_guard.note_said(self.agent, self.agent._follow_up_mode() == policy.FOLLOW_UP_ALWAYS)
            return 202, {"ok": True}
        if status == 409:
            return 409, {"error": "Je termine d'abord la demande en cours."}
        return 404, {"error": "aucun message en attente", "state": "none"}

    def _deliver_pc(self, rank: str, locked: bool) -> tuple[int, dict]:
        """1.41 d : livre le message du PC publié sous `rank` : 202, 403 (copilote coupé), 404 (éteint, expiré, déjà dit,
        inconnu) ou 409 (agent occupé, il reste prêt). Verrouillé ou inconnu : phrase fixe sans nom ni texte, il reste prêt."""
        if policy.copilot_mode(load_config().get("copilot")) != policy.COPILOT_ON:
            return 403, {"error": "copilote désactivé"}
        store = self.pc_store
        entry = store.get(rank) if store is not None and store.enabled() else None
        if entry is None:
            return 404, {"error": "aucun message en attente", "state": "none"}
        status = pc_call.deliver(self.agent, store, entry, locked)
        if status == 202:
            return 202, {"ok": True}
        if status == 409:
            return 409, {"error": "Je termine d'abord la demande en cours."}
        return 404, {"error": "aucun message en attente", "state": "none"}

    def _deliver_briefing(self, briefing_id: str, locked: bool, via: str, check: object = None) -> tuple[int, dict]:
        """(statut, corps) de la livraison d'un dossier prêt : 202, 403 (copilote coupé), 404 ou 409 (agent occupé).
        1.57 : `check` = attestation de voix de CETTE requête ; réglage `copilot_locked_voice` (défaut : toujours lu)."""
        config = load_config()
        if policy.copilot_mode(config.get("copilot")) != policy.COPILOT_ON:
            return 403, {"error": "copilote désactivé"}
        busy_reply = {"error": "Je termine d'abord la demande en cours."}
        if self.agent.busy or self.agent.awaiting_confirmation:
            self._deliver_log(briefing_id, via, 409)
            return 409, busy_reply
        briefing = self.copilot.take_for_delivery(briefing_id)
        if briefing is None or briefing.analysis is None:
            state = "preparing" if self.copilot.state_of(briefing_id) == "preparing" else "none"
            self._deliver_log(briefing_id, via, 404, state)
            return 404, {"error": "aucun message en attente", "state": state}
        shut = locked or self.agent.desk.lock.assumed_locked   # verrou inconnu = verrouillé (1.41 a)
        mode = policy.setting(config, "copilot_locked_voice")
        blocked, reason = copilot_voice.gate(mode, bool(shut), check)
        if blocked:
            agent_intro.note_locked_read(self.agent, reason)   # accueil v2 : `controle_eteint` seulement (jamais `refus`)
        if shut:
            log.info("copilote : verrou voix (via %s, attestation %s, réglage %s) : %s", via,
                     copilot_voice.check_class(check), mode, "retenue" if blocked else "lue")
        if blocked:
            self.copilot.restore(briefing)
            status = copilot_voice.say_retained(self.agent, config, user_said=True)   # F1 : /api/chat n'émet pas `user` sur ce chemin
            self._deliver_log(briefing_id, via, status, "retenu" if status == 202 else "")
            if status == 202:
                return 202, {"ok": True, "delivered": False, "voice": "retenu"}
            return 409, busy_reply
        try:
            delivered = self._compose_and_deliver(briefing, locked, config)
        except Exception as error:  # le dossier ne doit pas rester « livré » sans l'avoir été ; type seul, jamais de contenu
            log.error("copilote : livraison %s en échec (%s)", briefing_id, type(error).__name__)
            delivered = False
        if not delivered:
            self.copilot.restore(briefing)
            self._deliver_log(briefing_id, via, 409)
            return 409, busy_reply
        self.copilot.record_delivered(briefing)   # événement `livre` ; la note part en file (écrite par le fil d'analyse)
        self._deliver_log(briefing_id, via, 202)
        return 202, {"ok": True}

    def _deliver_by_voice(self, check: object = None) -> bool:
        """« parle » dit par l'utilisateur : le code livre le plus ancien message prêt, le modèle n'est pas appelé. Faux
        (la demande suit son chemin) s'il n'y a rien à livrer ou si l'agent est occupé ou attend un accord.
        17/11 : les rappels prêts passent d'abord (même ordre que /api/copilot/pending), puis les dossiers, puis le
        message du PC (1.41). Verrou inconnu = verrouillé (1.41 a) pour les dossiers et le PC ; un rappel se lit toujours."""
        if self.copilot is None or self.agent.busy or self.agent.awaiting_confirmation:
            return False
        locked = self.agent.desk.lock.assumed_locked
        body = self.copilot.pending(-1, 0.0)
        enabled = bool(body.get("enabled"))
        reminder_rows = agent_reminders.pending_rows(self.reminder_store) if enabled else []
        if reminder_rows and self._deliver_spoken_reminder(str(reminder_rows[0].get("id")), locked):
            return True
        ready = body.get("ready") or []
        if ready:
            if not BRIEFING_ID.fullmatch(str(ready[0].get("id"))):
                return False
            status, _ = self._deliver_briefing(ready[0]["id"], locked, "voix", check)
            return status == 202
        pc_rows = self.pc_store.rows() if enabled and self.pc_store is not None else []
        if pc_rows:
            return self._deliver_spoken_pc(str(pc_rows[0]["id"]), locked)
        topo_rows = self.topo_desk.pending_rows() if enabled and self.topo_desk is not None else []   # 1.51 : après le PC
        return bool(topo_rows) and self._deliver_spoken_topo(str(topo_rows[0]["id"]), check)

    def _parle_without_delivery(self, strict: bool, text: str) -> bool:
        """« parle » (ou variante proche) sans livraison : journalise la raison si la phrase est stricte (type seul, jamais
        de texte), puis dit « Rien en attente » par le code. Faux, la demande suit alors son chemin vers le modèle, si le
        copilote est coupé, si l'agent est occupé ou attend un accord (un « parle » peut être une vraie demande)."""
        agent = self.agent
        active = self.copilot is not None and policy.copilot_mode(load_config().get("copilot")) == policy.COPILOT_ON
        free = not agent.busy and not agent.awaiting_confirmation
        if strict:
            reason = ("copilote_coupé" if not active else "occupé" if agent.busy else "carte" if agent.awaiting_confirmation
                      else "aucun_dossier" if agent_pending.call_summary(self.copilot, self.reminder_store,
                                                                         READY_ROWS)[0] == 0
                      else "livraison")
            log.info("copilote : « parle » sans livraison (%s)", reason)
        if not (active and free) or not self._say_nothing_pending(text):
            return False
        log.info("copilote : « parle » sans dossier prêt, réponse fixe")
        return True

    def _say_nothing_pending(self, text: str) -> bool:
        return agent_pending.say_nothing(self.agent, self.copilot, self.reminder_store, text, READY_ROWS)

    def _deliver_spoken_pc(self, rank: str, locked: bool) -> bool:
        """Message du PC livré sur « parle » : l'événement `user` d'abord (comme un rappel), puis la phrase."""
        if not pc_call.RANK_RE.fullmatch(rank):
            return False
        self.bus.emit("user", {"text": "parle", "attachments": []})
        status, _ = self._deliver_pc(rank, locked)
        return status == 202

    def _deliver_spoken_topo(self, ident: str, check: object = None) -> bool:
        """Proposition du topo acceptée sur « parle » : l'événement `user` d'abord, puis la commande de lecture."""
        if not re.fullmatch(topo_rules.TOPO_ID_RE, ident):
            return False
        # Reprise 2 : `user` n'est émis que si une réponse suit vraiment (sinon `say_nothing` l'émet : pas de doublon).
        status, payload = self._deliver_topo(ident, lambda: self.bus.emit("user", {"text": "parle", "attachments": []}), check)
        return status == 202 or payload.get("error") == "verrouille"   # verrouillé : la phrase fixe est déjà dite

    def _deliver_spoken_reminder(self, reminder_id: str, locked: bool = False) -> bool:
        """Rappel prêt livré sur « parle » : `agent_reminders.deliver` n'émet pas la demande, le serveur émet `user` lui-même,
        AVANT la réponse (comme la livraison d'un dossier : `user`, `reply`, `idle`), pour que l'app voie la fin du tour."""
        if not reminders.ID_RE.fullmatch(reminder_id):
            return False
        self.bus.emit("user", {"text": "parle", "attachments": []})
        status, _ = self._deliver_reminder(reminder_id, locked)
        return status == 202

    def _call_recent(self, with_pc: bool = True, with_topo: bool = True) -> bool:
        """Vrai si le copilote a appelé (dossier ou rappel prêt) il y a moins de CALL_RECENT_S et que Clovis n'a rien dit
        depuis : un « vas-y » qui répond à une question de Clovis n'est jamais détourné."""
        if self.copilot is None:
            return False
        try:
            rows = (READY_ROWS if with_topo else PC_ROWS) if with_pc else None
            count, _, newest = agent_pending.call_summary(self.copilot, self.reminder_store, rows)
            now = self.agent._clock()
        except Exception as error:   # l'interception est une aide : la demande suit alors son chemin normal
            log.warning("copilote : appel récent illisible (%s)", type(error).__name__)
            return False
        # Même règle que la ligne du prompt (`agent_pending._recent_call`).
        return count >= 1 and agent_pending.call_is_fresh(newest, getattr(self.agent, "_replied_at", 0.0), now)

    def _copilot_notify(self, body: dict) -> None:
        """Poussée de l'app (§5.2) : valider, mettre en file, répondre 202. Jamais Termux, fichier ni événement ici."""
        if self.copilot is None:
            self._json(503, {"error": "copilote indisponible"})
            return
        if policy.copilot_mode(load_config().get("copilot")) != policy.COPILOT_ON:
            self._json(403, {"error": "copilote désactivé"})   # rien n'est retenu
            return
        payload = copilot_rules.validate_push(body)
        if payload is None:
            self._json(400, {"error": "corps invalide"})
            return
        self.copilot.queue_push(payload)
        log.info("copilote : poussée reçue (%s)", payload["event"])
        if payload["event"] == "posted":
            agent_intro.note_unknown_package(self.agent, payload["package"])   # accueil v2 : paquet inconnu (non gardé)
        self._json(202, {"ok": True})

    def _compose_and_deliver(self, briefing: Briefing, locked: bool, config: dict) -> bool:
        # Cache des contacts tel quel (jamais Termux dans la requête : l'app coupe à 8 s) ; vide = carnet inconnu.
        book = self.copilot.cached_contacts() or None
        name, known = copilot_analysis.lookup_contact(briefing, book)
        own = copilot_analysis.is_self(briefing, name, book, self.copilot.self_accounts)   # fiche « Moi »
        home = policy.setting(config, "home_country")
        keys = copilot.reply_keys(briefing) if briefing.kind == "message" else ()
        # Lot 1.17 : plus de « déverrouillez-le » si la réponse peut partir par la notification (app 1.17 présente).
        can_reply_locked = (bool(keys) and policy.setting(config, "reply_when_locked") == "on"
                            and self.agent.desk.outbox.watcher_alive())
        speech = copilot_analysis.compose_speech(
            briefing, briefing.analysis, locked, self.copilot.others_ready(briefing.id),
            policy.follow_up_mode(config.get("follow_up_mode")), known, policy.setting(config, "address_form"), home,
            policy.setting(config, "copilot_proposals"), can_reply_locked=can_reply_locked,
            name=policy.assistant_name(config), wake_form=policy.setting(config, "wake_form"), self_account=own)
        active = copilot_analysis.active_context(briefing, briefing.analysis, locked, time.time(), 0, name, home,
                                                 policy.setting(config, "copilot_proposals"), reply_keys=keys,
                                                 name=policy.assistant_name(config))
        self.agent.desk.lock.update(locked)
        entry = self.ledger.by_briefing(briefing.id) if self.ledger is not None else None
        if briefing.kind == "notice":   # un avis ne pose pas de question, sauf `important` : il attend un accusé
            active = dataclasses.replace(active, expects=bool(entry and entry["level"] == notif_levels.IMPORTANT))
        elif entry is not None and entry["level"] == notif_levels.IMPORTANT:
            active = dataclasses.replace(active, expects=True)
        return self.agent.deliver_briefing(active, speech)

    @staticmethod
    def _deliver_log(briefing_id: str, via: str, status: int, state: str = "") -> None:
        log.info("copilote : livraison %s (%s) statut %d%s", briefing_id, via, status, " " + state if state else "")

    def _upload(self, query: str) -> None:
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = 0
        if length <= 0:
            self._json(400, {"error": "fichier vide ou taille absente"})
            return
        if length > attachments.MAX_UPLOAD_BYTES:
            self.close_connection = True
            self._json(413, {"error": "fichier trop gros (12 Mo maximum)"})
            return
        name = (parse_qs(query).get("name") or [""])[0]
        mime = self.headers.get("Content-Type") or "application/octet-stream"
        saved = attachments.save_upload(name, mime, self.rfile.read(length))
        self._json(200, {"id": saved.id, "name": saved.name, "kind": saved.kind, "size": saved.size})

    def _verdict(self, accepted: bool, card_id: object) -> None:
        """Réponse explicite (oui/non reconnu par l'app) à UNE carte d'accord précise ; jamais une demande.

        L'app doit nommer la carte à laquelle elle répond : un « oui » dit pour une carte ne vaut pas pour la suivante.
        """
        try:
            wanted = int(str(card_id))
        except ValueError:
            wanted = -1
        if not self.agent.answer_confirmation(wanted, accepted):
            self._json(409, {"ok": False, "error": "cette carte d'accord n'attend plus de réponse"})
            return
        self.bus.emit("user", {"text": "oui" if accepted else "non", "attachments": []})
        self._json(202, {"ok": True, "confirmation": accepted})

    def _unproven_voice_yes(self, body: dict) -> bool:
        """1.76 : vrai si ce « oui » à la voix (corps `verdict`) est refusé (réponse déjà envoyée) faute de preuve de l'app
        pour la carte en attente : la carte reste, Clovis dit pourquoi, l'accord se donne au doigt (202 `finger`). Sans
        carte en attente ou avec un autre identifiant : 409 TOUT DE SUITE (relecture B2 : jamais `_verdict`, qui pourrait
        prendre une carte émise entre ce contrôle et la réponse). Faux : preuve valide pour CETTE carte, on poursuit
        (`_verdict` répond par l'identifiant vérifié). Le « non » n'arrive jamais ici : il vaut toujours."""
        agent = self.agent
        with agent._confirm_lock:
            waiting, current, nonce = agent.awaiting_confirmation, agent.confirm_id, agent_cards.nonce_of(agent)
        try:
            wanted = int(str(body.get("id")))
        except ValueError:
            wanted = -1
        if not waiting or wanted != current:
            self._json(409, {"ok": False, "error": "cette carte d'accord n'attend plus de réponse"})
            return True
        accepted, phrase = voice_proof.accepts(body.get("voice_verdict"), body.get("voice_proof"), current, nonce)
        if accepted:
            return False
        self.bus.emit("reply", {"text": phrase, "expects_answer": False})
        self._json(202, {"ok": False, "finger": True})
        return True

    def _spoken_yes(self, body: dict, text: str) -> bool:
        """1.76 : « oui » DIT (source voix) reconnu dans le texte. Vrai si la réponse est déjà envoyée. La preuve est
        vérifiée pour la carte en attente lue sous le verrou, et c'est CETTE carte (son identifiant) qui est acceptée :
        jamais `answer_pending`, qui prendrait une carte apparue entre-temps. Sans carte en attente : faux, la demande
        suit son chemin ; si une carte apparaît avant qu'elle soit traitée, la file la refuse (`agent_queue.card_reply`)."""
        agent = self.agent
        with agent._confirm_lock:
            waiting, current, nonce = agent.awaiting_confirmation, agent.confirm_id, agent_cards.nonce_of(agent)
        if not waiting:
            return False
        accepted, phrase = voice_proof.accepts(body.get("voice_verdict"), body.get("voice_proof"), current, nonce)
        if not accepted:
            self.bus.emit("reply", {"text": phrase, "expects_answer": False})
            self._json(202, {"ok": False, "finger": True})
            return True
        if not agent.answer_confirmation(current, True):
            return False   # carte close entre-temps (délai, autre réponse) : comme avant, la demande suit son chemin
        self.bus.emit("user", {"text": text, "attachments": []})
        self._json(202, {"ok": True, "confirmation": True})
        return True

    @classmethod
    def _cloud_tts(cls) -> cloud_tts.CloudTts:
        if cls.cloud_tts_client is None:
            cls.cloud_tts_client = cloud_tts.CloudTts(cloud_tts.UsageBook(CONFIG_DIR / cloud_tts.FILE_NAME))
        return cls.cloud_tts_client

    def _voice_synthesize(self, body: dict) -> None:
        config = load_config()
        text = str(body.get("text") or "")
        lang = str(body.get("lang") or i18n.lang_of(config))
        try:
            rate = float(body.get("rate", 1.0))
        except (TypeError, ValueError):
            rate = 1.0
        audio, reason = self._cloud_tts().synthesize(text, config, lang_hint=lang, rate=rate)
        if audio:
            self._send(200, audio, "audio/mpeg")
            return
        status = 204 if reason == "off" else 503
        if status == 204:
            self._send(204, b"", "application/json; charset=utf-8")
        else:
            self._json(status, {"ok": False, "reason": reason})

    def _chat(self, body: dict) -> None:
        self.agent.note_request()   # accueil v2 (section 6, garde 3) : toute demande change le compteur, raccourcis compris
        if isinstance(body.get("verdict"), bool):
            if body["verdict"] and self._unproven_voice_yes(body):   # 1.76 : un « oui » vocal sans preuve ne vaut rien
                return
            self._verdict(body["verdict"], body.get("id"))
            return
        text = str(body.get("text") or "").strip()
        ids = body.get("attachments") or []
        if not isinstance(ids, list) or len(ids) > attachments.MAX_ATTACHMENTS or not all(isinstance(i, str) for i in ids):
            self._json(400, {"error": "pièces jointes invalides (8 maximum)"})
            return
        if len(text) > 4000 or not (text or ids):
            self._json(400, {"error": "message vide ou trop long"})
            return
        try:
            loaded = [attachments.load(attachment_id) for attachment_id in ids]
        except attachments.UnknownAttachment:
            self._json(400, {"error": "pièce jointe inconnue ou expirée"})
            return
        source = body.get("source") if body.get("source") in CHAT_SOURCES else "page"  # absent ou invalide : page
        if source == "voix" and self.trial.active():   # accueil v2 : essai « Hey Jarvis » en cours, rien n'atteint l'agent
            log.info("accueil : essai en cours, demande vocale refusée")
            self._json(409, {"error": "essai en cours"})
            return
        # 22/11 : une ligne par demande reçue (aucune ne se voyait avant) ; nombre de caractères seulement, jamais le texte.
        log.info("demande : source %s, %d caractères, %d pièce(s) jointe(s), après le tour %s", source, len(text),
                 len(ids), self.agent._exchange or "-")
        if not ids and policy.silence_order(text, policy.assistant_name(load_config())):
            # 1.66 : filet de l'ordre de silence (l'app l'a normalement reconnu avant) : rien n'est dit, le modèle n'est pas appelé.
            log.info("silence : ordre reconnu (situation %s, source serveur)",
                     "carte" if self.agent.awaiting_confirmation else "demande" if self.agent.busy else "libre")
            if self.topo_desk is not None:
                self.topo_desk.cancel_wait()
                self.topo_desk.voice("stop", deferred=True)   # topo en lecture : commande « stop », sans parole
            if source == "page":
                self.bus.emit("user", {"text": text, "attachments": []})
            self.agent.submit(text, (), source)
            self._json(202, {"ok": True, "silenced": True})
            return
        if not ids and self.topo_desk is not None and policy.stop_order(text, policy.assistant_name(load_config())):
            self.topo_desk.cancel_wait()   # M3 : un ordre d'arrêt retire aussi le topo qu'une recherche attendait
        if not ids and self.agent.busy and policy.stop_order(text, policy.assistant_name(load_config())):
            # « stop » / « annule tout » pendant une demande : l'agent coupe (et refuse la carte) avant tout verdict.
            self.bus.emit("user", {"text": text, "attachments": []})
            self.agent.submit(text, (), source)
            self._json(202, {"ok": True, "stopped": True})
            return
        verdict = policy.spoken_verdict(text) if not ids else None
        if verdict is True and source == "voix":
            if self._spoken_yes(body, text):   # 1.76 : « oui » dit : preuve de l'app pour CETTE carte, sinon au doigt
                return
        elif verdict is not None and self.agent.answer_pending(verdict):
            self.bus.emit("user", {"text": text, "attachments": []})
            self._json(202, {"ok": True, "confirmation": verdict})
            return
        if not ids and agent_notifs.say_ack(self.agent, text):   # 1.48 L2 : « merci », « bien reçu »… après un avis `important`
            self._json(202, {"ok": True, "ack": True})
            return
        if not ids and self._undo_by_voice(text):   # 1.48 L5 : « annule » dans les 60 s d'une action d'office
            self._json(202, {"ok": True, "undone": True})
            return
        if not ids and self._pc_answer_guard(text):   # 1.41 b : « oui » nu dans les 60 s qui suivent un message du PC
            self._json(202, {"ok": True, "delivered": False, "pc_guard": True})
            return
        # 1.51 : attestation du contrôle de voix (POST authentifié), cette commande seule, et seulement d'une commande VOCALE
        # de l'app : un texte tapé (source « page ») n'est jamais attesté.
        voice_check = body.get("voice_check") if source == "voix" else None
        # 1.51 : « mon topo », « bonjour », « stop » sur un topo en lecture : sans modèle, même pendant un tour ou une carte d'accord
        # (Reprise 2 : `deferred` = ni `user`, ni `idle`, ni phrase fixe, la carte n'est pas touchée).
        if (not ids and self.topo_desk is not None
                and self.topo_desk.voice(text, deferred=bool(self.agent.busy or self.agent.awaiting_confirmation),
                                         check=voice_check, greet=not self._greeting_is_an_answer())):
            self._json(202, {"ok": True, "topo": True})
            agent_intro.after_bonjour(self.agent, text, source)   # accueil v2, moment (c) : « bonjour » seul (F-D7)
            return
        if (not ids and self.routine_desk is not None   # 1.53 : phrase entière d'une routine, juste après le topo
                and self.routine_desk.voice(text, deferred=bool(self.agent.busy or self.agent.awaiting_confirmation),
                                            check=voice_check,
                                            greet=not self._greeting_is_an_answer(fragment_guard.ROUTINE_ANSWER_WINDOW_S))):
            self._json(202, {"ok": True, "routine": True})
            return
        if not ids and self._media_by_voice(text):   # 1.52 : « suivant », « pause », « allume la lampe » : sans modèle
            self._json(202, {"ok": True, "media": True})
            return
        if not ids and (agent_pending.is_parle_like(text) or (
                agent_pending.answers_call(text, policy.assistant_name(load_config())) and self._call_recent())) \
                and self._deliver_by_voice(voice_check):
            self._json(202, {"ok": True, "delivered": True})   # livré par le code : l'événement « user » est déjà émis
            return
        if not ids and agent_pending.is_parle_like(text) and self._parle_without_delivery(agent_pending.is_parle(text), text):
            self._json(202, {"ok": True, "delivered": False, "nothing": True})   # réponse fixe, le modèle n'est pas appelé
            return
        self._sync_briefing_privacy(voice_check)
        self.bus.emit("user", {"text": text, "attachments": [{"name": a.name, "kind": a.kind} for a in loaded]})
        self.agent.submit(text, tuple(ids), source)
        self._json(202, {"ok": True})

    def _sync_briefing_privacy(self, check: object) -> None:
        """1.57 (M3) : un dossier lu reste 600 s dans le contexte du modèle. Si le réglage `copilot_locked_voice` n'est pas
        « toujours », que le téléphone est verrouillé (ou d'état inconnu) et que CETTE demande n'est pas attestée, le dossier
        (données, propositions, réponse par la notification) est masqué pour ce tour ; une demande attestée ou téléphone
        ouvert le rend. Le dossier reste intact. Limite : le drapeau est posé à la réception, pas dans la file ; une demande
        non attestée qui attend derrière un tour peut voir le dossier si une demande attestée arrive entre-temps."""
        try:
            blocked, _ = copilot_voice.gate(policy.setting(load_config(), "copilot_locked_voice"),
                                            bool(self.agent.desk.lock.assumed_locked), check)
            agent_briefing.set_hidden(self.agent, blocked)
        except Exception as error:   # jamais d'échec silencieux dans le sens permissif
            agent_briefing.set_hidden(self.agent, True)
            log.error("copilote : masque du dossier en échec (%s), dossier masqué", type(error).__name__)

    def _media_by_voice(self, text: str) -> bool:
        """1.52 : phrase courte de musique, de volume ou de lampe prise par le code (APRÈS le topo, qui garde « pause »
        quand il joue ; AVANT « parle » et le modèle). Faux : la phrase suit son chemin et rien n'a été fait."""
        desk = self.topo_desk
        return agent_media.by_voice(self.agent, text, load_config(), bool(desk is not None and desk.is_active()))

    def _greeting_is_an_answer(self, window: float = fragment_guard.FOLLOW_WINDOW_S) -> bool:
        """« bonjour » peut être la réponse à une question de Clovis (moins de FOLLOW_WINDOW_S) ou à un appel du copilote :
        la routine du matin ne le prend alors pas, la phrase suit son chemin comme « vas-y »."""
        asked = float(getattr(self.agent, "_question_at", 0.0) or 0.0)
        if asked > 0 and 0 <= self.agent._clock() - asked <= window:
            return True
        return self._call_recent(with_topo=False)

    def _undo_by_voice(self, text: str) -> bool:
        """« annule » : l'action d'office la plus récente de moins de 60 s, si l'agent est libre. Faux sinon (la demande
        suit son chemin : c'est peut-être un ordre d'arrêt)."""
        desk = self.listen_desk
        if (desk is None or self.agent.busy or self.agent.awaiting_confirmation
                or not notif_ack.is_cancel_order(text, policy.assistant_name(load_config()))):
            return False
        reply = desk.undo_latest("voix")
        if reply is None or reply[0] != 200:
            return False
        agent_notifs.say_fixed(self.agent, text, "Annulation incomplète." if reply[1].get("failed") else "Annulé.")
        return True

    def _pc_answer_guard(self, text: str) -> bool:
        """Un « oui » ou un « non » nu, 60 s après un message du PC dit, sans carte ni dossier vivant ni parole de Clovis
        depuis : « Répondez sur le PC. », sans modèle ni carte. Faux : la demande suit son chemin."""
        store, agent = self.pc_store, self.agent
        if store is None or not pc_call.bare_answer(text):
            return False
        if self._call_recent(with_pc=False):   # un dossier ou un rappel vient d'être annoncé : ce « oui » lui répond
            return False
        if not store.guard_active(agent._clock(), getattr(agent, "_replied_at", 0.0)):
            return False
        return agent_pending.say_answer_on_pc(agent, text)

    # ------------------------------------------------------------ annonces du PC (1.41 f)
    def _pc_call(self, body: dict) -> None:
        """`POST /api/pc/call` : éteinte (`pc_link` et `pc_call`), elle répond comme une route inconnue. Sinon : copilote
        actif (403), revalidation (400, 410), puis plage, doublon (409), file de 3 et plafond horaire (429)."""
        store = self.pc_store
        if store is None or not store.enabled():
            self._json(404, {"error": "inconnu"})
            return
        config = load_config()
        if self.copilot is None or policy.copilot_mode(config.get("copilot")) != policy.COPILOT_ON:
            pc_call.refused("copilote")
            self._json(403, {"error": "copilote désactivé"})
            return
        call, reason = pc_call.validate(body, policy.assistant_name(config))
        if call is None:
            pc_call.refused(reason)
            self._json(pc_call.STATUS[reason], {"error": "refus", "reason": reason})
            return
        outcome = store.accept(call)
        if outcome.status != 202:
            self._json(outcome.status, {"error": "refus", "reason": outcome.reason})
            return
        self.copilot.bump()   # réveille le long sondage de l'app : le rang `b9…` y paraît tout de suite
        self._json(202, {"ok": True})

    def _pc_hello(self, body: dict) -> None:
        """`POST /api/pc/hello {n}` : HMAC-SHA256(clé d'appairage, n), pour que l'app prouve ce serveur avant de lui parler."""
        proof = pc_call.hello_proof(load_config()["pair_key"], body.get("n"))
        if proof is None:
            self._json(400, {"error": "corps invalide"})
            return
        self._json(200, {"proof": proof})

    # ------------------------------------------------------------ fiche « Moi » (page de réglages)
    def _self_view(self) -> None:
        store = self.agent.self_accounts
        if store is None:
            self._json(503, {"error": "fiche Moi indisponible"})
            return
        shown = [{"id": a["key"], "label": a["label"], "via": a["via"]} for a in store.entries()]
        have = {a["id"] for a in shown}
        people_store = self.agent.desk.people
        known = people_store.candidates(20) if people_store is not None else []
        # Clé forte seulement : une fiche sans numéro du carnet (nom affiché, copiable) n'est jamais proposée.
        proposed = [{"id": self_accounts.key_of(pid), "label": name} for pid, name in known
                    if self_accounts.key_of(pid) not in have and self_accounts.number_keys(people_store.numbers_of(pid))]
        self._json(200, {"accounts": shown, "candidates": proposed, "max": self_accounts.ACCOUNTS_MAX})

    def _self_change(self, body: dict) -> None:
        """Ajout (une fiche proposée par la page) ou retrait d'un compte : seule la page écrit ici, jamais le modèle."""
        store, action, key = self.agent.self_accounts, body.get("action"), body.get("person")
        if store is None:
            self._json(503, {"error": "fiche Moi indisponible"})
            return
        if action not in ("add", "remove") or not isinstance(key, str) or not SELF_KEY.fullmatch(key):
            self._json(400, {"error": "corps invalide"})
            return
        if action == "remove":
            removed = store.remove(key)
            self._json(200 if removed else 404, {"ok": True} if removed else {"error": "compte inconnu"})
            return
        people_store = self.agent.desk.people
        match = next(((pid, name) for pid, name in (people_store.candidates(people.MAX_PEOPLE) if people_store else [])
                      if self_accounts.key_of(pid) == key), None)
        numbers = people_store.numbers_of(match[0]) if match is not None else ()
        if match is None or not self_accounts.number_keys(numbers):   # sans numéro : jamais dans « Moi »
            self._json(404, {"error": "personne inconnue"})
            return
        outcome = store.add(match[0], match[1], "page", numbers)
        if outcome == "ok":
            self._json(200, {"ok": True})
        else:
            self._json(409 if outcome in ("deja", "plein") else 500, {"error": outcome})

    def _topo(self, method: str, path: str, query: str, body: dict | None = None) -> None:
        reply = topo_routes.handle(self.topo_desk, method, path, query, body, self) or (404, {"error": "inconnu"})
        if reply[0] != topo_routes.HANDLED:   # le MP3 écrit lui-même sa réponse
            self._json(*reply)

    def _routines(self, method: str, path: str, query: str, body: dict | None = None) -> None:
        reply = routine_routes.handle(self.routine_desk, method, path, query, body) or (404, {"error": "inconnu"})
        self._json(*reply)

    def _intro(self, method: str, path: str, query: str, body: dict | None = None) -> None:
        status, payload = (intro_routes.handle(self.agent, self.trial, method, path, query, body)
                           or (404, {"error": "inconnu"}))
        self._json(status, payload)

    def _listen(self, method: str, path: str, query: str, body: dict | None = None) -> None:
        status, payload = listen_routes.handle(self.listen_desk, method, path, query, body) or (404, {"error": "inconnu"})
        self._json(status, payload)

    def _intro_after_config(self, current: dict, changes: dict) -> None:
        """Accueil v2 : fin de l'accueil d'une installation neuve (ni rejeu ni migration) = création du ledger ;
        « Rejouer l'accueil » remet `reduced_later` à 0. Jamais d'exception."""
        store = getattr(self.agent, "intro", None)
        if store is None:
            return
        try:
            if (changes.get("onboarding_done") == "on" and policy.setting(current, "onboarding_done") == "off"
                    and policy.setting(current, "onboarding_replay") != "on" and store.start_fresh()):
                log.info("accueil : ledger créé à la fin de l'accueil")
            if changes.get("onboarding_replay") == "on":
                store.mutate(lambda ledger, today: (intro.reset_reduced(ledger), None))
        except Exception as error:
            log.warning("accueil : ledger non mis à jour (%s)", type(error).__name__)

    def _config(self, body: dict) -> None:
        changes, error = config_changes(body)
        if error:
            self._json(400, {"error": error})
            return
        if not changes:
            self._json(400, {"error": "aucun réglage reconnu"})
            return
        current = load_config()
        if "copilot_apps" in changes and "notif_levels" not in changes:   # 1.48 : ancienne page -> niveaux
            changes = {**changes, "notif_levels": notif_levels.from_copilot_apps(changes["copilot_apps"],
                                                                                 notif_levels.levels_of(current))}
        updated = {**current, **changes}
        backup_error = self._backup_conflict(current, changes)
        if backup_error:
            self._json(400, {"error": backup_error})
            return
        if "llm_provider" in changes and "llm_backup" not in changes:   # un secours devenu principal quitte la liste
            kept = [p for p in policy.setting(current, "llm_backup") if p != changes["llm_provider"]]
            if kept != policy.setting(current, "llm_backup"):
                updated = {**updated, "llm_backup": kept}
        self._intro_after_config(current, changes)
        if changes.get("onboarding_done") == "on" and "onboarding_replay" not in changes:
            updated = {**updated, "onboarding_replay": "off"}   # filet : un accueil fini n'est jamais un rejeu en cours
        if "llm_base_url" in changes and changes["llm_base_url"] != str(current.get("custom_key_url") or ""):
            updated = providers.without_custom_key(updated)   # §3.1 : URL changée -> clé `custom` à ressaisir
        saved = save_config(updated)
        if "server_wakelock" in changes:   # 1.48 L3 : le serveur pose ou retire lui-même son verrou de veille
            power.apply_wakelock(changes["server_wakelock"], policy.setting(current, "server_wakelock"))
        if "notif_levels" in changes:
            if self.copilot is not None:   # 1.69 : appli décochée = ses dossiers ouverts ou prêts sont annulés sans rien dire
                self.copilot.drop_packages(set(notif_levels.active_apps(current)) - set(notif_levels.active_apps(updated)))
            if self.waker is not None:
                self.waker.poke()   # l'app voit ses niveaux changer par le canal d'attente
        if changes.get("copilot") == policy.COPILOT_OFF and self.copilot is not None:
            self.copilot.clear()
        if self.pc_store is not None and (changes.get("copilot") == policy.COPILOT_OFF
                                          or "off" in (changes.get("pc_link"), changes.get("pc_call"))):
            self.pc_store.clear()   # 1.41 f : un réglage coupé vide la file
        if "onboarding_step" in changes:
            self.bus.emit("onboarding_step", {"n": changes["onboarding_step"]})
        view = policy.settings_view(saved)
        self._json(200, {"ok": True, "settings": view, "confirm_mode": view["confirm_mode"],
                         "follow_up_mode": view["follow_up_mode"], "copilot": view["copilot"]})

    @staticmethod
    def _backup_conflict(current: dict, changes: dict) -> str | None:
        """1.62 (B1) : le principal ne peut pas être aussi un secours (message qui nomme la clé), sinon None."""
        if "llm_backup" not in changes:
            return None
        principal = changes.get("llm_provider", policy.setting(current, "llm_provider"))
        if principal in changes["llm_backup"]:
            return "llm_backup ne doit pas contenir le fournisseur principal (%s)" % principal
        return None

    def do_POST(self) -> None:
        if handoff.handle(self):   # 1.74 passation : requêtes signées de l'app, avant `_authorized`
            return
        if not self._authorized():
            self._json(401, {"error": "clé d'appairage absente ou invalide", "host": runtime.server_host()})   # relecture 02 : l'application distingue ainsi son serveur de Termux
            return
        path, _, query = self.path.partition("?")
        if path == "/api/upload":
            self._upload(query)
            return
        body = self._body()
        if body is None:
            self._json(400, {"error": "corps invalide" if path == "/api/copilot/deliver" else "corps de requête invalide"})
            return
        if path.startswith(listen_routes.PREFIX):
            self._listen("POST", path, "", body)
        elif intro_routes.is_route(path):
            self._intro("POST", path, "", body)
        elif path.startswith(topo_routes.PREFIX):
            self._topo("POST", path, "", body)
        elif path == routine_routes.ROOT or path.startswith(routine_routes.ROOT + "/"):
            self._routines("POST", path, "", body)
        elif path == "/api/audio/control":
            self._json(*audio_now.control(self.topo_desk, body))   # 1.60 : pause / reprise / couper du mini-lecteur
        elif path == "/api/voice/synthesize":
            self._voice_synthesize(body)
        elif path == "/api/chat":
            self._chat(body)
        elif path == "/api/copilot/deliver":
            self._copilot_deliver(body)
        elif path == "/api/copilot/notify":
            self._copilot_notify(body)
        elif path == "/api/pc/call":
            self._pc_call(body)
        elif path == "/api/pc/hello":
            self._pc_hello(body)
        elif path == "/api/self":
            self._self_change(body)
        elif path == "/api/style/examples":
            self._style_examples(body)
        elif path == "/api/style/forget":
            self._style_forget(body)
        elif path == "/api/outbox/take":
            self._outbox_take(body)
        elif path == "/api/outbox/result":
            self._outbox_result(body)
        elif path == "/api/device/lock":
            self._device_lock(body)
        elif path == "/api/device/power":
            self._device_power(body)
        elif path in ("/api/google/connect", "/api/google/disconnect", "/api/google/mail/undo", "/api/google/callback",
                      "/api/google/drive/connect", "/api/google/drivefile/connect", "/api/google/extra/connect",
                      "/api/google/extra/disconnect"):
            self._google_post(path, body)
        elif path == "/api/home/cast/scan":
            self._home_cast_scan()
        elif path == "/api/home/cast/report":
            self._home_cast_report(body)
        elif path == "/api/access/changed":
            self._access_changed(body)
        elif path == "/api/said":
            self._said(body)
        elif path == "/api/llm/key":
            self._llm_key(body)
        elif path == "/api/llm/test":
            self._llm_test(body)
        elif self.path == "/api/stop":
            self.agent.note_request()   # accueil v2 (section 6, garde 3)
            if body.get("silence") is True or body.get("voice") is True:   # 1.66 : dit à la voix, muet (ni formule ni modèle)
                self.agent.submit("silence", (), "voix")
            else:
                self.agent.stop()
            if self.topo_desk is not None:
                self.topo_desk.cancel_wait()   # M3 : le bouton STOP retire aussi l'attente du topo
            self._json(200, {"ok": True})
        elif self.path == "/api/confirm":
            try:
                self.agent.answer_confirmation(int(body.get("id") or 0), body.get("accepted") is True)
            except (TypeError, ValueError):
                self._json(400, {"error": "identifiant invalide"})
                return
            self._json(200, {"ok": True})
        elif self.path == "/api/reset":
            # Sujets ouverts -> sans_suite (résumé de repli), historique vidé, résumés gardés ; dossier copilote oublié.
            self.agent.reset()
            if self.topo_desk is not None:
                self.topo_desk.cancel_wait()   # M3 : nouvelle conversation = plus de topo en attente
            attachments.purge(0)
            self._json(200, {"ok": True})
        elif self.path == "/api/config":
            self._config(body)
        else:
            self._json(404, {"error": "inconnu"})


def build_agent(bus: EventBus) -> tuple[Agent, journal.Journal]:
    """Agent avec son journal (~/.clovis/journal, défaut du processus pour le copilote) et sa mémoire persistante.

    Le gardien de la mémoire tourne dans son propre fil (file FIFO) ; la maintenance du journal aussi (serve)."""
    privacy.private_dir(CONFIG_DIR)
    journal_obj = journal.Journal(CONFIG_DIR / JOURNAL_DIR_NAME, load_config)
    journal.configure(journal_obj)
    memory_obj = Memory(CONFIG_DIR / MEMORY_FILE_NAME, load_config, journal_obj=journal_obj)
    access_desk = agent_access.AccessDesk(path=CONFIG_DIR / agent_access.STATE_FILE_NAME)   # ids et dates seulement
    notes_store = notes.NotesStore(CONFIG_DIR / notes.FILE_NAME, load_config)   # lot L4 : même dossier, 600
    agent_obj = Agent(load_config, bus.emit, memory=memory_obj, journal_obj=journal_obj,
                      access_desk=access_desk, notes_store=notes_store, save_config=save_config)
    agent_obj.self_accounts = self_accounts.SelfAccounts(CONFIG_DIR / self_accounts.FILE_NAME)   # fiche « Moi » : 600
    agent_obj._style = style_store.StyleStore(CONFIG_DIR / style.FILE_NAME, load_config)   # 1.35 : style d'écriture, 600
    agent_obj._reminders = reminders.Reminders(CONFIG_DIR / reminders.FILE_NAME, load_config)   # rappels datés : 600
    agent_obj._cast = ClovisHandler._cast_registry()   # 2.14 : appareils Cast Wi-Fi partagés avec l'API
    return agent_obj, journal_obj


def wire_notifications(watcher: Copilot, agent_obj: Agent, bus: EventBus) -> None:
    """1.48 : registre, économiseur, canal d'attente unique, veille sans sondage, Google, verrou de veille. Tout est posé
    sur le copilote et l'agent ; sans Google (modules absents ou compte non relié) le serveur démarre comme avant."""
    config = load_config()
    ledger = notif_ledger.Ledger(CONFIG_DIR / notif_ledger.FILE_NAME)
    log.info(ledger.startup_line())
    state, waker = power.PowerState(), notif_wait.Waker()
    ClovisHandler.ledger, ClovisHandler.power_state, ClovisHandler.waker = ledger, state, waker
    watcher.ledger, watcher.power, watcher.waker, watcher.label_of = ledger, state, waker, ClovisHandler.label_of
    agent_obj.desk.outbox.waker = agent_obj.waker = waker
    state.subscribe(lambda saver: None if saver else watcher.release_held())
    state.subscribe(lambda saver: waker.poke())
    hub = google_wiring.GoogleHub(CONFIG_DIR, load_config, watcher, ledger, watcher.cached_names,
                                  own_line=lambda text: own_line.emit(bus.emit, text))   # 1.69 : publicités rangées -> fil
    ClovisHandler.google = hub
    desk = topo.TopoDesk(CONFIG_DIR / "topo", hub, load_config, bus)   # 1.51 : MP3 privé (700), état 600
    desk.waker, desk.publish = waker, watcher.bump
    desk.say_fixed = lambda user_text, spoken: agent_notifs.say_fixed(agent_obj, user_text, spoken)
    desk.on_locked_read = lambda reason: agent_intro.note_locked_read(agent_obj, reason)   # accueil v2 : `controle_eteint`
    desk.locked = lambda: agent_obj.desk.lock.assumed_locked   # voix + verrouillé (ou inconnu) : le topo ne démarre pas
    # 1.58 (filet) : avant de refuser « verrouillé », une relecture de l'écran par le pont (2 s au plus)
    desk.verify_unlock = lock_check.screen_verifier(agent_obj.desk.lock, load_config)
    desk.busy = lambda: bool(agent_obj.busy or agent_obj.awaiting_confirmation)   # « bonjour » : pas de lecture en pleine carte
    desk.listening = lambda: bool(ClovisHandler.listen_desk and ClovisHandler.listen_desk.is_open())   # 1.71 : écoute muette ouverte (vérification de départ du topo)
    ClovisHandler.topo_desk = topo_routes.install_auto(desk, hub)   # 19.4 : topo autonome ; n'empêche jamais le démarrage
    routine_desk = routines.RoutineDesk(CONFIG_DIR / routines.FILE_NAME, load_config, topo=desk, hub=hub,
                                        say_fixed=lambda user_text, spoken: agent_notifs.say_fixed(agent_obj, user_text, spoken),
                                        background=True,   # 202 tout de suite, la routine tourne dans son fil
                                        is_busy=lambda: bool(agent_obj.busy or agent_obj.awaiting_confirmation))
    desk.routine_owns_bonjour = routine_desk.topo_serves_bonjour   # 1.53 : r1 éteinte ou modifiée = le topo laisse la phrase
    ClovisHandler.routine_desk = routine_desk
    agent_obj._topo = desk   # 1.58 : l'outil `topo` du modèle (offert seulement quand le topo est actif)
    agent_obj._routines = routine_desk   # 1.58 : l'outil `routine` du modèle (porte lexicale, gardes, carte d'accord)
    watcher.google_connected, watcher.gmail_trigger = hub.connected, hub.request_sync
    agent_obj._ledger, agent_obj._google, agent_obj._label_of = ledger, hub, ClovisHandler.label_of
    agent_obj._on_ack = lambda ident: copilot_triage_ack(watcher, ident)
    nw = NotificationWatcher(bus, watcher, ClovisHandler.agent._reminders,
                             lambda: notif_wait.listener_granted(agent_obj.access))
    ClovisHandler.notif_watcher = nw
    phone_bridge.on_reconnect(lambda: nw.request_reread("reconnexion"))
    power.apply_wakelock_at_start(policy.setting(config, "server_wakelock"))


def copilot_triage_ack(watcher: Copilot, ident: str) -> None:
    from . import copilot_triage
    copilot_triage.settle_ack(watcher, ident)


def retention_jobs(memory_obj: Memory | None, people_store: people.People | None) -> tuple:
    """Durées de vie tenues par le fil de maintenance (6 h), même sans nouvel échange ni nouvelle note : sujets de
    `memory.json` (expiration, `memory_days`) et notes de `people.json` (`memory_days`)."""
    jobs = []
    if memory_obj is not None:
        jobs.append(memory_obj.housekeeping)
    if people_store is not None:
        jobs.append(people_store.purge)
    return tuple(jobs)


# 1.30 : le port sert de verrou. Deux lancements rapprochés (démarrage du téléphone, app, copilote…) passaient tous
# deux le `curl` de `clovis-server` ; le second bâtissait tout l'agent puis tombait sur « Address already in use ».
BIND_WAIT_S = 15.0   # un premier serveur mort pendant sa mise en route est relayé dans ce délai : jamais sans serveur
BIND_STEP_S = 1.0
_ADDR_IN_USE = frozenset({errno.EADDRINUSE, getattr(errno, "WSAEADDRINUSE", 10048)})


def open_server(wait_s: float = BIND_WAIT_S, step_s: float = BIND_STEP_S) -> ThreadingHTTPServer | None:
    """Ouvre le port AVANT toute mise en route. None : un autre serveur le tient encore après `wait_s` (ce
    lancement est de trop) ; toute autre erreur remonte telle quelle."""
    deadline = time.monotonic() + wait_s
    while True:
        try:
            return ThreadingHTTPServer((HOST, PORT), ClovisHandler)
        except OSError as exc:
            if exc.errno not in _ADDR_IN_USE:
                raise
            if time.monotonic() >= deadline:
                return None
        time.sleep(step_s)


def serve() -> None:
    logging.basicConfig(level=logging.INFO, format=lifecycle.LOG_FORMAT)
    server = open_server()
    if server is None:
        log.info("serveur déjà lancé : ce lancement s'arrête")
        return
    if runtime.server_host() == runtime.HOST_APP:   # 1.73 (R12) : clé d'appairage déposée par l'app, avant toute lecture
        pairing_pending.adopt(CONFIG_DIR, load_config, save_config)
    load_config()
    key_health.configure(CONFIG_DIR / "key_health.json")   # 1.62 : état des clés, 600, sans clé ni aperçu
    migrate_notif_levels()
    migrate_pro_apps()
    settle_onboarding()
    settle_welcome()
    attachments.purge(UPLOAD_MAX_AGE_S)
    bus = EventBus()
    ClovisHandler.bus = bus
    llm_failover.NOTIFIER = bus.emit   # 1.62 : événement `llm_failover` et phrase de bascule
    ClovisHandler.agent, journal_obj = build_agent(bus)
    ClovisHandler.agent.intro = intro_store.IntroStore(CONFIG_DIR / intro_store.FILE_NAME, load_config)   # 600, ids seulement
    people_store = people.People(CONFIG_DIR / PEOPLE_FILE_NAME, load_config)
    desk = ClovisHandler.agent.desk
    watcher = Copilot(load_config, bus.emit, CONFIG_DIR / copilot.STATE_FILE_NAME, people_store=people_store,
                      recent_index=desk.recent)
    desk.people = people_store
    desk.set_book(watcher.cached_contacts)
    ClovisHandler.copilot = watcher
    ClovisHandler.reminder_store = ClovisHandler.agent._reminders
    ClovisHandler.pc_store = pc_call.PcCalls(load_config)   # 1.41 f : éteint tant que pc_link et pc_call sont coupés
    wire_notifications(watcher, ClovisHandler.agent, bus)
    notes_store = listen_notes.ListenNotes(CONFIG_DIR / listen_notes.FILE_NAME)
    ClovisHandler.listen_desk = listen.ListenDesk(
        load_config, notes_store, emit=bus.emit, context=current_context,
        agenda=ClovisHandler.google, undo_job=ClovisHandler.agent.desk.outbox.add_listen_undo)
    ClovisHandler.agent._listening = ClovisHandler.listen_desk.is_open   # 1.62 C2 (d) : écoute ouverte = jamais l'écran
    ClovisHandler.agent._listen_kept = lambda: notes_store.list(strict=True)   # 1.72 D2-a : lecteur neutre ; fichier illisible = exception
    watcher.self_accounts = ClovisHandler.agent.self_accounts   # pas de note par personne pour ses propres comptes
    # ligne « dossiers prêts » du prompt ; 17/11 : rappels prêts compris, et âge du plus récent (appel du copilote)
    ClovisHandler.agent._pending_info = lambda: agent_pending.call_summary(watcher, ClovisHandler.reminder_store,
                                                                           READY_ROWS)
    if ClovisHandler.agent.memory is not None:
        ClovisHandler.agent.memory.set_people_search(people_store.search)   # recall : notes par personne (copilot_cross)
    ClovisHandler.agent.set_briefing_reply_hook(watcher.mark_replied)
    log.info("copilote : serveur démarré (boot %s)", watcher.boot)
    stop = threading.Event()
    handoff.arm(stop, CONFIG_DIR)
    threading.Thread(target=ClovisHandler.notif_watcher.run, args=(stop,), daemon=True, name="clovis-watch").start()
    threading.Thread(target=analyze_loop, args=(watcher, stop, ClovisHandler.agent._style), daemon=True,
                     name="clovis-copilot").start()
    threading.Thread(target=style_harvest.loop, args=(ClovisHandler.agent._style, stop, desk.book), daemon=True,
                     name="clovis-style").start()   # 1.35 : SMS envoyés, 60 s après le départ puis toutes les 6 h
    threading.Thread(target=style_learn.loop, args=(ClovisHandler.agent._style, stop, load_config, desk.book),
                     daemon=True, name="clovis-style-learn").start()   # 1.63 : portrait appris seul, jamais dans une requête
    jobs = retention_jobs(ClovisHandler.agent.memory, people_store)
    threading.Thread(target=journal.maintenance_loop, args=(journal_obj, stop), kwargs={"jobs": jobs}, daemon=True,
                     name="clovis-journal").start()
    ClovisHandler.topo_desk.start()   # relève du Drive : 07:00 à 11:55, toutes les 5 minutes, sans réseau hors de cette plage
    log.info("hôte : %s ; autorités TLS : %s", runtime.server_host(), lifecycle.tls_summary(runtime.ca_file()))
    log.info("Clovis %s écoute sur http://%s:%d", version_file.VERSION, HOST, PORT)
    lifecycle.set_stopper(lambda: server.shutdown())   # 1.69 (R13) : posé après la mise en place, jamais orphelin
    lifecycle.install_signal_handler()   # `app` seulement, fil principal seulement
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        log.info("arrêt demandé")
    finally:
        lifecycle.set_stopper(None)
        stop.set()
        ClovisHandler.listen_desk.close()   # minuteur de l'écoute muette
        ClovisHandler.topo_desk.close()   # fil de relève du topo
        if ClovisHandler.google is not None:
            ClovisHandler.google.close()   # écouteur OAuth temporaire
        server.server_close()
