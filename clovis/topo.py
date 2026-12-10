"""1.51 : le « bureau » du topo audio du matin, côté serveur (Termux). Bibliothèque standard seule.

Le PC copie `topo-AAAA-MM-JJ.mp3` puis `topo-AAAA-MM-JJ.json` dans le dossier Drive « Clovis-topo ». Ce bureau les lit
(lecture seule, `google_drive`), vérifie la fiche, le nombre d'octets et l'empreinte SHA-256, garde le MP3 dans un
dossier privé jusqu'à ce que l'app l'ait copié (`taken`), et décide (`topo_rules`) quoi faire au déverrouillage.

L'audio est un contenu privé : il ne va ni au modèle, ni au journal Clovis, ni à la mémoire, ni au PC. Le journal ne porte
que des nombres, des raisons courtes et la date du jour. Rien n'est jamais supprimé, déplacé ni renommé dans le Drive.
Contrat : notes internes.
"""
from __future__ import annotations

import hashlib
import json
import logging
import os
import re
import threading
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Callable

from . import google_drive, policy, privacy, topo_brief, topo_rules, topo_weather, topo_zone
from .google_auth import GoogleError
from .i18n import lang_of
from .topo_arrival import ArrivalMixin
from .topo_pc import PcFetch
from .topo_rules import Card

log = logging.getLogger("clovis.topo")

STATE_FILE = "state.json"
TMP_DIR = "tmp"
KEEP_DAYS = 3             # jours d'état gardés, et MP3 au plus sur le serveur
PART_MAX_AGE_S = 24 * 3600
ACTIVE_TTL_S = 1800.0     # « stop » / « pause » ne visent le topo que s'il a donné signe de vie depuis moins de 30 min
PLAY_STALE_S = 90.0       # lecture « en cours » sans événement `position` depuis 90 s : l'app a pu mourir, elle est arrêtée
PAGE_COMMAND_TTL_S = 12.0   # 1.60 : une commande de la page meurt peu après l'abandon de la page (10 s) : jamais jouée après « n'a pas répondu »
COMMAND_TTL_S = 60.0      # une commande vue plus tard que cela n'est plus rejouée (l'app oublie son dernier numéro)
SLOT_S = 300              # créneaux de relève : 07:00, 07:05 … 11:55
WAKE_CAP_S = 60.0
REFUSALS_MAX = 3
EVENTS = frozenset({"start", "position", "pause", "end", "stop"})
CAUSE_RE = re.compile(r"^[a-z_-]{0,20}$")
BINARY = getattr(os, "O_BINARY", 0)

NOT_YET = "Pas de topo pour l'instant."
INACTIVE = "Le topo n'est pas activé : ajoutez l'accès au Drive dans les réglages."
NO_DRIVE = "L'accès au Drive n'est pas accordé."
LOCKED = "Déverrouillez pour écouter votre topo."
NOT_READY = "Votre topo n'est pas encore prêt."
SPOILED = "Le topo du jour est arrivé abîmé."
FAILURE_PHRASES = {   # une phrase fixe par cause d'échec de Google : jamais un code, jamais un message du fournisseur
    "api_coupee": "Le Drive refuse l'accès : l'API Drive n'est pas activée dans le projet Google.",
    "portee": "L'accès au Drive n'a pas été accordé.",
    "http_403": "Google a refusé l'accès au Drive.",
    "revoked": "L'accès Google a expiré. Reconnectez Google dans les réglages.",
    "bad_client": "L'accès Google n'est plus valable. Reconnectez Google dans les réglages.",
}
BACKOFF_S = {"api_coupee": 3600.0, "portee": 3600.0, "http_403": 1800.0, "revoked": 3600.0, "bad_client": 3600.0,
             "quota": 900.0}   # erreurs qui durent : plus de relève du minuteur ni du déverrouillage avant ce délai
DEMAND_RETRY_S = 60.0          # une demande à la voix peut réessayer après une minute
FOLDER_RETRY_S = 600.0         # dossier absent ou en double : nouvelle recherche toutes les 10 minutes au plus
ALREADY = "Vous avez déjà écouté votre topo. Dites mon topo pour le réécouter."
BONJOUR_WAIT_S = 90.0     # « bonjour » ou « mon topo » sans topo : s'il arrive dans les 90 s, il est joué
EVENING_HOUR = 18
# 29/11 : « mon topo » en une seule demande. Une phrase fixe par issue : jamais un code, jamais « pas encore prêt » pour un échec.
SEARCHING = "Je vais le chercher."
NO_TOPO_TODAY = "Pas de topo aujourd'hui dans votre Drive."
PREPARING = "Je prépare le topo du matin, il sera prêt dans quelques minutes."
DAMAGED = "Le topo du jour est abîmé."
QUOTA = "Google limite les demandes au Drive pour le moment."
UNREACHABLE = "Je n'arrive pas à joindre le Drive."
UNLINKED = "Le compte Google n'est plus relié. Reconnectez-le dans les réglages."
LATE = "Votre topo est arrivé. Dites mon topo pour l'écouter."
TELL_TRIES = 10           # phrase d'issue dite pendant un tour de l'agent : nouvel essai toutes les 1,5 s
TELL_RETRY_S = 1.5
ARRIVAL_TRIES = 40        # M1 : lecture « mon topo » arrivée pendant un tour : nouvel essai toutes les 1 s (40 s au plus)
ARRIVAL_RETRY_S = 1.0
START_CHECK_S = 10.0      # 1.71 L1-b : lecture demandée sans `start` de l'app dans ce délai : Clovis le dit
START_CHECK_MAX_S = 40.0   # 1.71 C2 : la vérification attend la voix et le travail, 40 s au plus (4 s de réponse + 30 s de garde de voix + marge)
SPEECH_RECENT_S = 5.0     # 1.71 L1-c : une phrase dite il y a moins de 5 s : la lecture attend sa fin (clé `after_event`)
NOT_STARTED = "Le topo n'a pas démarré."
LIFE_EVENTS = frozenset({"start", "position"})   # 1.71 C1 : signes de vie de la lecture (la reprise est un `start`)
STOPPING_ACTIONS = frozenset({"stop", "pause"})   # 1.71 C3 : ces commandes annulent une lecture mise en attente
CHECKED_CAUSES = frozenset({"voix", "bonjour", "routine"})   # causes d'un `play` dont le départ est vérifié

_DAY_DEFAULT = {"card": None, "received_at": 0, "taken": False, "auto_played_sha": [], "proposed_sha": "",
                "notified_sha": "", "position_s": 0, "playing": False, "paused": False, "finished": False,
                "refusals": 0, "received_cause": "", "event_at": 0.0, "proposal_since": 0.0, "proposal_until": 0.0,
                "source": "pc"}


class _HashSink:
    """Fichier ouvert + SHA-256 au fil de l'eau (le MP3 n'est jamais relu en entier en mémoire)."""

    def __init__(self, handle: object) -> None:
        self.handle, self.digest, self.count = handle, hashlib.sha256(), 0

    def write(self, block: bytes) -> None:
        self.handle.write(block)
        self.digest.update(block)
        self.count += len(block)


class _BytesSink:
    def __init__(self) -> None:
        self.data = bytearray()

    def write(self, block: bytes) -> None:
        self.data += block


def topo_id(date: str) -> str:
    """Identifiant de la ligne du copilote : `b7` + AAAAMMJJ."""
    return "b7" + date.replace("-", "")


class TopoDesk(PcFetch, ArrivalMixin):
    def __init__(self, directory: Path, hub: object, get_config: Callable[[], dict], bus: object,
                 clock: Callable[[], float] = time.time, mono: Callable[[], float] = time.monotonic,
                 drive: object = google_drive, stream_fetch: object = None) -> None:
        self.dir = Path(directory)
        privacy.private_dir(self.dir)
        privacy.private_dir(self.dir / TMP_DIR)
        self._hub, self._get_config, self._bus = hub, get_config, bus
        self._clock, self._mono, self._drive, self._stream = clock, mono, drive, stream_fetch
        self._lock = threading.RLock()
        self._state = self._load()
        self._running = False
        self._unlock_at: float | None = None
        self._topo_pending: dict | None = None        # lecture « mon topo » arrivée pendant un tour : nouvel essai à la fin du tour
        self._bonjour_wait: dict | None = None        # « bonjour » ou « mon topo » sans topo : {"until", "locked_ok", "source"}, usage unique
        self._cause = ""                              # cause de la relève en cours (pour `received_cause`)
        self._command: dict | None = None
        self._start_check: "threading.Timer | None" = None   # 1.71 : vérification de départ en attente
        self._start_seq = 0                                  # numéro de la commande vérifiée (0 = aucune)
        self._start_date = ""                                # 1.71 C1 : jour de la commande vérifiée
        self._start_armed_at = 0.0                           # 1.71 C2 : heure (monotone) du premier armement de ce numéro
        self._deferred_post: dict | None = None              # 1.71 L1-d : lecture dite pendant un tour, posée à sa fin
        self._proposal: dict | None = self._restore_proposal()
        self._last_fetch: dict | None = None
        self._failure: dict | None = None             # dernière erreur de Google du jour : {"code", "date", "at"}
        self._refused: set[tuple[str, str]] = set()   # (date, empreinte de la fiche) déjà comptées comme refus
        self._folder_miss: float | None = None        # heure (monotone) de la dernière recherche du dossier sans résultat
        self._unlock_seen: float | None = None        # déverrouillage vu pendant une relève en cours
        self._last_slot = ""
        self.auto: object | None = None             # 19.4 : topo autonome (`topo_morning.TopoMorning`), posé par le serveur
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self.waker: object | None = None            # réveille le canal d'attente (`notif_wait.Waker`)
        self.publish: Callable[[], None] | None = None   # réveille le long sondage du copilote (ligne `b7…`)
        self.on_locked_read: Callable[[str], None] | None = None   # accueil v2 : lecture bloquée (raison), carte `speaker_check`
        self.say_fixed: Callable[[str, str], bool] | None = None   # phrase fixe dite par le code (événements user, reply, idle)
        self.locked: Callable[[], bool] | None = None   # téléphone verrouillé ? (état du serveur ; absent ou illisible = verrouillé)
        # 1.58 (filet) : relit l'écran par le pont avant un refus « verrouillé » (un essai, 2 s au plus) ; absent = pas de relecture
        self.verify_unlock: Callable[[], bool] | None = None
        self.listening: Callable[[], bool] | None = None   # 1.71 : écoute muette ouverte ? absent = non
        self.busy: Callable[[], bool] | None = None     # agent occupé (tour ou carte d'accord) ? absent = libre
        self.routine_owns_bonjour: Callable[[], bool] | None = None   # 1.53 : faux = « bonjour » n'est plus servi ici (routine r1)
        self._weather_now: tuple[float, dict] | None = None
        self._weather_fetching = False

    # ------------------------------------------------------------------ état
    def _load(self) -> dict:
        try:
            value = json.loads((self.dir / STATE_FILE).read_text(encoding="utf-8"))
        except (OSError, ValueError):
            value = {}
        value = value if isinstance(value, dict) else {}
        days = value.get("days") if isinstance(value.get("days"), dict) else {}
        return {"version": 1, "folder_id": str(value.get("folder_id") or ""), "folder_day": str(value.get("folder_day") or ""),
                "tz_offset_min": value.get("tz_offset_min") if type(value.get("tz_offset_min")) is int else None,
                "rev": value.get("rev") if type(value.get("rev")) is int else 0,
                "cmd_seq": value.get("cmd_seq") if type(value.get("cmd_seq")) is int else 0,
                "days": {d: self._clean_day(v) for d, v in days.items()
                         if isinstance(d, str) and re.fullmatch(r"\d{4}-\d{2}-\d{2}", d) and isinstance(v, dict)}}

    @staticmethod
    def _clean_day(value: dict) -> dict:
        day = {**_DAY_DEFAULT, **{k: value[k] for k in _DAY_DEFAULT if k in value}}
        day["auto_played_sha"] = [s for s in day["auto_played_sha"] if isinstance(s, str)] \
            if isinstance(day["auto_played_sha"], list) else []
        for key in ("event_at", "proposal_since", "proposal_until"):
            day[key] = float(day[key]) if isinstance(day[key], (int, float)) and not isinstance(day[key], bool) else 0.0
        day["received_cause"] = day["received_cause"] if isinstance(day["received_cause"], str) else ""
        day["source"] = day["source"] if day["source"] in ("pc", "auto") else "pc"   # 19.4 : « auto » = fabriqué ici
        if Card.from_dict(day["card"]) is None:
            day["card"] = None
        return day

    def _restore_proposal(self) -> "dict | None":
        """Une proposition encore vivante avant un redémarrage du serveur : reprise avec le temps qu'il lui restait
        (échue, elle donne sa commande `notify` au premier pas du minuteur)."""
        today = self._now_local().date().isoformat()
        day = self._state["days"].get(today)
        card = Card.from_dict(day["card"]) if day else None
        if card is None or day["proposal_until"] <= 0 or day["proposed_sha"] != card.sha256 \
                or day["notified_sha"] == card.sha256:
            return None
        now = self._clock()
        return {"date": card.date, "sha": card.sha256, "created": self._mono() - max(0.0, now - day["proposal_since"]),
                "until": self._mono() + (day["proposal_until"] - now)}

    def _drop_proposal(self, day: "dict | None") -> None:
        """Retire la proposition vivante (accord, lecture partie seule, expiration) et son marquage sur disque."""
        self._proposal = None
        if day is not None:
            day["proposal_until"] = day["proposal_since"] = 0.0

    def _save(self) -> None:
        try:
            privacy.write_atomic(self.dir / STATE_FILE, json.dumps(self._state, ensure_ascii=False))
        except OSError as error:
            log.warning("topo : état non écrit (%s)", type(error).__name__)

    def _day(self, date: str, create: bool = False) -> "dict | None":
        days = self._state["days"]
        if date not in days and create:
            days[date] = dict(_DAY_DEFAULT, auto_played_sha=[])
        return days.get(date)

    def _touch(self) -> None:
        """Nouvelle révision : l'app la voit dans `/api/wait` (paramètre `topo`)."""
        self._state["rev"] += 1
        self._save()
        poke = getattr(self.waker, "poke", None)
        if callable(poke):
            poke()

    def _expire_playing(self) -> None:
        """Une lecture « en cours » sans événement depuis 90 s est arrêtée : pause à la dernière position connue.
        Rien ne rejoue seul (`auto_played_sha` n'est pas touché : R4)."""
        now, changed = self._clock(), False
        for date, day in self._state["days"].items():
            if day["playing"] and now - day["event_at"] > PLAY_STALE_S:
                day["playing"], day["paused"], changed = False, True, True
                log.info("topo : lecture %s considérée arrêtée (position %d s, sans signe depuis plus de %d s)", date,
                         day["position_s"], int(PLAY_STALE_S))
        if changed:
            self._save()

    def _is_locked(self) -> bool:
        """Absent (non branché) ou illisible = verrouillé : la garde ne se relâche jamais en silence."""
        check = self.locked
        if not callable(check):
            return True
        try:
            return bool(check())
        except Exception as error:  # noqa: BLE001
            log.warning("topo : verrou illisible (%s)", type(error).__name__)
            return True

    def _verify_unlock(self, check: object, locked_hint: bool = False) -> None:
        """1.58 : avant une lecture demandée (voix, outil, « bonjour », « parle »), si le serveur se croit verrouillé et que
        la garde fermerait, UNE relecture de l'écran par le pont (bornée par le vérificateur). Jamais sous le verrou du
        bureau (le fil qui le tient n'attend pas), jamais contre un « verrouillé » dit par l'app dans la requête même."""
        verify = self.verify_unlock
        owned = getattr(self._lock, "_is_owned", None)
        if locked_hint or not callable(verify) or (callable(owned) and owned()):
            return
        if not self._is_locked() or not self._gate_would_close(check):
            return
        try:
            verify()
        except Exception as error:  # noqa: BLE001 - un vérificateur en panne laisse le refus tel quel
            log.warning("topo : vérification du verrou en échec (%s)", type(error).__name__)

    def _gate_would_close(self, check: object) -> bool:
        """Même règle que `_locked_gate`, sans journal : la garde fermerait-elle un téléphone verrouillé ?"""
        mode = policy.setting(self._config(), "topo_locked_voice")
        if mode == "toujours":
            return False
        return mode == "jamais" or not (isinstance(check, str) and check == "accepte")

    @property
    def rev(self) -> int:
        with self._lock:
            return int(self._state["rev"])

    # ------------------------------------------------------------------ heure
    def _tz(self) -> "timezone | None":
        offset = self._state.get("tz_offset_min")
        return timezone(timedelta(minutes=offset)) if type(offset) is int else None

    def _now_local(self) -> datetime:
        tz = self._tz()
        return datetime.fromtimestamp(self._clock(), tz) if tz else datetime.fromtimestamp(self._clock()).astimezone()

    def clock_ok(self, now_local: datetime) -> bool:
        """Heure de l'app à 5 minutes de l'horloge du serveur au plus (`now_local` porte son décalage)."""
        return topo_rules.clock_ok(now_local, datetime.fromtimestamp(self._clock(), now_local.tzinfo))

    def note_offset(self, now_local: datetime) -> None:
        offset = now_local.utcoffset()
        if offset is None:
            return
        minutes = int(offset.total_seconds() // 60)
        with self._lock:
            if self._state.get("tz_offset_min") != minutes:
                self._state["tz_offset_min"] = minutes
                self._save()

    # ------------------------------------------------------------------ activité
    def inactive_reason(self) -> str:
        """"" si le topo est actif, sinon off, google_indisponible, non_relie ou drive_scope."""
        config = self._config()
        if policy.setting(config, "topo_mode") != "on":
            return "off"
        hub = self._hub
        if hub is None or getattr(hub, "auth", None) is None:
            return "google_indisponible"
        if not hub.connected():
            return "non_relie"
        if not hub.has_scope("drive") and not self._auto_on(config):
            return "drive_scope"   # le topo autonome n'a pas besoin de l'accès Drive du PC
        return ""

    @staticmethod
    def _auto_on(config: dict) -> bool:
        """Le réglage `topo_auto` est allumé (clé inconnue ou illisible : éteint)."""
        try:
            return policy.setting(config, "topo_auto") == "on"
        except Exception:  # noqa: BLE001
            return False

    def _config(self) -> dict:
        try:
            config = self._get_config()
        except Exception:  # noqa: BLE001 (réglages illisibles : valeurs par défaut)
            return {}
        return config if isinstance(config, dict) else {}

    def _file(self, date: str) -> Path:
        return self.dir / f"topo-{date}.mp3"

    def _received(self, day: "dict | None") -> bool:
        """MP3 reçu : encore sur le serveur, ou déjà pris par l'app."""
        if not day or Card.from_dict(day["card"]) is None:
            return False
        return bool(day["taken"]) or self._file(Card.from_dict(day["card"]).date).is_file()

    def _auto_played(self) -> set[str]:
        return {sha for day in self._state["days"].values() for sha in day["auto_played_sha"]}

    @staticmethod
    def _day_played(day: "dict | None") -> bool:
        """19.6 (11) : le jour a déjà une lecture automatique, quelle que soit l'empreinte (un seul départ seul par jour)."""
        return bool(day and day["auto_played_sha"])

    def _played_for(self, day: "dict | None", card: Card) -> set[str]:
        """Empreintes jouées seules, plus celle de la fiche courante si le jour a déjà joué (`_auto_played` reste intact)."""
        played = self._auto_played()
        return played | {card.sha256} if self._day_played(day) else played

    def _settled(self, day: "dict | None", now: datetime) -> bool:
        """Topo admis pour la journée : plus de relève. Une fiche refusée par R3 (trop tôt, futur) garde la relève ouverte."""
        card = Card.from_dict(day["card"]) if day else None
        return bool(card) and self._received(day) and topo_rules.admit(card, now, self._played_for(day, card)) in (
            "", "deja_joue", "apres_midi")

    # ------------------------------------------------------------------ vues
    def state_view(self) -> dict:
        with self._lock:
            self._expire_playing()
            reason = self.inactive_reason()
            today = self._now_local().date().isoformat()
            day = self._day(today)
            card = Card.from_dict(day["card"]) if day else None
            view = None
            if card is not None and self._received(day):
                view = {"date": card.date, "sha256": card.sha256, "octets": card.octets, "durée_s": card.duree_s,
                        "fabriqué_à": card.made_at.isoformat(), "received_at": day["received_at"], "taken": day["taken"],
                        "auto_played": card.sha256 in day["auto_played_sha"], "position_s": day["position_s"],
                        "finished": day["finished"]}
            auto = getattr(self.auto, "view", None)
            try:
                auto_view = auto() if callable(auto) else {"on": self._auto_on(self._config()), "etat": "", "code": "", "drive": ""}
            except Exception:  # noqa: BLE001
                auto_view = {"on": False, "etat": "", "code": "interne", "drive": ""}
            return {"enabled": reason == "", "reason": reason, "today": view, "last_fetch": self._last_fetch,
                    "rev": self._state["rev"], "auto": auto_view}

    def wait_part(self) -> dict:
        """Partie `topo` de `/api/wait` : révision, MP3 prêt à copier, commande récente."""
        with self._lock:
            self._expire_playing()
            self._tick_proposal()
            today = self._now_local().date().isoformat()
            day = self._day(today)
            card = Card.from_dict(day["card"]) if day else None
            ready = None
            if card is not None and not day["taken"] and self._file(card.date).is_file():
                ready = {"date": card.date, "sha256": card.sha256, "octets": card.octets, "durée_s": card.duree_s}
            command = None
            if self._command is not None and self._mono() < self._command["until"]:
                command = {k: self._command[k] for k in ("seq", "action", "cause", "date", "position_s")}
                if "after_event" in self._command:   # 1.71 : seulement quand une phrase vient d'être dite
                    command["after_event"] = self._command["after_event"]
            return {"rev": self._state["rev"], "ready": ready, "command": command}

    def file_path(self, date: str) -> "Path | None":
        """MP3 du jour encore sur le serveur (pas déjà pris par l'app), sinon None."""
        with self._lock:
            day = self._day(date)
            card = Card.from_dict(day["card"]) if day else None
            if card is None or day["taken"] or not self._file(date).is_file():
                return None
            return self._file(date)

    def card_sha(self, date: str) -> str:
        with self._lock:
            day = self._day(date)
            card = Card.from_dict(day["card"]) if day else None
            return card.sha256 if card else ""

    # ------------------------------------------------------------------ relève
    def fetch(self, cause: str, now_local: "datetime | None" = None, wait: bool = False) -> tuple[int, dict]:
        """Demande de relève (`ecran`, `minuteur`, `demande`). 202 si lancée (fil à part, ou ici si `wait`)."""
        self._kick_auto(cause)   # 19.6 : le topo autonome voit toute demande de relève, hors verrou
        reason = self.inactive_reason()
        if reason:
            return 503, {"error": {"off": "topo_off", "drive_scope": "drive_scope"}.get(reason, "google_non_relie")}
        if now_local is not None:
            self.note_offset(now_local)
        with self._lock:
            now = self._now_local()
            if cause != "demande" and not topo_rules.in_window(now):
                return 200, {"started": False, "reason": "hors_plage"}
            day = self._day(now.date().isoformat())
            if day and day["refusals"] >= REFUSALS_MAX and cause != "demande":
                return 200, {"started": False, "reason": "abime"}
            if cause != "demande" and self._settled(day, now):
                return 200, {"started": False, "reason": "deja_recu"}
            if self._backing_off(cause, now):
                return 200, {"started": False, "reason": "erreur_durable"}
            if self._running:
                if cause == "ecran":
                    self._unlock_seen = self._mono()   # gardé : ouvre les 90 s si la relève en cours aboutit à temps
                return 409, {"error": "en_cours"}
            self._running = True
            self._cause = cause
            self._unlock_seen = None
            if cause == "ecran":
                self._unlock_at = self._mono()   # règle des 90 s : seulement pour une relève réellement lancée par ce déverrouillage
        if wait:
            self._execute(cause)
        else:
            threading.Thread(target=self._execute, args=(cause,), name="clovis-topo-fetch", daemon=True).start()
        return 202, {"started": True}

    def _backing_off(self, cause: str, now: datetime) -> bool:
        """Sous verrou : vrai tant qu'une erreur qui dure (API coupée, accès refusé, jeton expiré, quota) n'a pas
        attendu son délai. Une demande à la voix attend seulement une minute. Une erreur d'un autre jour est oubliée."""
        failure = self._failure
        if failure is None or failure["date"] != now.date().isoformat() or failure["code"] not in BACKOFF_S:
            return False
        wait = DEMAND_RETRY_S if cause == "demande" else BACKOFF_S[failure["code"]]
        return self._mono() - failure["at"] < wait

    def _failure_phrase(self) -> str:
        """Sous verrou : la phrase fixe de la dernière erreur de Google du jour (ou du topo abîmé), sinon ""."""
        today = self._now_local().date().isoformat()
        failure = self._failure
        if failure is not None and failure["date"] == today and failure["code"] in FAILURE_PHRASES:
            return FAILURE_PHRASES[failure["code"]]
        day = self._day(today)
        if day and day["refusals"] >= REFUSALS_MAX and not self._received(day):
            return SPOILED
        return ""

    def _execute(self, cause: str) -> None:
        code = ""
        try:
            result = self._fetch_once()
        except GoogleError as error:
            result = {"drive_scope": "drive_scope", "not_connected": "non_relie"}.get(error.code, "erreur " + error.code)
            code = error.code
            if error.code == "drive_scope":
                self._forget_drive_scope()
        except Exception as error:  # noqa: BLE001 (le fil ne doit jamais mourir en laissant `_running` levé)
            result = "erreur " + type(error).__name__.lower()
        with self._lock:
            self._running = False
            self._failure = ({"code": code, "date": self._now_local().date().isoformat(), "at": self._mono()}
                             if code and code not in ("drive_scope", "not_connected") else None)
            self._last_fetch = {"at": int(self._clock()), "cause": cause, "result": result}
            self._finish_wait(result, code)
        log.info("topo : relève (cause %s) : %s", cause, result)

    def _finish_wait(self, result: str, code: str) -> None:
        """Sous verrou, à la fin de chaque relève : la demande « mon topo » qui attend reçoit son issue. Un topo reçu a déjà
        été traité par `_bonjour_arrival` ; sinon une phrase fixe dit la vraie raison (rien, échec, fiche refusée)."""
        wait = self._bonjour_wait
        if wait is None or wait.get("source") != "topo" or result == "nouveau":
            return
        if result in ("deja", "auto"):   # déjà reçu entre-temps (ou fabriqué ici) : lu comme à une arrivée
            day = self._day(self._now_local().date().isoformat())
            card = Card.from_dict(day["card"]) if day else None
            if card is not None and self._received(day):
                wait["until"] = self._mono() + 1.0   # la relève qui a rendu « deja » est celle de cette demande (M2)
                self._bonjour_arrival(card)
                return
        if result in ("absent", "auto_en_cours") and self._making():
            # 19.4 : le topo du matin se fabrique ici. L'attente reste : il est joué s'il arrive dans BONJOUR_WAIT_S, sinon annoncé (LATE).
            wait["until"] = self._mono() + BONJOUR_WAIT_S
            log.info("topo : voix (issue en_fabrication)")
            self._tell(PREPARING)
            return
        self._bonjour_wait = None
        # 29/11 (M2) : le délai de 90 s ne compte pas le temps de la relève ; la demande vit tant que SA relève n'a pas fini.
        log.info("topo : voix (issue %s)", result.split(" ")[0])
        self._tell(self._outcome_text(result, code))

    @staticmethod
    def _failure_text(code: str) -> str:
        """Phrase fixe d'une erreur de Google : sa vraie raison si on la distingue, sinon « Drive injoignable »."""
        if code in FAILURE_PHRASES:
            return FAILURE_PHRASES[code]
        return {"quota": QUOTA, "drive_scope": NO_DRIVE, "not_connected": UNLINKED, "non_relie": UNLINKED}.get(code, UNREACHABLE)

    def _making(self) -> bool:
        """Le topo autonome est en cours de fabrication (15 min au plus)."""
        making = getattr(self.auto, "making", None)
        try:
            return bool(making()) if callable(making) else False
        except Exception:  # noqa: BLE001
            return False

    def _outcome_text(self, result: str, code: str) -> str:
        if result in ("absent", "auto_en_cours") and self._making():
            return PREPARING
        if result in ("absent", "auto_en_cours"):
            return NO_TOPO_TODAY
        if result == "refuse":
            return DAMAGED
        return self._failure_text({"drive_scope": "drive_scope", "non_relie": "not_connected"}.get(result, code))

    def _tell(self, spoken: str, tries: int = TELL_TRIES) -> None:
        """Phrase fixe dite hors de toute demande (issue d'une relève). Pendant un tour de l'agent, elle attend sa fin."""
        if self._agent_busy():
            if tries > 0:
                timer = threading.Timer(TELL_RETRY_S, self._tell, args=(spoken, tries - 1))
                timer.daemon = True
                timer.start()
            else:
                log.info("topo : phrase non dite (occupe)")
            return
        self._say_now(spoken)

    def _say_now(self, spoken: str) -> None:
        self._bus.emit("reply", {"text": spoken, "expects_answer": False})
        self._bus.emit("idle", {})

    # ------------------------------------------------------------------ adoption d'un topo fabriqué ici
    def adopt(self, card: Card, path: Path, cause: str = "auto") -> str:
        """19.4 : range un topo fabriqué par Clovis comme un topo reçu (source « auto »). Rend `ok`, `existe` (une fiche est
        déjà là pour cette date : jamais remplacée) ou `refuse` (bornes, date, fichier). Le fichier n'est déplacé qu'à `ok`."""
        with self._lock:
            day = self._day(card.date)
            if day is not None and Card.from_dict(day["card"]) is not None:
                return "existe"
            try:
                size = Path(path).stat().st_size
            except OSError:
                return "refuse"
            if card.date != self._now_local().date().isoformat() or topo_rules.bounds(card) or size != card.octets:
                return "refuse"
            try:
                os.replace(path, self._file(card.date))
            except OSError:
                return "refuse"
            day = self._day(card.date, create=True)
            seen = max((v for v in (self._unlock_seen, self._unlock_at) if v is not None), default=None)
            if seen is not None and self._mono() - seen <= topo_rules.UNLOCK_WINDOW_S:
                cause, self._unlock_at = "ecran", seen   # déverrouillage vu il y a 90 s au plus : les 90 s partent de lui
            day.update(card=card.to_dict(), received_at=int(self._clock()), taken=False, position_s=0, playing=False,
                       paused=False, finished=False, received_cause=cause, source="auto")
            self._purge()
            self._touch()
            self._bonjour_arrival(card)
        log.info("topo auto : pret (source auto)")
        return "ok"

    # ------------------------------------------------------------------ purge
    def _purge(self) -> None:
        """Trois jours d'état au plus ; MP3 effacé dès qu'il est pris ; trois MP3 au plus ; parties de plus de 24 h."""
        days = self._state["days"]
        for date in sorted(days, reverse=True)[KEEP_DAYS:]:
            del days[date]
        files = partial = 0
        keep = set(sorted((d for d, v in days.items() if not v["taken"]), reverse=True)[:KEEP_DAYS])
        for path in self.dir.glob("topo-*.mp3"):
            match = re.fullmatch(topo_rules.NAME_RE, path.name)
            if match and match.group(1) not in keep:
                self._unlink(path)
                files += 1
        for path in (self.dir / TMP_DIR).glob("*"):
            try:
                if self._clock() - path.stat().st_mtime > PART_MAX_AGE_S:
                    self._unlink(path)
                    partial += 1
            except OSError:
                continue
        if files or partial:
            log.info("topo : purge %d fichier(s), %d partiel(s)", files, partial)

    # ------------------------------------------------------------------ app : copie, lecture
    def taken(self, date: str, sha: str) -> tuple[int, dict]:
        """L'app a copié le MP3 : celui du serveur est effacé. 409 si l'empreinte diffère, 404 si inconnu."""
        with self._lock:
            day = self._day(date) if isinstance(date, str) else None
            card = Card.from_dict(day["card"]) if day else None
            if card is None or not (day["taken"] or self._file(date).is_file()):
                return 404, {"error": "inconnu"}
            if card.sha256 != sha:
                return 409, {"error": "empreinte"}
            if not day["taken"]:
                day["taken"] = True
                self._unlink(self._file(date))
                self._touch()
                log.info("topo : pris par l'app %s", date)
            return 200, {"ok": True}

    def played(self, body: dict) -> tuple[int, dict]:
        """Événement de lecture envoyé par l'app : start, position (toutes les 30 s), pause, end, stop."""
        date, sha, event, position = body.get("date"), body.get("sha256"), body.get("event"), body.get("position_s")
        cause = body.get("cause", "")
        if (not isinstance(date, str) or not isinstance(sha, str) or event not in EVENTS
                or type(position) is not int or not 0 <= position <= 86400
                or not isinstance(cause, str) or not CAUSE_RE.fullmatch(cause)):
            return 400, {"error": "corps invalide"}
        with self._lock:
            day = self._day(date)
            card = Card.from_dict(day["card"]) if day else None
            if card is None or card.sha256 != sha:
                return 404, {"error": "inconnu"}
            day["position_s"] = 0 if event == "end" else position
            day["event_at"] = float(self._clock())
            day["playing"] = event in ("start", "position")
            day["paused"] = event == "pause"
            if event in LIFE_EVENTS:
                self._cancel_start_check()   # 1.71 : l'app joue (start, reprise ou position), rien à dire
            if event == "start":
                day["finished"] = False
            elif event == "end":
                day["finished"] = True
            self._save()
        if event != "position":
            self._bus.emit("audio", {})   # 1.60 : réveille la page (mini-lecteur), hors du verrou ; données vides
        log.info("topo : lecture %s %s (position %d s, cause %s)", date, event, position, cause or "-")
        return 202, {"ok": True}

    # ------------------------------------------------------------------ décision
    def decide(self, trigger: str, facts: dict, now_local: datetime) -> dict:
        """Décision unique au déverrouillage ou à l'arrivée du topo. `play` marque d'abord l'empreinte comme jouée seule (R4)."""
        self.note_offset(now_local)
        with self._lock:
            self._expire_playing()
            self._tick_proposal()
            config = self._config()
            date = now_local.date().isoformat()
            day = self._day(date)
            card = Card.from_dict(day["card"]) if day else None
            view = None
            if card is not None:
                view = {"card": card, "ready": self._received(day), "auto_played": self._played_for(day, card),
                        "proposed_sha": day["proposed_sha"], "notified_sha": day["notified_sha"]}
            settings = {"topo_mode": policy.setting(config, "topo_mode"), "topo_quiet_ask": policy.setting(config, "topo_quiet_ask"),
                        "topo_vibrate": policy.setting(config, "topo_vibrate"), "copilot": policy.setting(config, "copilot"),
                        "connected": self._hub is not None and bool(self._hub.connected()),
                        "has_drive": (day is not None and day["source"] == "auto")
                        or (self._hub is not None and bool(self._hub.has_scope("drive")))}
            # règle des 90 s : seule une relève lancée par un déverrouillage (cause « ecran ») ouvre le délai
            unlock = self._unlock_at if day is not None and day["received_cause"] == "ecran" else None
            decision = topo_rules.decide(trigger, facts, view, settings, now_local, unlock, self._mono())
            if trigger == "releve" and decision.action != "none" and unlock is not None:
                self._unlock_at = None   # un seul usage par déverrouillage : la règle des 90 s a servi
            body = {"decision": decision.action, "reason": decision.reason, "date": None, "sha256": None, "position_s": 0}
            if decision.action != "none" and card is not None:
                body.update(date=card.date, sha256=card.sha256, position_s=0 if day["finished"] else day["position_s"])
                self._apply(decision.action, day, card, config)
        log.info("topo : décision %s (%s, déclencheur %s)", decision.action, decision.reason, trigger)
        return body

    def _apply(self, action: str, day: dict, card: Card, config: dict) -> None:
        withdrawn = False
        if action == "play":
            day["auto_played_sha"].append(card.sha256)   # AVANT de répondre : un démarrage raté ne rend pas la lecture seule
            if self._proposal is not None and self._proposal["sha"] == card.sha256:
                self._drop_proposal(day)                 # la lecture a eu lieu : plus de « Monsieur ? » ni de notification
                withdrawn = True
        elif action == "notify":
            day["notified_sha"] = card.sha256
        elif action == "propose":
            day["proposed_sha"] = card.sha256
            window = float(policy.setting(config, "copilot_ask_window_s"))
            self._proposal = {"date": card.date, "sha": card.sha256, "created": self._mono(), "until": self._mono() + window}
            day["proposal_since"], day["proposal_until"] = float(self._clock()), float(self._clock()) + window
        self._save()
        if (action == "propose" or withdrawn) and callable(self.publish):
            self.publish()

    def _tick_proposal(self) -> None:
        """Proposition expirée sans accord : commande `notify` (l'app pose la notification discrète)."""
        with self._lock:
            proposal = self._proposal
            if proposal is None:
                return
            after_noon = self._now_local().time() >= topo_rules.WINDOW_END
            if self._mono() < proposal["until"] and not after_noon:
                return
            day = self._day(proposal["date"])
            self._drop_proposal(day)
            if day is not None:
                day["notified_sha"] = proposal["sha"]
            if after_noon:
                self._save()   # midi passé : plus de question ni de notification « Topo du matin prêt »
            else:
                self._command_set("notify", "proposition", proposal["date"], 0)

    def pending_rows(self) -> list[dict]:
        """La ligne du copilote tant que la proposition est vivante (même forme que le rang du PC)."""
        with self._lock:
            self._tick_proposal()
            proposal = self._proposal
            if proposal is None:
                return []
            return [{"id": topo_id(proposal["date"]), "kind": "message", "rev": 1,
                     "age_s": int(max(0.0, self._mono() - proposal["created"]))}]

    def accept(self, date: str, sha: str, via: str) -> tuple[int, dict]:
        """Accord sur une proposition (notification ou « parle »). 404 si inconnu, 409 `apres_midi` après 12 h."""
        with self._lock:
            day = self._day(date) if isinstance(date, str) else None
            card = Card.from_dict(day["card"]) if day else None
            if card is None or card.sha256 != sha or not self._received(day):
                return 404, {"error": "inconnu"}
            now = self._now_local()
            if card.date != now.date().isoformat():
                return 404, {"error": "inconnu"}
            if now.time() >= topo_rules.WINDOW_END:
                return 409, {"error": "apres_midi"}
            if sha not in day["auto_played_sha"]:
                day["auto_played_sha"].append(sha)
            if self._proposal is not None and self._proposal["sha"] == sha:
                self._drop_proposal(day)
            self._save()
            position = 0 if day["finished"] else day["position_s"]
        log.info("topo : décision play (proposition, déclencheur %s)", via)
        return 200, {"decision": "play", "reason": "proposition", "position_s": position}

    def deliver(self, ident: str, before: "Callable[[], None] | None" = None, check: object = None,
                locked_hint: bool = False) -> tuple[int, dict]:
        """`/api/copilot/deliver {id: b7…}` : « parle » sur la proposition. 202, 404 ou 409. `before` (Reprise 2) est appelé
        seulement quand une réponse va vraiment être donnée (phrase « verrouillé » ou lecture demandée), juste avant les
        événements `reply` / `idle` : l'événement `user` de l'appelant n'est donc jamais émis pour un échec.
        `locked_hint` : l'app dit « verrouillé » (corps de la requête) : cela vaut verrouillé même si l'état du serveur est en retard."""
        if self._proposal is not None:
            self._verify_unlock(check, locked_hint)   # 1.58 : hors verrou du bureau, avant tout refus
        with self._lock:
            self._tick_proposal()
            proposal = self._proposal
            if proposal is None or topo_id(proposal["date"]) != ident:
                return 404, {"error": "aucun message en attente", "state": "none"}
            if self._locked_gate(check, locked_hint)[0]:   # verrouillé sans voix attestée : rien ne se lit, la proposition reste valable
                log.info("topo : voix sans lecture (verrouille)")
                if before is not None:
                    before()
                self._bus.emit("reply", {"text": LOCKED, "expects_answer": False})
                self._bus.emit("idle", {})
                return 409, {"error": "verrouille"}
            status, body = self.accept(proposal["date"], proposal["sha"], "parle")
            if status != 200:
                return (409, {"error": "apres_midi"}) if status == 409 else (404, {"error": "aucun message en attente",
                                                                                   "state": "none"})
            if before is not None:
                before()
            self._command_set("play", "proposition", proposal["date"], int(body["position_s"]))
        self._bus.emit("idle", {})
        return 202, {"ok": True, "topo": "play"}

    # ------------------------------------------------------------------ voix
    def voice(self, text: str, deferred: bool = False, check: object = None, greet: bool = True) -> bool:
        """« mon topo », « stop », « pause »… : commande sans modèle. Faux si la phrase n'est pas pour le topo.
        `deferred` (Reprise 2) : l'agent travaille ou attend un accord. La phrase est prise quand même (jamais au modèle,
        § 6 du contrat) mais sans `user`, sans `idle` ni phrase fixe : le tour en cours et la carte ne sont pas touchés.
        `check` : attestation du contrôle de voix, portée par cette seule commande (`_locked_gate`).
        `greet` faux : « bonjour » est peut-être la réponse à une question de Clovis ou à un appel du copilote : la phrase
        n'est pas prise (elle suit son chemin)."""
        name = policy.assistant_name(self._config())
        if topo_rules.stop_phrase(text, name):
            self.cancel_wait()   # un « stop » dit entre-temps annule le topo que « bonjour » ou « mon topo » attendait
        if topo_rules.greeting(text, name):
            return self._bonjour(text, deferred, check) if greet else False
        if topo_rules.phrase(text, False, name) == "play" and not self.inactive_reason():
            self._verify_unlock(check)   # 1.58 : hors verrou du bureau, avant tout refus « verrouillé »
        with self._lock:
            self._expire_playing()
            today = self._now_local().date().isoformat()
            day = self._day(today)
            active = bool(day and (day["playing"] or day["paused"])
                          and self._clock() - day["event_at"] <= ACTIVE_TTL_S)
            action = topo_rules.phrase(text, active, name)
            if action is None:
                reason = topo_rules.left_reason(text, active, name)
                if reason:   # 1.71 : pourquoi la règle laisse passer (jamais le texte)
                    log.info("topo : phrase laissée au modèle (%s)", reason)
                return False
            if action == "play":
                state, spoken = self._plan_play(day, check, deferred)
                if state != "lecture":
                    if deferred:
                        return True   # rien n'est dit pendant un tour ou une carte ; la demande ne part pas au modèle
                    return bool(self.say_fixed and self.say_fixed(text, spoken))
            if not deferred:
                self._bus.emit("user", {"text": text, "attachments": []})
            if action == "play":
                self._claim_day(day)   # 1.61 : écouté à la demande, le déverrouillage ne le relance pas seul
                position = 0 if day["finished"] else day["position_s"]
                if deferred:   # 1.71 L1-d : pendant un tour, la lecture part après sa réponse
                    self._post_when_free("voix", today, position)
                else:
                    self._command_set("play", "voix", today, position)
            else:
                self._command_set("stop", "voix", today, day["position_s"])
        if not deferred:
            self._bus.emit("idle", {})
        return True

    def _plan_play(self, day: "dict | None", check: object, deferred: bool) -> tuple[str, str]:
        """Sous verrou : « lire le topo » demandé (voix ou outil du modèle). (état, phrase à dire) ; états : `lecture` (à lancer
        par l'appelant), `verrouille`, `inactif`, `recherche` (relève lancée, lecture à l'arrivée), `echec` (la vraie raison).
        Topo absent : UNE seule demande, comme « bonjour » (`_bonjour_fetch`), jamais « pas encore prêt »."""
        card = Card.from_dict(day["card"]) if day else None
        reason = self.inactive_reason()
        if reason:
            log.info("topo : voix sans lecture (%s)", reason)
            return "inactif", (INACTIVE if reason == "off" else NO_DRIVE)
        if card is not None and self._received(day):
            if self._locked_gate(check)[0]:   # lecture à la voix, verrouillé : seulement une voix attestée
                log.info("topo : voix sans lecture (verrouille)")
                return "verrouille", LOCKED
            return "lecture", ""
        status, body = self._bonjour_fetch(deferred, check, "topo")
        if status in (202, 409):
            if deferred:
                log.info("topo : voix (relève sans attente)")
                return "recherche", ""
            if self._bonjour_wait is None:   # verrouillé sans voix attestée : relève lancée, jamais de lecture
                log.info("topo : voix sans lecture (verrouille)")
                return "verrouille", LOCKED
            log.info("topo : voix (recherche)")
            return "recherche", SEARCHING
        log.info("topo : voix sans lecture (%s)", body.get("reason") or body.get("error") or "echec")
        return "echec", self._refused_fetch_text(status, body)

    def _refused_fetch_text(self, status: int, body: dict) -> str:
        """La demande de relève n'a pas pu partir : la phrase de la dernière erreur de Google du jour, sinon celle du refus."""
        if status == 503:
            return {"topo_off": INACTIVE, "drive_scope": NO_DRIVE}.get(str(body.get("error")), UNLINKED)
        failure = self._failure
        today = self._now_local().date().isoformat()
        return self._failure_text(failure["code"] if failure is not None and failure["date"] == today else "")

    # ------------------------------------------------------------------ outil du modèle
    def tool_play(self, check: object = None) -> tuple[str, str]:
        """Outil `topo`, action play : mêmes chemins et mêmes garde-fous que la voix. (état, phrase) comme `_plan_play`."""
        self._verify_unlock(check)   # 1.58 : hors verrou du bureau
        with self._lock:
            self._expire_playing()
            today = self._now_local().date().isoformat()
            day = self._day(today)
            state, spoken = self._plan_play(day, check, False)
            if state == "lecture":
                self._claim_day(day)   # 1.61 : idem voix
                self._command_set("play", "voix", today, 0 if day["finished"] else day["position_s"])
            return state, spoken

    def tool_stop(self) -> str:
        """Outil `topo`, action stop : `arret` (lecture ou pause), `annule` (recherche en cours), `rien_en_lecture`."""
        with self._lock:
            self._expire_playing()
            today = self._now_local().date().isoformat()
            day = self._day(today)
            waiting = self._bonjour_wait or self._topo_pending or self._deferred_post
            self._bonjour_wait = None
            self._topo_pending = None
            self._deferred_post = None   # 1.71 C3 : l'arrêt retire aussi la lecture mise en attente pendant un tour
            if day and (day["playing"] or day["paused"]) and self._clock() - day["event_at"] <= ACTIVE_TTL_S:
                self._command_set("stop", "voix", today, day["position_s"])
                return "arret"
            return "annule" if waiting is not None else "rien_en_lecture"

    def tool_status(self) -> str:
        """Outil `topo`, action status : un état seulement (jamais un titre, une date ni un contenu)."""
        with self._lock:
            self._expire_playing()
            day = self._day(self._now_local().date().isoformat())
            if not self._received(day):
                return "recherche_en_cours" if self._running else "absent"
            if day["playing"] and self._clock() - day["event_at"] <= ACTIVE_TTL_S:
                return "en_lecture"
            if day["paused"] and self._clock() - day["event_at"] <= ACTIVE_TTL_S:
                return "en_pause"
            return "ecoute" if day["finished"] else "pret"

    def is_active(self) -> bool:
        """Un topo joue ou est en pause (même test que `voice`) : les phrases courtes de la musique ne le visent pas."""
        with self._lock:
            self._expire_playing()
            day = self._day(self._now_local().date().isoformat())
            return bool(day and (day["playing"] or day["paused"]) and self._clock() - day["event_at"] <= ACTIVE_TTL_S)

    # ------------------------------------------------------------------ mini-lecteur de la page (1.60)
    def audio_state(self) -> "dict | None":
        """Audio du jour en lecture ou en pause (même fraîcheur que `is_active`), sinon None. Jamais un titre ni un contenu :
        date, état, position, âge de la dernière nouvelle (horloge du serveur) et durée (None si inconnue)."""
        with self._lock:
            self._expire_playing()
            day = self._day(self._now_local().date().isoformat())
            card = Card.from_dict(day["card"]) if day else None
            if card is None or not (day["playing"] or day["paused"]):
                return None
            age = self._clock() - day["event_at"]
            if age > ACTIVE_TTL_S:
                return None
            return {"date": card.date, "state": "playing" if day["playing"] else "paused", "position_s": int(day["position_s"]),
                    "age_s": round(min(max(age, 0.0), 86400.0), 1), "duration_s": card.duree_s if card.duree_s > 0 else None}

    def audio_command(self, action: str, date: str) -> tuple[int, dict]:
        """Appui de la page (`pause`, `resume`, `stop`) : la même commande que la voix (`_command_set`, cause `page`), mêmes
        gardes que `tool_play` pour la reprise. Ne dit rien, n'émet ni `user`, ni `reply`, ni `idle`."""
        if action == "resume":
            self._verify_unlock(None)   # 1.58 : hors verrou du bureau, comme `tool_play`
        with self._lock:
            self._expire_playing()
            today = self._now_local().date().isoformat()
            day = self._day(date) if date == today else None
            card = Card.from_dict(day["card"]) if day else None
            if (card is None or card.date != date or not (day["playing"] or day["paused"])
                    or self._clock() - day["event_at"] > ACTIVE_TTL_S):
                return 404, {"ok": False, "error": "aucun_audio"}
            position = day["position_s"]
            closed = False
            if action == "pause":
                # 1.61 : la commande part aussi sur un état déjà en pause : l'app rend alors définitive une pause posée par
                # Clovis, un focus ou un appel (sinon `autoResume` relance la lecture). Même réponse 200 qu'avant.
                self._command_set("pause", "page", date, position, PAGE_COMMAND_TTL_S)
                if day["paused"]:
                    return 200, {"ok": True, "state": "paused"}
            elif action == "stop":
                self._command_set("stop", "page", date, position, PAGE_COMMAND_TTL_S)
                if day["paused"] and not day["playing"]:
                    # 1.60 : en pause, « Couper » ferme la barre même si l'app ne poste rien (app sans lecture : `stopPlayback`
                    # sort sans rien envoyer). Le serveur n'attend pas un `stop` qui peut ne jamais venir.
                    day["paused"], closed = False, True
                    self._save()
            else:
                if day["playing"]:
                    return 200, {"ok": True, "state": "playing"}
                if not self._received(day):   # jamais de relève lancée par un appui
                    return 409, {"ok": False, "error": "indisponible"}
                state, _ = self._plan_play(day, None, False)
                if state != "lecture":
                    return 409, {"ok": False, "error": "verrouille" if state == "verrouille" else "indisponible"}
                self._claim_day(day)   # 1.61 : idem voix
                self._command_set("play", "page", date, 0 if day["finished"] else position, PAGE_COMMAND_TTL_S)
        if closed:
            self._bus.emit("audio", {})   # hors du verrou ; la page masque la barre
        return 202, {"ok": True, "state": "pending"}

    def play_now(self, force: bool = False) -> tuple[int, dict]:
        """Bouton « Écouter mon topo maintenant » / « Refaire le topo » : joue aussitôt si prêt, sinon fabrique et lance.
        Si `force` vaut vrai (ou si le topo du jour n'est qu'un secours local solo alors que Gemini est prêt), régénère."""
        from . import topo_engine
        reason = self.inactive_reason()
        if reason:
            return 503, {"ok": False, "error": reason}
        if self.auto is not None and hasattr(self.auto, "making") and self.auto.making():
            return 202, {"ok": True, "state": "preparing"}
        today = self._now_local().date().isoformat()
        need_reset = False
        with self._lock:
            self._expire_playing()
            today = self._now_local().date().isoformat()
            day = self._day(today)
            card = Card.from_dict(day["card"]) if day else None
            if card is not None and self._received(day):
                can_upgrade = (
                    day.get("source") == "auto"
                    and self.auto is not None
                    and getattr(self.auto, "is_local_today", lambda _d: False)(today)
                    and topo_engine.choose(self._config(), directory=self.dir) is not None
                )
                if not force and not can_upgrade:
                    if day["playing"]:
                        return 200, {"ok": True, "state": "playing"}
                    self._claim_day(day)
                    pos = 0 if day["finished"] else day["position_s"]
                    self._command_set("play", "page", today, pos, PAGE_COMMAND_TTL_S)
                    return 200, {"ok": True, "state": "playing"}
                need_reset = True
        if self.auto is not None and hasattr(self.auto, "reset_for_upgrade"):
            auto_state = self.auto.view().get("etat") if hasattr(self.auto, "view") else ""
            if need_reset or force or auto_state in ("echec", "attente"):
                ok = self.auto.reset_for_upgrade(today, manual_quota=True)
                if ok is False:
                    code = str(self.auto.view().get("code") or "budget") if hasattr(self.auto, "view") else "budget"
                    return 409, {"ok": False, "state": "error", "error": code}
        with self._lock:
            if need_reset:
                day = self._day(today)
                if day is not None:
                    day.update(card=None, taken=False, playing=False, paused=False, finished=False, position_s=0)
                self._unlink(self._file(today))
                self._touch()
            self._bonjour_wait = {"until": self._mono() + BONJOUR_WAIT_S, "source": "topo", "deferred": False, "check": None}
        self._kick_auto("manuel")
        if self.auto is not None and hasattr(self.auto, "view"):
            av = self.auto.view()
            making = bool(hasattr(self.auto, "making") and self.auto.making())
            with self._lock:
                d_now = self._day(today)
                card_ready = d_now is not None and Card.from_dict(d_now["card"]) is not None
            if not making and av.get("etat") not in ("ecriture", "audio", "pret") and not card_ready:
                code = str(av.get("code") or "indisponible")
                status_code = 503 if code in ("non_relie", "pas_de_modele", "pas_de_cle") else 409
                return status_code, {"ok": False, "state": "error", "error": code}
        return 202, {"ok": True, "state": "preparing"}

    def _locked_gate(self, check: object, locked_hint: bool = False) -> tuple[bool, str]:
        """(bloqué, raison) pour une lecture demandée à la voix. Téléphone ouvert : (faux, ""). Verrouillé : réglage
        `topo_locked_voice` ; en `voix_reconnue`, seule l'attestation EXACTE « accepte » portée par la commande même (jamais
        un état gardé) ouvre ; refuse, éteint, inconnu, absent ou toute autre forme ferment."""
        if not (locked_hint or self._is_locked()):
            return False, ""
        mode = policy.setting(self._config(), "topo_locked_voice")
        if mode == "toujours":
            blocked, reason = False, "toujours"
        elif mode == "jamais":
            blocked, reason = True, "jamais"
        elif isinstance(check, str) and check == "accepte":
            blocked, reason = False, "voix_reconnue"
        else:
            blocked, reason = True, "refus" if isinstance(check, str) and check == "refuse" else "controle_eteint"
        log.info("topo : voix verrouillé (%s)", reason)
        if blocked and self.on_locked_read is not None:
            self.on_locked_read(reason)
        return blocked, reason

    def _hello(self, now: datetime) -> str:
        form = policy.setting(self._config(), "address_form")
        word = "Bonsoir" if now.hour >= EVENING_HOUR else "Bonjour"
        return word + ("" if form == policy.ADDRESS_NONE else " " + form.capitalize()) + "."

    def _bonjour(self, text: str, deferred: bool, check: object) -> bool:
        """« bonjour » (phrase entière) : salut selon l'heure, puis le topo du jour. Faux (la phrase va au modèle) si le
        réglage `routine_bonjour` est coupé. `deferred` : comme « mon topo » (ni `user`, ni salut, ni `idle`)."""
        if policy.setting(self._config(), "routine_bonjour") != "on" or not self._routine_allows():
            return False
        if not self.inactive_reason():
            self._verify_unlock(check)   # 1.58 : hors verrou du bureau, avant tout refus « verrouillé »
        with self._lock:
            self._expire_playing()
            now = self._now_local()
            today = now.date().isoformat()
            day = self._day(today)
            card = Card.from_dict(day["card"]) if day else None
            ready = card is not None and self._received(day)
            reason, tail, why, play = self.inactive_reason(), "", "", False
            if reason:
                tail, why = (INACTIVE, "off") if reason == "off" else (NO_DRIVE, "drive")
            elif ready and day["finished"]:
                tail, why = ALREADY, "deja_ecoute"
            elif ready:
                if self._locked_gate(check)[0]:
                    tail, why = LOCKED, "verrouille"
                else:
                    play, why = True, "lecture"
            else:
                in_window = topo_rules.in_window(now)
                why = "pas_pret" if in_window else "apres_midi"
                if in_window:
                    tail = self._failure_phrase() or NOT_READY
                    self._bonjour_fetch(deferred, check)
            log.info("topo : bonjour (%s)", why)
            if play:
                self._claim_played(day, card)   # R4 : comme `accept`, la lecture ne se reproposera ni ne se rejouera seule
            if deferred:
                if play:
                    self._post_when_free("bonjour", today, day["position_s"])   # 1.71 L1-d
                return True
            spoken = self._hello(now) + (" " + tail if tail else "")
            said = bool(self.say_fixed and self.say_fixed(text, spoken))
            if play:
                self._command_set("play", "bonjour", today, day["position_s"])
            return said or play

    def _routine_allows(self) -> bool:
        """1.53 : le moteur de routines dit si r1 (livrée, intacte, allumée) laisse ce chemin servir « bonjour ». Absent ou
        illisible : oui, comme en 1.51."""
        check = self.routine_owns_bonjour
        if not callable(check):
            return True
        try:
            return bool(check())
        except Exception as error:  # noqa: BLE001
            log.warning("topo : état de la routine illisible (%s)", type(error).__name__)
            return True

    def routine_gate(self, check: object) -> tuple[bool, bool]:
        """1.53, pour le moteur de routines : (téléphone verrouillé, lecture privée bloquée) selon `topo_locked_voice` et
        l'attestation `check` de cette commande seule. 1.61 : un « verrouillé » peut être périmé, donc UNE relecture de l'écran
        (2 s au plus, hors verrou du bureau) avant de refuser, comme le topo."""
        self._verify_unlock(check)
        locked = self._is_locked()
        return locked, bool(locked and self._locked_gate(check)[0])

    def routine_topo(self, check: object) -> tuple[str, "Callable[[], None] | None"]:
        """1.53, action `topo` d'une routine : (phrase fixe à dire après le salut, démarrage à lancer APRÈS la parole).
        Mêmes branches que `_bonjour`, sans le salut et sans attente d'un topo qui arriverait plus tard.
        1.61 : une relecture de l'écran (2 s au plus, hors verrou du bureau) avant tout refus « verrouillé »."""
        self._verify_unlock(check)
        with self._lock:
            self._expire_playing()
            now = self._now_local()
            today = now.date().isoformat()
            day = self._day(today)
            card = Card.from_dict(day["card"]) if day else None
            ready = card is not None and self._received(day)
            reason = self.inactive_reason()
            if reason:
                return (INACTIVE if reason == "off" else NO_DRIVE), None
            if ready and day["finished"]:
                return ALREADY, None
            if ready:
                if self._locked_gate(check)[0]:
                    return LOCKED, None
                self._claim_played(day, card)
                position = day["position_s"]
                return "", lambda: self._command_set("play", "routine", today, position)
            if topo_rules.in_window(now):
                self.fetch("demande")
                return (self._failure_phrase() or NOT_READY), None
            return self._failure_phrase(), None

    def _claim_day(self, day: "dict | None") -> None:
        """Sous verrou, 1.61 : lecture lancée à la demande (voix, outil, page) = empreinte jouée seule, comme à l'arrivée."""
        card = Card.from_dict(day["card"]) if day else None
        if card is not None:
            self._claim_played(day, card)

    def _claim_played(self, day: dict, card: Card) -> None:
        """Sous verrou : l'empreinte rejoint `auto_played_sha` et la proposition vivante de ce topo est retirée (R4)."""
        withdrawn = False
        if card.sha256 not in day["auto_played_sha"]:
            day["auto_played_sha"].append(card.sha256)
        if self._proposal is not None and self._proposal["sha"] == card.sha256:
            self._drop_proposal(day)
            withdrawn = True
        self._save()
        if withdrawn and callable(self.publish):
            self.publish()

    def _agent_busy(self) -> bool:
        check = self.busy
        if not callable(check):
            return False
        try:
            return bool(check())
        except Exception as error:  # noqa: BLE001
            log.warning("topo : état de l'agent illisible (%s)", type(error).__name__)
            return True

    def _spoken_recently(self, seconds: float = SPEECH_RECENT_S) -> int:
        """Numéro de la dernière phrase dite il y a moins de `seconds` s (0 si aucune, ou bus sans la méthode)."""
        spoken = getattr(self._bus, "spoken_within", None)
        if not callable(spoken):
            return 0
        try:
            number = spoken(seconds)
        except Exception as error:  # noqa: BLE001 - un bus illisible ne bloque pas la commande
            log.warning("topo : phrase récente illisible (%s)", type(error).__name__)
            return 0
        return number if type(number) is int and number > 0 else 0

    # ------------------------------------------------------------------ vérification de départ (1.71 L1-b)
    def _playing_now(self, date: str) -> bool:
        """Sous verrou : la lecture de ce jour joue déjà (signe de vie de moins de `ACTIVE_TTL_S` s) : aucun `start` à attendre."""
        day = self._day(date)
        return bool(day and day["playing"] and self._clock() - day["event_at"] <= ACTIVE_TTL_S)

    def _arm_start_check(self, seq: int, date: str) -> None:
        """Sous verrou : si l'app n'a pas démarré la lecture dans `START_CHECK_S` s, Clovis le dit."""
        self._start_seq, self._start_date, self._start_armed_at = seq, date, self._mono()
        self._schedule_start_check(seq, START_CHECK_S)

    def _schedule_start_check(self, seq: int, delay: float) -> None:
        timer = threading.Timer(delay, self._start_check_due, args=(seq,))
        timer.daemon = True
        self._start_check = timer
        timer.start()

    def _cancel_start_check(self) -> None:
        timer, self._start_check, self._start_seq = self._start_check, None, 0
        if timer is not None:
            timer.cancel()

    def _is_listening(self) -> bool:
        check = self.listening
        if not callable(check):
            return False
        try:
            return bool(check())
        except Exception as error:  # noqa: BLE001
            log.warning("topo : état de l'écoute illisible (%s)", type(error).__name__)
            return True   # doute : on ne parle pas pendant une écoute

    def _start_waits(self) -> bool:
        """Sous verrou : faut-il attendre encore ? Oui tant que Clovis travaille ou vient de parler (l'app retarde alors le
        départ, c'est normal), `START_CHECK_MAX_S` s au plus depuis la commande."""
        if self._mono() - self._start_armed_at >= START_CHECK_MAX_S:
            return False
        return self._agent_busy() or self._spoken_recently(START_CHECK_S) > 0

    def _start_check_due(self, seq: int) -> None:
        with self._lock:
            if self._start_seq != seq or seq == 0:
                return
            if self._playing_now(self._start_date):   # 1.71 C1 : un signe de vie est arrivé : rien à dire
                self._start_check, self._start_seq = None, 0
                return
            if self._start_waits():   # 1.71 C2 : même numéro, nouvel essai ; `played` ou un arrêt l'annule toujours
                self._schedule_start_check(seq, TELL_RETRY_S)
                return
            self._start_check, self._start_seq = None, 0
        if self._is_listening():
            log.info("topo : commande sans départ (%d s, ecoute_ouverte)", int(START_CHECK_S))
        elif self._agent_busy():
            log.info("topo : phrase non dite (occupe)")
        else:
            log.info("topo : commande sans départ (%d s, dite)", int(START_CHECK_S))
            self._say_now(NOT_STARTED)

    def brief_view(self) -> dict:
        """2.10 : cartes visuelles du topo du jour + tranches de temps + lecture (route `GET /api/topo/brief`, clé obligatoire).

        Contenu privé (titres d'agenda, expéditeurs) : jamais dans `state_view` ni dans `/api/events`, seulement ici. Sans fichier de
        cartes (topo fait avant la 2.10), des cartes sont tirées du script ; sans rien, `available` est faux."""
        try:
            audio = self.audio_state()
        except Exception:  # noqa: BLE001
            audio = None
        try:
            state = self.state_view()
        except Exception:  # noqa: BLE001
            state = {"enabled": False, "today": None, "auto": {}}
        today = self._now_local().date().isoformat()
        auto_dir = self.dir / "auto"
        payload = None
        try:
            raw = json.loads((auto_dir / f"topo-{today}-brief.json").read_text(encoding="utf-8"))
            payload = raw if isinstance(raw, dict) and isinstance(raw.get("cards"), list) else None
        except (OSError, ValueError):
            payload = None
        card = state.get("today") if isinstance(state, dict) else None
        card_s = int(card.get("durée_s") or 0) if isinstance(card, dict) else 0
        if payload is None:
            try:
                script = json.loads((auto_dir / f"topo-{today}-script.json").read_text(encoding="utf-8"))
                rows = script.get("lines") if isinstance(script, dict) else None
            except (OSError, ValueError):
                rows = None
            if isinstance(rows, list) and rows:
                lang = "en" if lang_of(self._config()).startswith("en") else "fr"
                payload = topo_brief.fallback_brief_from_script(today, rows, card_s, lang)
        cards = payload.get("cards", []) if payload else []
        auto = state.get("auto") if isinstance(state, dict) and isinstance(state.get("auto"), dict) else {}
        making = bool(self.auto is not None and hasattr(self.auto, "making") and self.auto.making())
        if audio is not None:
            status = audio["state"]
        elif making or auto.get("etat") in ("ecriture", "audio"):
            status = "preparing"
        elif card is not None or cards:
            status = "ready"
        elif auto.get("etat") == "echec":
            status = "error"
        else:
            status = "empty"
        duration = int((payload or {}).get("duration_s") or 0) or card_s or (int(audio["duration_s"] or 0) if audio else 0)
        live = None if audio is None else {"id": "topo:" + audio["date"], "state": audio["state"], "position_s": audio["position_s"],
                                           "age_s": audio["age_s"], "duration_s": audio["duration_s"]}
        error_code = str(auto.get("code") or "") if status == "error" else ""
        return {"available": bool(cards), "status": status, "error_code": error_code, "date": today,
                "window_from": (payload or {}).get("window_from", today), "window_to": (payload or {}).get("window_to", today),
                "lang": (payload or {}).get("lang", "fr"), "duration_s": duration, "audio": live, "cards": cards,
                "segments": (payload or {}).get("segments", []), "can_play": bool(isinstance(state, dict) and state.get("enabled")),
                "weather_now": self._weather_now_view(cards)}

    def _weather_now_view(self, cards: list) -> dict | None:
        """2.17 : météo courante mise en cache (rafraîchie sans bloquer en arrière-plan ; repli sur la carte météo du jour)."""
        now_m = self._mono()
        cached = getattr(self, "_weather_now", None)
        if cached and now_m - cached[0] < 1500.0:
            return dict(cached[1])
        if not getattr(self, "_weather_fetching", False) and not os.environ.get("PYTEST_CURRENT_TEST"):
            self._weather_fetching = True
            cfg = self._config()
            city = topo_weather.valid_city(policy.setting(cfg, "topo_weather")) or topo_weather.valid_city(topo_zone.city_of(topo_zone.zone()))
            lang = "en" if lang_of(cfg).startswith("en") else "fr"

            def _fetch() -> None:
                try:
                    cur = topo_weather.current(city, lang=lang) if city else None
                    if cur:
                        self._weather_now = (self._mono(), cur)
                except Exception:  # noqa: BLE001
                    pass
                finally:
                    self._weather_fetching = False

            threading.Thread(target=_fetch, name="clovis-kumo-weather", daemon=True).start()
        if cached:
            return dict(cached[1])
        w_card = next((c for c in (cards or ()) if isinstance(c, dict) and c.get("kind") == "weather"), None)
        if w_card:
            hour = self._now_local().hour
            return {"kind": topo_weather.kind_from_summary(w_card.get("title")), "day": 6 <= hour < 21}
        return None

    def read_today_script(self, max_chars: int = 4500) -> str:
        """Script du topo du jour (fichier privé 0600 d'auto-fabrication), tronqué proprement, ou « »."""
        auto_dir = self.dir / "auto"
        today = self._now_local().date()
        candidates = [auto_dir / f"topo-{today.isoformat()}-script.json"]
        if not candidates[0].is_file() and auto_dir.is_dir():
            for path in sorted(auto_dir.glob("topo-*-script.json"), reverse=True):
                match = re.fullmatch(r"topo-(\d{4}-\d{2}-\d{2})-script\.json", path.name)
                if not match:
                    continue
                try:
                    age = (today - datetime.strptime(match.group(1), "%Y-%m-%d").date()).days
                except ValueError:
                    continue
                if 0 <= age <= 2:
                    candidates.append(path)
        for path in candidates:
            try:
                raw = json.loads(path.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                continue
            rows = raw.get("lines") if isinstance(raw, dict) else None
            if not isinstance(rows, list) or not rows:
                continue
            formatted = []
            for row in rows:
                if not isinstance(row, dict):
                    continue
                qui = "B" if str(row.get("qui") or "").strip().upper() == "B" else "A"
                texte = str(row.get("texte") or "").replace("<", "").replace(">", "").strip()
                if texte:
                    formatted.append(f"{qui} : {texte}")
            if formatted:
                joined = "\n".join(formatted)
                return joined if len(joined) <= max_chars else joined[:max(0, max_chars - 1)].rstrip() + "…"
        return ""

    # ------------------------------------------------------------------ fil de relève
    def start(self) -> None:
        with self._lock:
            self._purge()
            self._save()
        self._stop.clear()
        self._thread = threading.Thread(target=self._loop, name="clovis-topo", daemon=True)
        self._thread.start()

    def close(self) -> None:
        self._stop.set()
        with self._lock:
            self._deferred_post = None
            self._cancel_start_check()
        thread = self._thread
        if thread is not None and thread is not threading.current_thread():
            thread.join(timeout=2.0)

    def _loop(self) -> None:
        while not self._stop.wait(self._next_wait()):
            try:
                self.tick()
            except Exception as error:  # noqa: BLE001
                log.warning("topo : minuteur en échec (%s)", type(error).__name__)

    def _next_wait(self) -> float:
        now = self._now_local()
        seconds = SLOT_S - (now.minute * 60 + now.second) % SLOT_S + 1
        with self._lock:
            if self._proposal is not None:
                seconds = min(seconds, max(1.0, self._proposal["until"] - self._mono() + 0.5))
        return max(1.0, min(seconds, WAKE_CAP_S))

    def _kick_auto(self, cause: str) -> None:
        """Réveille le topo autonome (non bloquant) ; aucune exception n'en sort."""
        auto = self.auto
        if auto is None:
            return
        try:
            auto.kick(cause)
        except Exception as error:  # noqa: BLE001
            log.warning("topo : crochet auto en échec (%s)", type(error).__name__)

    def tick(self) -> None:
        """Un pas du minuteur : topo autonome, proposition expirée, puis relève du créneau (07:00, 07:05 … 11:55 locale)."""
        self._kick_auto("minuteur")   # avant le test de plage : l'autonome démarre dès 05 h 15
        with self._lock:
            self._expire_playing()
        self._tick_proposal()
        now = self._now_local()
        slot = now.strftime("%Y-%m-%d %H:") + str(now.minute // 5)
        if not topo_rules.in_window(now) or slot == self._last_slot:
            return
        self._last_slot = slot
        self.fetch("minuteur", wait=True)
