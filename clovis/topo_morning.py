"""19.4 : le topo du matin fabriqué par Clovis, sans PC (voix Gemini). Bibliothèque standard seule.

`TopoMorning.kick(cause)` ne bloque jamais : il vérifie les conditions dans l'ordre du cahier (§ 19.4 et 19.6), puis un seul fil
démon écrit le script (`TopoMaker.make`), fait le son (moteur), range le topo (`TopoDesk.adopt`) et le pose dans le Drive.
Deux tentatives par jour ; un préalable manquant pose un code sans consommer de tentative. Journal : nombres et codes seulement.
"""
from __future__ import annotations

import contextlib
import hashlib
import json
import logging
import os
import re
import threading
import time
from datetime import date as Date, datetime
from pathlib import Path
from typing import Callable

from . import llm, policy, privacy, topo_brief, topo_script, topo_weather, topo_zone
from .google_auth import GoogleError
from .topo_rules import Card

log = logging.getLogger("clovis.topo")

STATE_FILE = "topo-auto-etat.json"
SUBDIR = "auto"
START_MIN, END_MIN, DEMAND_MIN = 5 * 60 + 15, 12 * 60, 4 * 60   # 05 h 15, midi, 04 h 00 (demande à la voix)
ATTEMPTS_MAX = 2
RETRY_S = 300.0        # deux tentatives : au moins 5 minutes entre elles
REFUND_S = 60.0        # tentative rendue (préalable manquant) : une minute avant de réessayer
DEMAND_END = 23 * 60   # une demande à la voix après 23 h finirait le lendemain : refusée
HOLD_S = 900.0         # fabrication « en cours » : 15 minutes au plus
HOLD_CAUSES = ("minuteur", "ecran")
DRIVE_TRIES = 5
DRIVE_GAP_S = 300.0
ETATS = ("attente", "ecriture", "audio", "pret", "echec")
DRIVE_ETATS = ("", "en_attente", "fait", "echec")
CODE_RE = re.compile(r"^[a-z_0-9]{0,24}$")
NAME_RE = re.compile(r"^topo-(\d{4}-\d{2}-\d{2})\.(part|audio)$")
SCRIPT_SUFFIX = "-script.json"
SCRIPT_RE = re.compile(r"^topo-(\d{4}-\d{2}-\d{2})-script\.json$")
BRIEF_SUFFIX = "-brief.json"   # 2.10 : cartes visuelles du topo (privé, 0600, purgées au changement de jour)
BRIEF_RE = re.compile(r"^topo-(\d{4}-\d{2}-\d{2})-brief\.json$")
BINARY = getattr(os, "O_BINARY", 0)
NO_STATE = {"date": "", "etat": "attente", "code": "", "tentatives": 0, "drive": "", "essais_drive": 0, "folders": {},
            "card": None, "kind": "mp3"}


class TopoMorning:
    def __init__(self, desk: object, hub: object, maker_of: Callable[[], object], engine_of: Callable[[dict], object],
                 shelf_of: Callable[[], object], clock: Callable[[], float] = time.time,
                 mono: Callable[[], float] = time.monotonic, zone: Callable[[], str] = topo_zone.zone,
                 has_key: "Callable[[dict], bool] | None" = None) -> None:
        self._desk, self._hub = desk, hub
        self._maker_of, self._engine_of, self._shelf_of = maker_of, engine_of, shelf_of
        self._clock, self._mono, self._zone, self._has_key = clock, mono, zone, has_key or llm.has_key
        self._dir = Path(desk.dir) / SUBDIR
        privacy.private_dir(self._dir)
        self._gate = threading.Lock()    # un seul fil à la fois (essai non bloquant)
        self._lock = threading.Lock()    # l'état ; jamais tenu pendant un appel au bureau
        self._thread: threading.Thread | None = None
        self._making_since: float | None = None
        self._last_try: float | None = None
        self._drive_at: float | None = None
        self._st = self._load()
        self._sweep(self._today())

    # ------------------------------------------------------------------ état
    def _now(self) -> datetime:
        tz = self._desk._tz()
        return datetime.fromtimestamp(self._clock(), tz) if tz else datetime.fromtimestamp(self._clock()).astimezone()

    def _today(self) -> str:
        return self._now().date().isoformat()

    def _load(self) -> dict:
        """État relu prudemment (illisible = neuf). Un état d'un processus mort (ecriture, audio) redevient `attente`."""
        try:
            raw = json.loads((Path(self._desk.dir) / STATE_FILE).read_text(encoding="utf-8"))
        except (OSError, ValueError):
            raw = None
        st = dict(NO_STATE, folders={})
        if not isinstance(raw, dict):
            return st
        def whole(key: str, high: int) -> int:
            value = raw.get(key)
            return value if type(value) is int and 0 <= value <= high else 0
        date, code, folders = raw.get("date"), raw.get("code"), raw.get("folders")
        st.update(date=date if isinstance(date, str) and re.fullmatch(r"\d{4}-\d{2}-\d{2}", date) else "",
                  code=code if isinstance(code, str) and CODE_RE.fullmatch(code) else "",
                  tentatives=whole("tentatives", ATTEMPTS_MAX), essais_drive=whole("essais_drive", DRIVE_TRIES),
                  drive=raw.get("drive") if raw.get("drive") in DRIVE_ETATS else "",
                  etat=raw.get("etat") if raw.get("etat") in ETATS else "attente",
                  folders={k: v for k, v in folders.items() if isinstance(k, str) and isinstance(v, str)}
                  if isinstance(folders, dict) else {},
                  card=raw["card"] if Card.from_dict(raw.get("card")) is not None else None,
                  kind=raw.get("kind") if raw.get("kind") in ("mp3", "wav", "script") else "mp3")
        if st["etat"] in ("ecriture", "audio"):
            st["etat"] = "attente"   # un processus mort : la tentative reste comptée
        return st

    def _save(self) -> None:   # sous `_lock`
        try:
            privacy.write_atomic(Path(self._desk.dir) / STATE_FILE, json.dumps(self._st, ensure_ascii=False))
        except OSError as error:
            log.warning("topo auto : etat non ecrit (%s)", type(error).__name__)

    def _set(self, **fields: object) -> None:
        with self._lock:
            self._st.update(fields)
            self._save()

    def _roll(self, today: str) -> None:
        """Un nouveau jour : état neuf (les dossiers du Drive restent connus), restes d'hier effacés."""
        with self._lock:
            if self._st["date"] == today:
                return
            self._st = dict(NO_STATE, date=today, folders=self._st["folders"])
            self._last_try = self._drive_at = None
            self._save()
        self._sweep(today)

    def _sweep(self, today: str) -> None:
        """Efface les `.part` et `.audio` d'un jour passé, et les blocs de son (`.bin`) restés d'un autre jour que l'état."""
        try:
            names = list(self._dir.iterdir())
        except OSError:
            return
        for path in names:
            match = NAME_RE.fullmatch(path.name) or SCRIPT_RE.fullmatch(path.name) or BRIEF_RE.fullmatch(path.name)
            stale = match is not None and match.group(1) != today
            if stale or (self._st["date"] != today or not self._st["tentatives"]) and path.suffix in (".bin", ".tmp"):
                self._unlink(path)

    @staticmethod
    def _unlink(path: Path) -> None:
        with contextlib.suppress(OSError):
            path.unlink()

    def _copy(self, today: str, ext: str = "audio") -> Path:
        return self._dir / f"topo-{today}.{ext}"

    # ------------------------------------------------------------------ lecture
    def _on(self, config: dict) -> bool:
        try:
            return policy.setting(config, "topo_mode") == "on" and policy.setting(config, "topo_auto") == "on"
        except Exception:  # noqa: BLE001 (réglage inconnu : éteint)
            return False

    def view(self) -> dict:
        """Pour `state_view` : {on, etat, code, drive}. Ne touche pas au verrou du bureau."""
        today = self._today()
        with self._lock:
            st = self._st if self._st["date"] == today else NO_STATE
            etat, code, drive = st["etat"], st["code"], st["drive"]
        try:
            on = policy.setting(self._desk._config(), "topo_auto") == "on"
        except Exception:  # noqa: BLE001
            on = False
        return {"on": on, "etat": etat, "code": code, "drive": drive}

    def is_local_today(self, today: str) -> bool:
        """Vrai si le topo fabriqué aujourd'hui est un script local de secours (et non un audio studio)."""
        with self._lock:
            return self._st["date"] == today and self._st["etat"] == "pret" and self._st["kind"] == "script"

    def reset_for_upgrade(self, today: str, manual_quota: bool = False) -> bool:
        """Remet l'état du jour à zéro pour relancer (secours local -> Gemini, ou relance manuelle). Retourne Faux si bloqué."""
        if self.making():
            return False
        maker = self._maker_of()
        if manual_quota:
            quota = getattr(maker, "_quota", None)
            if quota is not None and hasattr(quota, "grant_manual") and not quota.grant_manual():
                self._set(etat="echec", code="budget")
                return False
        with self._lock:
            self._st = dict(NO_STATE, date=today, folders=self._st["folders"])
            self._last_try = None
            self._save()
        self._unlink(self._copy(today, "part"))
        self._unlink(self._copy(today))
        self._unlink(self._dir / f"topo-{today}{SCRIPT_SUFFIX}")
        self._unlink(self._dir / f"topo-{today}{BRIEF_SUFFIX}")
        if hasattr(maker, "forget"):
            maker.forget(today)
        return True

    def making(self) -> bool:
        """Une fabrication tourne depuis moins de 15 minutes. Sans verrou : lu par le bureau sous son verrou."""
        since = self._making_since
        return since is not None and self._mono() - since < HOLD_S

    def holding(self, cause: str) -> bool:
        """La relève `minuteur` ou `ecran` du PC attend pendant la fabrication ; une `demande` à la voix passe."""
        return cause in HOLD_CAUSES and self.making()

    def join(self, timeout: "float | None" = None) -> None:
        """Attend la fin du fil en cours (tests)."""
        if self._thread is not None and self._thread is not threading.current_thread():
            self._thread.join(timeout)

    # ------------------------------------------------------------------ déclenchement
    def kick(self, cause: str) -> None:
        """Non bloquant : évalue les conditions, puis lance le fil s'il y a quelque chose à faire. Aucune exception n'en sort."""
        try:
            config = self._desk._config()
            if not self._on(config) or not self._gate.acquire(blocking=False):
                return
        except Exception:  # noqa: BLE001
            return
        job = None
        try:
            job = self._plan(cause, config)
            if job is None and not self._drive_due():
                self._gate.release()
                return
            self._thread = threading.Thread(target=self._go, args=(job,), name="clovis-topo-auto", daemon=True)
            self._thread.start()
        except Exception as error:  # noqa: BLE001
            self._making_since = None
            self._gate.release()
            self._broken(error)

    def _broken(self, error: BaseException) -> None:
        log.warning("topo auto : erreur interne (%s)", type(error).__name__)
        self._set(etat="echec", code="interne")

    def _card_today(self, today: str) -> bool:
        desk = self._desk
        with desk._lock:
            day = desk._day(today)
            return day is not None and Card.from_dict(day["card"]) is not None

    def _missing(self, code: str) -> None:
        """Préalable manquant : état `echec` et code, aucune tentative consommée, nouvel essai au kick suivant."""
        with self._lock:
            changed = (self._st["code"], self._st["etat"]) != (code, "echec")
            self._st.update(etat="echec", code=code)
            if changed:
                self._save()
                log.info("topo auto : prealable manquant (code %s)", code)

    def _plan(self, cause: str, config: dict) -> "dict | None":
        """Conditions du § 19.4 dans l'ordre ; rend le travail à faire ou None. Consomme la tentative quand elle part."""
        now = self._now()
        today = now.date().isoformat()
        self._roll(today)
        minutes = now.hour * 60 + now.minute
        if not (START_MIN <= minutes < END_MIN or (cause == "demande" and DEMAND_MIN <= minutes < DEMAND_END)
                or cause == "manuel"):
            return None
        with self._lock:
            etat, tries = self._st["etat"], self._st["tentatives"]
        if etat == "pret" or tries >= ATTEMPTS_MAX or self._card_today(today):
            return None
        if self._last_try is not None and cause != "manuel" and self._mono() - self._last_try < RETRY_S:
            return None
        maker = self._maker_of() if self._hub.connected() else None
        if maker is None:
            return self._missing("non_relie")
        if not self._has_key(config):
            return self._missing("pas_de_modele")
        engine = self._engine_of(config)
        if engine is None:
            return self._missing("pas_de_cle")
        self._last_try = self._making_since = self._mono()
        self._set(etat="ecriture", code="", tentatives=tries + 1)
        log.info("topo auto : fabrication (cause %s, tentative %d)", cause[:20], tries + 1)
        return {"cause": cause, "config": config, "maker": maker, "engine": engine, "day": Date.fromisoformat(today)}

    def _go(self, job: "dict | None") -> None:
        """Le fil : fabrication (si planifiée) puis Drive. Rien n'en sort ; la porte se rouvre toujours."""
        try:
            if job is not None:
                self._make(job)
                self._making_since = None   # l'envoi au Drive ne retient ni la relève du PC, ni la phrase « Je prépare »
            self._drive_step()
        except Exception as error:  # noqa: BLE001
            self._broken(error)
        finally:
            self._making_since = None
            self._gate.release()

    # ------------------------------------------------------------------ fabrication
    def _failed(self, code: str, refund: bool = False) -> None:
        code = code if CODE_RE.fullmatch(code or "") and code else "interne"
        with self._lock:
            if refund:   # le préalable manquait en réalité : la tentative n'est pas comptée
                self._st["tentatives"] = max(0, self._st["tentatives"] - 1)
                self._last_try = self._mono() - RETRY_S + REFUND_S
            self._st.update(etat="echec", code=code)
            self._save()
        log.info("topo auto : echec (code %s, tentatives %d)", code, self._st["tentatives"])

    def _make(self, job: dict) -> None:
        day, config, today = job["day"], job["config"], job["day"].isoformat()
        city = topo_weather.valid_city(topo_zone.city_of(self._zone()))
        mode = "solo" if getattr(job["engine"], "name", "") == "local" else "duo"
        state = job["maker"].make(day, city, self._now(), (), mode=mode, on_demand=job["cause"] in ("demande", "manuel"),
                                  format=policy.setting(config, "topo_format"), length=policy.setting(config, "topo_length"))
        script = job["maker"].script_of(today) if getattr(state, "state", "") == "scripted" else None
        include_mails = policy.setting(config, "topo_mails") == "on"
        if script is None:
            code = getattr(state, "code", "") or "ecriture"
            self._failed(code, refund=code in ("non_relie", "pas_de_cle", "en_cours"))
            if code == "en_cours":   # une autre fabrication tient le fabricant : pas un échec
                self._set(etat="attente", code="")
            return
        lines = topo_script.spoken_lines(script, include_mails=include_mails)
        if not lines:
            self._failed("vide")
            return
        self._save_script(today, lines)
        self._set(etat="audio")
        part = self._copy(today, "part")
        self._unlink(part)
        try:
            result = job["engine"].render(lines, part, config, self._dir, day)
        except Exception as error:  # noqa: BLE001
            code = getattr(error, "code", "")
            if not isinstance(code, str) or not code:
                log.warning("topo auto : erreur du moteur (%s)", type(error).__name__)
            self._unlink(part)
            self._failed(code if isinstance(code, str) else "interne")
            return
        log.info("topo auto : audio (moteur %s, genre %s, blocs %d, duree_s %d, octets %d, jetons %d, millimes %d)",
                 re.sub(r"[^a-z0-9_]", "", str(getattr(job["engine"], "name", "")).lower())[:20],
                 result.kind, result.blocs, result.seconds, result.octets, result.jetons, round(result.dollars * 1000))
        self._save_brief(today, job["maker"], script, include_mails, result.seconds, getattr(result, "chunks", ()))
        self._settle(result, today)

    def _save_brief(self, today: str, maker: object, script: object, include_mails: bool, seconds: object,
                    chunks: tuple = ()) -> None:
        """Cartes visuelles + tranches de temps du jour (fichier privé 0600). Un échec ne coûte jamais le topo ; rien n'est journalisé."""
        try:
            draft = maker.brief_of(today)
            if not isinstance(draft, dict):
                return
            payload = topo_brief.finalize_brief(draft, script, include_mails, float(seconds or 0), chunks=chunks)
            privacy.write_atomic(self._dir / f"topo-{today}{BRIEF_SUFFIX}", json.dumps(payload, ensure_ascii=False))
        except Exception as error:  # noqa: BLE001
            log.warning("topo auto : cartes non écrites (%s)", type(error).__name__)
    def _settle(self, result: object, today: str) -> None:
        path = Path(result.path)
        try:
            sha, octets = self._digest(path)
        except OSError:
            self._failed("interne")
            return
        card = Card(today, self._now(), sha, octets, int(result.seconds))
        is_script = result.kind == "script"
        kind = "script" if is_script else ("wav" if result.kind == "wav" else "mp3")
        copied = False if is_script else self._keep_copy(path, self._copy(today))   # script local : reste sur le téléphone
        scope = False if is_script else self._scope()
        with self._lock:
            self._st.update(card=card.to_dict(), kind=kind, drive="en_attente" if copied and scope else "", essais_drive=0)
            self._save()
        verdict = self._desk.adopt(card, path)
        if verdict == "ok":
            self._set(etat="pret", code="")
            return
        self._unlink(path)
        self._unlink(self._copy(today))   # un topo non retenu ne part jamais dans le Drive
        self._set(card=None, drive="")
        self._failed("existe" if verdict == "existe" else "refus")

    def _save_script(self, today: str, lines) -> None:
        """Garde une copie privée (0600) du script du jour pour le débat post-topo (`topo(action='read')`)."""
        try:
            payload = {"date": today, "lines": [{"qui": l.qui, "texte": l.texte} for l in lines]}
            privacy.write_atomic(self._dir / f"topo-{today}{SCRIPT_SUFFIX}", json.dumps(payload, ensure_ascii=False))
        except OSError:
            pass

    @staticmethod
    def _digest(path: Path) -> tuple[str, int]:
        digest, total = hashlib.sha256(), 0
        with path.open("rb") as stream:
            for block in iter(lambda: stream.read(1 << 20), b""):
                digest.update(block)
                total += len(block)
        return digest.hexdigest(), total

    @staticmethod
    def _keep_copy(source: Path, target: Path) -> bool:
        """Copie privée (0600) de l'audio, gardée pour le Drive jusqu'à son envoi."""
        try:
            handle = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | BINARY, 0o600)
            with os.fdopen(handle, "wb") as out, source.open("rb") as stream:
                for block in iter(lambda: stream.read(1 << 20), b""):
                    out.write(block)
            return True
        except OSError:
            return False

    # ------------------------------------------------------------------ Drive
    def _scope(self) -> bool:
        try:
            return bool(self._hub.has_scope("drivefile"))
        except Exception:  # noqa: BLE001
            return False

    def _drive_due(self) -> bool:
        """Une copie attend, le droit est donné, moins de 5 essais, au moins 5 minutes depuis le dernier."""
        today = self._today()
        with self._lock:
            st = self._st
            if st["date"] != today or st["card"] is None or st["drive"] in ("fait", "echec"):
                return False
            if st["essais_drive"] >= DRIVE_TRIES:
                return False
        if not self._copy(today).is_file() or not self._scope():
            return False
        return self._drive_at is None or self._mono() - self._drive_at >= DRIVE_GAP_S

    def _drive_step(self) -> None:
        if not self._drive_due():
            return
        today = self._today()
        with self._lock:
            tries = self._st["essais_drive"] + 1
            card, kind, folders = self._st["card"], self._st["kind"], dict(self._st["folders"])
            self._st.update(drive="en_attente", essais_drive=tries)
            self._save()
        self._drive_at = self._mono()
        copy, code = self._copy(today), ""
        try:
            _, folders = self._shelf_of().store(Date.fromisoformat(today), copy, kind, card, folders)
        except GoogleError as error:
            code = error.code if isinstance(error.code, str) and CODE_RE.fullmatch(error.code) else "interne"
            known = getattr(error, "folders", None)
            folders = known if isinstance(known, dict) else folders
        except Exception as error:  # noqa: BLE001
            log.warning("topo auto : drive (erreur %s)", type(error).__name__)
            code = "interne"
        folders = {k: v for k, v in folders.items() if isinstance(k, str) and isinstance(v, str)}
        if not code:
            self._unlink(copy)
            self._set(drive="fait", folders=folders)
            return
        if code == "drive_scope":
            try:
                self._hub.drop_scope("drivefile")
            except Exception as error:  # noqa: BLE001
                log.warning("topo auto : droit non retire (%s)", type(error).__name__)
            self._set(drive="", folders=folders)   # le droit repart à zéro : l'envoi reprend s'il est redonné
            return
        if tries >= DRIVE_TRIES:
            self._unlink(copy)
            self._set(drive="echec", folders=folders)
            log.info("topo auto : drive (abandon, essais %d)", tries)
            return
        self._set(drive="en_attente", folders=folders)
