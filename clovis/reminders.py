"""Rappels datés (lot S1, partie B) : une échéance lue par le CODE dans la demande de l'utilisateur, un fichier privé.

Fichier : `~/.clovis/reminders.json` (dossier 700, fichier 600, réécriture atomique). Chaque rappel : id `b8` + 8 chiffres
(ne croise jamais un id du copilote, qui compte depuis 1), échéance, texte neutralisé, état attente | pret | dit |
perime. Le modèle ne fournit AUCUNE heure : `parse_when` lit la demande (heure dite, délai, « demain »). Bornes : 20
rappels actifs, texte de 200 caractères, échéance entre 5 secondes et 7 jours (17/11 : délais en secondes). Un rappel non dit 24 h après son échéance
est périmé et ne ressort plus.

Dire le rappel (jamais « à l'heure exacte » : l'app garde ses règles de silence) : le chemin du copilote (liste des
dossiers prêts, type `message`) vers l'heure, et un filet par le code (le premier tour après l'échéance commence par le
rappel). Quel que soit le chemin, un rappel n'est dit qu'une fois (`mark_said`).
Module sans dépendance au serveur : le magasin et `parse_when` (pur).
"""
from __future__ import annotations

import json
import logging
import re
import secrets
import threading
import time
import unicodedata
from datetime import datetime, timedelta
from pathlib import Path
from typing import Callable

from . import note_words, policy, privacy, store_check

log = logging.getLogger("clovis.reminders")

FILE_NAME = "reminders.json"
ID_RE = re.compile(r"b8[0-9]{8}")
ACTIVE_MAX = 20
TEXT_MAX = 200
FILE_MAX = 256 * 1024
MIN_AHEAD_S = 5
PRECISE_S = 600                  # rappel de moins de 10 minutes : l'heure annoncée porte les secondes
MAX_AHEAD_S = 7 * 86400
STALE_S = 24 * 3600
KEEP_DONE_S = 24 * 3600          # un rappel dit ou périmé reste ce temps sur le fichier, puis il est retiré
WAITING, READY, SAID, STALE = "attente", "pret", "dit", "perime"
ACTIVE_STATES = (WAITING, READY)

# ---------------------------------------------------------------- lecture de l'heure (pure)

_HOUR = frozenset({"h", "heure", "heures", "hour", "hours", "hr", "hrs"})
_MINUTE = frozenset({"min", "mins", "minute", "minutes"})
_SECOND = frozenset({"s", "sec", "secs", "seconde", "secondes", "second", "seconds"})
_DAY_WORDS = frozenset({"lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche", "prochain",
                        "prochaine", "janvier", "fevrier", "mars", "avril", "mai", "juin", "juillet", "aout",
                        "septembre", "octobre", "novembre", "decembre", "semaine",
                        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "next",
                        "january", "february", "march", "april", "may", "june", "july", "august",
                        "september", "october", "november", "december", "week"})
REASONS = {
    "aucune": "Je n'ai pas d'heure : redis-moi à quelle heure ou dans combien de temps (« à 16 h 45 », « dans 10 minutes »).",
    "plusieurs": "J'ai compris plusieurs heures : redis-moi une seule heure.",
    # 1.87 (banc du 02/12) : orienter vers ce qui marche au lieu d'affirmer une incapacité. Vérifié dans le code :
    # l'agenda (`agent_calendar`) crée un événement à toute date ; une routine dite à la voix se lance par sa phrase
    # (`routine_voice`), aucun déclencheur à heure fixe (`routine_rules.LATER_TRIGGERS`).
    "recurrent": ("Un rappel ne sert qu'une fois : redis-moi une seule heure. Pour ce qui revient, une routine peut te "
                  "le dire chaque fois que tu prononces sa phrase : demande « crée une routine »."),
    "jour": "Un rappel se règle pour aujourd'hui ou demain. Pour un autre jour, demande-moi de le mettre dans ton agenda.",
    "passe": "Cette heure est déjà passée aujourd'hui : dis « demain à … » ou précise l'heure (« 15 heures »).",
    "proche": "C'est dans moins de 5 secondes : je ne peux pas le promettre.",
    "loin": "C'est dans plus de 7 jours, trop loin pour un rappel : demande-moi de le mettre dans ton agenda.",
}


def _plain(text: object) -> str:
    base = unicodedata.normalize("NFKD", str(text or "").lower())
    return "".join(c for c in base if not unicodedata.combining(c))


def _tokens(request: object) -> list[str]:
    toks = re.findall(r"\d+|[a-z]+|:", _plain(request))
    out, i = [], 0
    while i < len(toks):
        if toks[i] == "apres" and i + 1 < len(toks) and toks[i + 1] == "midi":
            out.append("pm")
            i += 2
        else:
            out.append(toks[i])
            i += 1
    return note_words._numbers(out)


def _clock_at(toks: list[str], i: int) -> tuple[int, int, int] | None:
    """(heure, minute, indice suivant) d'une heure dite en `i` : « 16 h 45 », « 16 : 45 », « 16 h et quart », « midi »,
    ou en anglais « 9 am », « 6 : 30 pm », « noon », « midnight »."""
    word = toks[i]
    if word in ("midi", "noon"):
        half = toks[i + 1:i + 3] in (["et", "demi"], ["et", "demie"])
        return 12, 30 if half else 0, i + (3 if half else 1)
    if word == "midnight":
        return 0, 0, i + 1
    if word.isdigit() and i + 1 < len(toks) and toks[i + 1] in ("am", "pm"):
        hour = int(word)
        if 1 <= hour <= 12:
            if toks[i + 1] == "am" and hour == 12:
                hour = 0
            elif toks[i + 1] == "pm" and hour < 12:
                hour += 12
            return hour, 0, i + 2
        return None
    if not word.isdigit() or i + 1 >= len(toks) or toks[i + 1] not in _HOUR | {":"}:
        return None
    hour, j = int(word), i + 2
    minute = 0
    tail = toks[j:j + 2]
    if tail == ["et", "quart"]:
        minute, j = 15, j + 2
    elif tail in (["et", "demie"], ["et", "demi"]):
        minute, j = 30, j + 2
    elif j < len(toks) and toks[j].isdigit() and len(toks[j]) == 2 and not (
            j + 1 < len(toks) and toks[j + 1] in _HOUR | _MINUTE):
        minute, j = int(toks[j]), j + 1
    if j < len(toks) and toks[j] in ("am", "pm") and 1 <= hour <= 12:
        if toks[j] == "am" and hour == 12:
            hour = 0
        elif toks[j] == "pm" and hour < 12:
            hour += 12
        j += 1
    return hour, minute, j


_HALF = (["et", "demie"], ["et", "demi"], ["and", "a", "half"])
BAD_DELAY = -1   # délai lu mais impossible (« dans 1 h 75 ») : refusé, jamais arrondi


def _hours_tail(toks: list[str], j: int) -> tuple[int, int]:
    """(minutes, indice suivant) après « N h » d'un délai : « et quart », « et demie », « 30 », « 30 minutes », « and 30 minutes »."""
    tail = toks[j:j + 2]
    if tail == ["et", "quart"]:
        return 15, j + 2
    if tail in (["et", "demie"], ["et", "demi"]):
        return 30, j + 2
    if toks[j:j + 3] == ["and", "a", "half"]:
        return 30, j + 3
    k = j + 1 if toks[j:j + 1] in (["et"], ["and"]) and j + 1 < len(toks) and toks[j + 1].isdigit() else j
    if k < len(toks) and toks[k].isdigit() and not (k + 1 < len(toks) and toks[k + 1] in _HOUR):
        minute, k = int(toks[k]), k + 1
        return minute, k + 1 if k < len(toks) and toks[k] in _MINUTE else k
    return 0, j


def _minutes_tail(toks: list[str], j: int) -> tuple[int, int]:
    """(secondes, indice suivant) après « N minutes » d'un délai : « 30 », « 30 secondes », « et 30 secondes », « and 30 seconds »."""
    k = j + 1 if toks[j:j + 1] in (["et"], ["and"]) and j + 1 < len(toks) and toks[j + 1].isdigit() else j
    if k < len(toks) and toks[k].isdigit() and not (k + 1 < len(toks) and toks[k + 1] in _HOUR | _MINUTE):
        second, k = int(toks[k]), k + 1
        return second, k + 1 if k < len(toks) and toks[k] in _SECOND else k
    return 0, j


def _delay_at(toks: list[str], i: int) -> tuple[int, int] | None:
    """(secondes, indice suivant) d'un délai dit après « dans » ou « in » en `i`."""
    if toks[i] not in ("dans", "in") or i + 1 >= len(toks):
        return None
    rest = toks[i + 1:i + 6]
    if rest[:2] == ["un", "quart"] and rest[2:4] == ["d", "heure"]:
        return 15 * 60, i + 5
    if rest[:5] == ["a", "quarter", "of", "an", "hour"]:
        return 15 * 60, i + 6
    if rest[:1] in (["un"], ["une"]) and rest[1:3] == ["demi", "heure"]:
        return 30 * 60, i + 4
    if rest[:3] == ["half", "an", "hour"]:
        return 30 * 60, i + 4
    if rest[0] in ("un", "une", "a", "an") and len(rest) > 1 and rest[1] in _MINUTE | _HOUR | _SECOND:
        rest = ["1", *rest[1:]]
        toks = [*toks[:i + 1], "1", *toks[i + 2:]]
    if not (rest[0].isdigit() and len(rest) > 1 and rest[1] in _MINUTE | _HOUR | _SECOND):
        return None
    if rest[1] in _SECOND:
        return int(rest[0]), i + 3
    if rest[1] in _MINUTE:
        second, j = _minutes_tail(toks, i + 3)
        return (int(rest[0]) * 60 + second if second <= 59 else BAD_DELAY), j
    minute, j = _hours_tail(toks, i + 3)
    return (int(rest[0]) * 3600 + minute * 60 if minute <= 59 else BAD_DELAY), j


def _leftover(toks: list[str], j: int) -> bool:
    """Vrai si un délai est suivi d'un reste qui ressemble à un nombre ou à une demie : refusé, jamais ignoré."""
    return j < len(toks) and (toks[j].isdigit() or toks[j:j + 2] in (*_HALF, ["et", "quart"]))


def parse_when(request: object, now: float) -> tuple[float | None, str]:
    """(échéance en secondes, "") lue dans la demande, ou (None, raison de REASONS). Une seule heure, aujourd'hui ou
    demain, jamais récurrente, entre 1 minute et 7 jours devant `now`."""
    toks = _tokens(request)
    if ("chaque" in toks or "every" in toks or "daily" in toks or "weekly" in toks
            or any(a in ("tous", "toutes") and b == "les" for a, b in zip(toks, toks[1:]))):
        return None, "recurrent"
    if _DAY_WORDS & set(toks):
        return None, "jour"
    found, i = [], 0
    while i < len(toks):
        delay, clock = _delay_at(toks, i), _clock_at(toks, i)
        if delay:
            if delay[0] == BAD_DELAY:
                return None, "aucune"
            if _leftover(toks, delay[1]):
                return None, "plusieurs"
            found.append(("delay", delay[0]))
            i = delay[1]
        elif clock:
            found.append(("clock", clock[:2]))
            i = clock[2]
        else:
            i += 1
    if not found:
        return None, "aucune"
    if len(found) > 1:
        return None, "plusieurs"
    kind, value = found[0]
    if kind == "delay":
        due = now + value
    else:
        hour, minute = value
        if hour < 12 and ("pm" in toks or "soir" in toks):
            hour += 12
        if hour > 23 or minute > 59:
            return None, "aucune"
        day = (2 if ("apres" in toks and "demain" in toks) or ("after" in toks and "tomorrow" in toks)
               else 1 if ("demain" in toks or "tomorrow" in toks) else 0)
        base = datetime.fromtimestamp(now).replace(hour=hour, minute=minute, second=0, microsecond=0)
        due = (base + timedelta(days=day)).timestamp()
        if day == 0 and due <= now:
            return None, "passe"
    if due - now < MIN_AHEAD_S:
        return None, "proche"
    if due - now > MAX_AHEAD_S:
        return None, "loin"
    return due, ""


def hour_text(due: float, created: float | None = None) -> str:
    """« 16 h 45 », « 9 h » : l'heure d'un rappel, dite à voix haute. Rappel de moins de 10 minutes (`created` connu) :
    les secondes aussi, « 16 h 45 et 30 secondes »."""
    moment = datetime.fromtimestamp(due)
    text = "%d h %02d" % (moment.hour, moment.minute) if moment.minute else "%d h" % moment.hour
    if created is not None and 0 <= due - created < PRECISE_S and moment.second:
        text += " et %d seconde%s" % (moment.second, "s" if moment.second > 1 else "")
    return text


# ---------------------------------------------------------------- magasin

class Reminders:
    """Rappels sur disque ; chaque changement relit le fichier, le modifie en copie, puis le réécrit d'un bloc."""

    def __init__(self, path: Path, get_config: Callable[[], dict], clock: Callable[[], float] = time.time) -> None:
        self._path = Path(path)
        self._get_config = get_config
        self._clock = clock
        self._lock = threading.Lock()

    def enabled(self) -> bool:
        try:
            config = self._get_config()
        except Exception as error:   # configuration illisible : fonction coupée
            log.warning("rappels : configuration illisible (%s)", type(error).__name__)
            return False
        return policy.setting(config if isinstance(config, dict) else {}, "reminders_mode") == "on"

    def now(self) -> float:
        return self._clock()

    def _load(self) -> list[dict] | None:
        try:
            if not self._path.exists():
                return []
            if self._path.stat().st_size > FILE_MAX:
                return None
            raw = json.loads(self._path.read_text(encoding="utf-8"))
        except (OSError, ValueError, UnicodeDecodeError) as error:
            log.warning("rappels : fichier illisible (%s)", type(error).__name__)
            return None
        rows = raw.get("reminders") if isinstance(raw, dict) else None
        if not isinstance(rows, list):
            return None
        return [r for r in rows if isinstance(r, dict) and isinstance(r.get("id"), str) and ID_RE.fullmatch(r["id"])
                and isinstance(r.get("due"), (int, float)) and r.get("state") in (WAITING, READY, SAID, STALE)]

    def _save(self, rows: list[dict]) -> bool:
        try:
            privacy.write_atomic(self._path, json.dumps({"version": 1, "reminders": rows}, ensure_ascii=False, indent=1))
            return True
        except OSError as error:
            log.warning("rappels : fichier non écrit (%s)", type(error).__name__)
            return False

    def _advance(self, rows: list[dict], now: float) -> tuple[list[dict], bool, bool]:
        """(rangées à jour, une rangée est devenue prête, quelque chose a changé) : attente -> prêt à l'échéance, prêt ou
        attente -> périmé 24 h après, rappels finis retirés 24 h plus tard."""
        became, changed, out = False, False, []
        for row in rows:
            state = row["state"]
            if state in ACTIVE_STATES and now - row["due"] > STALE_S:
                row, changed = {**row, "state": STALE, "said_at": now}, True
            elif state == WAITING and now >= row["due"]:
                row, became, changed = {**row, "state": READY}, True, True
            if row["state"] in (SAID, STALE) and now - float(row.get("said_at") or row["due"]) > KEEP_DONE_S:
                changed = True
                continue
            out.append(row)
        return out, became, changed

    def _synced(self, now: float) -> list[dict] | None:
        """Rangées mises à jour pour `now` (écrites si elles ont changé) ; None si le fichier est illisible."""
        rows = self._load()
        if rows is None:
            return None
        fresh, _, changed = self._advance(rows, now)
        if changed:
            self._save(fresh)
        return fresh

    # ------------------------------------------------------------ lecture
    def newly_due(self, now: float | None = None) -> bool:
        """Vrai (une fois par rappel) quand un rappel vient de devenir prêt : le serveur réveille alors le sondage."""
        moment = self._clock() if now is None else now
        with self._lock:
            rows = self._load()
            if rows is None:
                return False
            fresh, became, changed = self._advance(rows, moment)
            if changed:
                self._save(fresh)
            return became

    def ready(self, now: float | None = None) -> list[dict]:
        """Rappels prêts et pas encore dits, du plus ancien au plus récent."""
        moment = self._clock() if now is None else now
        with self._lock:
            rows = self._synced(moment) or []
        return sorted((dict(r) for r in rows if r["state"] == READY), key=lambda r: r["due"])

    def all(self) -> list[dict]:
        with self._lock:
            return [dict(r) for r in (self._load() or [])]

    def get(self, reminder_id: str) -> dict | None:
        return next((r for r in self.all() if r["id"] == reminder_id), None)

    # ------------------------------------------------------------ écriture
    def add(self, due: float, text: object) -> tuple[dict | None, str]:
        """(rappel créé, "") ou (None, raison : vide, trop_long, plein, fichier, ecriture, relecture)."""
        clean = privacy.neutral(text, TEXT_MAX + 1).strip()
        if not clean:
            return None, "vide"
        if len(clean) > TEXT_MAX or len(str(text or "").strip()) > TEXT_MAX:
            return None, "trop_long"
        now = self._clock()
        with self._lock:
            rows = self._synced(now)
            if rows is None:
                return None, "fichier"
            twin = store_check.same_pending(rows, float(due), clean, now)
            if twin is not None:   # R6 : redit après un doute, le rappel est déjà sur disque
                log.info("rappels : doublon évité")
                return dict(twin), ""
            if sum(r["state"] in ACTIVE_STATES for r in rows) >= ACTIVE_MAX:
                return None, "plein"
            used = {r["id"] for r in rows}
            new_id = next(i for i in ("b8%08d" % secrets.randbelow(10 ** 8) for _ in range(100)) if i not in used)
            entry = {"id": new_id, "due": float(due), "text": clean, "created": now, "state": WAITING, "said_at": 0}
            if not self._save([*rows, entry]):
                return None, "ecriture"
            if not store_check.reminder_readback_ok(self._load(), entry):   # R5 : relu avant de dire « programmé »
                log.warning("rappels : relecture ratée")
                return None, "relecture"
        return entry, ""

    def mark_said(self, reminder_id: str) -> dict | None:
        """Passe un rappel prêt à « dit » ; None s'il n'est pas prêt (déjà dit, périmé, inconnu) : un seul dit au total."""
        now = self._clock()
        with self._lock:
            rows = self._synced(now)
            if rows is None:
                return None
            target = next((r for r in rows if r["id"] == reminder_id and r["state"] == READY), None)
            if target is None:
                return None
            said = {**target, "state": SAID, "said_at": now}
            if not self._save([said if r["id"] == reminder_id else r for r in rows]):
                return None   # « dit » non écrit : pas annoncé (sinon redit après un redémarrage)
        return said
