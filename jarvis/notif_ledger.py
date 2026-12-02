"""1.48 L2 : registre durable des notifications (`~/.jarvis/notif_ledger.json`, 600, écriture atomique).

Une entrée : id (`n` + 12 hex de SHA-256 de la clé Android : jamais la clé brute), paquet, niveau, heure, état
(`nouvelle` `dite` `accusee` `rangee` `expiree`), rappels, dossier lié, raison de tri. JAMAIS de titre, de texte ni de
nom : ni dans le fichier, ni dans un journal. 500 entrées au plus, 7 jours.
"""
from __future__ import annotations

import hashlib
import hmac
import json
import logging
import os
import threading
import time
from pathlib import Path
from typing import Callable

log = logging.getLogger("jarvis.registre")

FILE_NAME = "notif_ledger.json"
NEW, SAID, ACKED, SORTED, EXPIRED = "nouvelle", "dite", "accusee", "rangee", "expiree"
STATES = (NEW, SAID, ACKED, SORTED, EXPIRED)
MAX_ENTRIES = 500
MAX_AGE_S = 7 * 24 * 3600
ACK_WINDOW_S = 120
REMINDER_DELAYS_S = (300, 1200, 3600)   # +5 min, +20 min, +1 h après la première lecture
LAST_GRACE_S = 600                      # après le 3e rappel : 10 minutes, puis `expiree`
MAX_REMINDERS = len(REMINDER_DELAYS_S)
REASONS = frozenset({"", "niveau_ignore", "niveau_silent", "groupe", "code_2fa", "doublon", "bloquee", "sensible",
                     "hors_carnet", "titre_generique", "retiree", "economie"})


_salt: bytes = b""


def set_salt(salt: bytes) -> None:
    """Sel propre à l'installation (HMAC) : l'id d'une clé de notification ne peut pas être inversé par force brute."""
    global _salt
    _salt = bytes(salt)


def load_salt(path: Path) -> bytes:
    """Lit (ou crée, en 600) le sel à côté du registre. Illisible et non créable : sel de processus, jamais vide."""
    try:
        data = Path(path).read_bytes()
        if len(data) >= 16:
            return data
    except OSError:
        pass
    salt = os.urandom(32)
    try:
        Path(path).parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        Path(path).write_bytes(salt)
        os.chmod(path, 0o600)
    except OSError as error:
        log.warning("registre : sel non écrit (%s)", type(error).__name__)
    return salt


def make_id(raw_key: str) -> str:
    key = _salt or _process_salt
    return "n" + hmac.new(key, str(raw_key).encode("utf-8"), hashlib.sha256).hexdigest()[:12]


_process_salt = os.urandom(32)


def _int(value: object) -> int:
    return value if type(value) is int and value >= 0 else 0


def _clean(raw: object) -> dict | None:
    if not isinstance(raw, dict):
        return None
    ident, state = raw.get("id"), raw.get("state")
    if not (isinstance(ident, str) and ident.startswith("n") and len(ident) == 13) or state not in STATES:
        return None
    reason = raw.get("reason") if raw.get("reason") in REASONS else ""
    return {"id": ident, "package": str(raw.get("package") or "")[:200], "level": str(raw.get("level") or "")[:20],
            "at": _int(raw.get("at")), "state": state, "said_at": _int(raw.get("said_at")),
            "reminders": min(_int(raw.get("reminders")), MAX_REMINDERS), "next_at": _int(raw.get("next_at")),
            "briefing": str(raw.get("briefing") or "")[:20], "reason": reason}


class Ledger:
    def __init__(self, path: Path, clock: Callable[[], float] = time.time) -> None:
        self._path, self._clock = Path(path), clock
        set_salt(load_salt(self._path.with_name("notif_ledger.salt")))   # id non inversible (HMAC), sel en 600
        self._lock = threading.Lock()
        self._entries: list[dict] = []
        self._load()

    # ------------------------------------------------------------ fichier
    def _load(self) -> None:
        try:
            data = json.loads(self._path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return
        rows = data.get("entries") if isinstance(data, dict) else None
        cleaned = [row for row in (_clean(raw) for raw in rows or []) if row is not None]
        self._entries = self._trimmed(cleaned)

    def _trimmed(self, entries: list[dict]) -> list[dict]:
        horizon = int(self._clock()) - MAX_AGE_S
        kept = [e for e in entries if e["at"] >= horizon]
        return kept[-MAX_ENTRIES:]

    def _save(self) -> None:
        temporary = self._path.with_suffix(".tmp")
        try:
            self._path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
            temporary.write_text(json.dumps({"version": 1, "entries": self._entries}), encoding="utf-8")
            os.chmod(temporary, 0o600)
            temporary.replace(self._path)
        except OSError as error:
            log.warning("registre : écriture impossible (%s)", type(error).__name__)

    def _find(self, ident: str) -> dict | None:
        return next((e for e in self._entries if e["id"] == ident), None)

    def _replace(self, ident: str, **changes: object) -> dict | None:
        for index, entry in enumerate(self._entries):
            if entry["id"] == ident:
                updated = {**entry, **changes}
                self._entries = [*self._entries[:index], updated, *self._entries[index + 1:]]
                return updated
        return None

    # ------------------------------------------------------------ écriture
    def note(self, raw_key: str, package: str, level: str, state: str = NEW, reason: str = "",
             fresh: bool = False) -> str:
        """Inscrit une notification ; la même clé reposée garde SON entrée. Un état déjà plus avancé n'est jamais
        rétrogradé, sauf `fresh` (texte vraiment nouveau) qui rouvre une entrée close en `nouvelle`."""
        ident, now = make_id(raw_key), int(self._clock())
        reason = reason if reason in REASONS else ""
        with self._lock:
            current = self._find(ident)
            if current is None:
                self._entries = self._trimmed([*self._entries, {
                    "id": ident, "package": str(package)[:200], "level": str(level)[:20], "at": now, "state": state,
                    "said_at": 0, "reminders": 0, "next_at": 0, "briefing": "", "reason": reason}])
            elif fresh and current["state"] != NEW:
                self._replace(ident, state=state, at=now, level=level, said_at=0, reminders=0, next_at=0,
                              briefing="", reason=reason)
            else:
                self._replace(ident, at=now)
            self._save()
        return ident

    def link(self, ident: str, briefing_id: str) -> None:
        with self._lock:
            if self._replace(ident, briefing=str(briefing_id)[:20]) is not None:
                self._save()

    def set_state(self, ident: str, state: str, reason: str = "") -> bool:
        with self._lock:
            changes = {"state": state}
            if reason in REASONS and reason:
                changes["reason"] = reason
            done = self._replace(ident, **changes) is not None
            if done:
                self._save()
        return done

    def mark_said(self, ident: str) -> bool:
        """Lue à voix haute : `dite`, rappels remis à zéro, premier rappel dans 5 minutes (niveau `important`)."""
        now = int(self._clock())
        with self._lock:
            entry = self._find(ident)
            if entry is None:
                return False
            important = entry["level"] == "important"
            self._replace(ident, state=SAID, said_at=now, reminders=0,
                          next_at=now + REMINDER_DELAYS_S[0] if important else 0)
            self._save()
        return True

    def touch_said(self, ident: str) -> None:
        """Un rappel vient d'être relu à voix haute : la fenêtre de 120 s de l'accusé repart de cet instant."""
        with self._lock:
            if self._replace(ident, said_at=int(self._clock())) is not None:
                self._save()

    def ack_latest(self, window_s: int = ACK_WINDOW_S) -> str:
        """L'accusé de l'utilisateur : la plus récente entrée `dite` de niveau `important` lue il y a moins de `window_s`
        secondes passe `accusee`. Rend son id, ou "" s'il n'y en a aucune."""
        now = int(self._clock())
        with self._lock:
            live = [e for e in self._entries if e["state"] == SAID and e["level"] == "important"
                    and 0 <= now - e["said_at"] <= window_s]
            if not live:
                return ""
            latest = max(live, key=lambda e: e["said_at"])
            self._replace(latest["id"], state=ACKED, next_at=0)
            self._save()
        return latest["id"]

    def due_reminders(self) -> list[dict]:
        now = int(self._clock())
        with self._lock:
            return [dict(e) for e in self._entries if e["state"] == SAID and e["level"] == "important"
                    and e["next_at"] and e["next_at"] <= now]

    def advance(self, ident: str) -> tuple[str, int]:
        """Un rappel vient d'être donné (ou, après le 3e, le délai de grâce est écoulé). Rend (« rappel » | « expiree »,
        numéro du rappel)."""
        now = int(self._clock())
        with self._lock:
            entry = self._find(ident)
            if entry is None:
                return "", 0
            count = entry["reminders"]
            if count >= MAX_REMINDERS:
                self._replace(ident, state=EXPIRED, next_at=0)
                self._save()
                return EXPIRED, count
            count += 1
            # Échéances comptées depuis la précédente (la première lecture n'est plus mesurée : `said_at` suit la dernière
            # lecture, pour que « merci » dit après un rappel reste un accusé).
            gap = REMINDER_DELAYS_S[count] - REMINDER_DELAYS_S[count - 1] if count < MAX_REMINDERS else LAST_GRACE_S
            anchor = entry["next_at"] if entry["next_at"] else now
            self._replace(ident, reminders=count, next_at=max(anchor + gap, now + 1))
            self._save()
        return "rappel", count

    def drop_important_reminders(self) -> int:
        """Économiseur : aucun rappel n'est donné ; les échéances sont repoussées d'une minute (rien n'expire)."""
        now = int(self._clock())
        moved = 0
        with self._lock:
            for entry in list(self._entries):
                if entry["state"] == SAID and entry["next_at"] and entry["next_at"] <= now:
                    self._replace(entry["id"], next_at=now + 60)
                    moved += 1
            if moved:
                self._save()
        return moved

    # ------------------------------------------------------------ lecture
    def get(self, ident: str) -> dict | None:
        with self._lock:
            entry = self._find(ident)
            return dict(entry) if entry else None

    def by_briefing(self, briefing_id: str) -> dict | None:
        with self._lock:
            found = next((e for e in reversed(self._entries) if e["briefing"] == briefing_id), None)
            return dict(found) if found else None

    def counts(self) -> dict[str, int]:
        with self._lock:
            return {state: sum(1 for e in self._entries if e["state"] == state) for state in STATES}

    def entries(self, state: str | None = None, limit: int = 50) -> list[dict]:
        with self._lock:
            rows = [e for e in self._entries if state is None or e["state"] == state]
            return [dict(e) for e in reversed(rows)][:limit]

    def startup_line(self) -> str:
        counts = self.counts()
        return "registre : %d entrées (%d nouvelles, %d dites, %d accusées, %d rangées, %d expirées)" % (
            sum(counts.values()), counts[NEW], counts[SAID], counts[ACKED], counts[SORTED], counts[EXPIRED])
