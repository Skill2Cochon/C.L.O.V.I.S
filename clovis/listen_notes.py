"""Écoute muette (1.36) : notes et listes ACCEPTÉES, et résumés si `mute_listen_keep = resume_7j`.

Seul fichier disque du mode : `~/.clovis/listen-notes.json` (600, écriture atomique). Jamais une citation, jamais la
transcription. Sans chemin, les notes restent en mémoire (tests, bureau sans disque). N'importe que `privacy`.
"""
from __future__ import annotations

import json
import logging
import os
import re
import secrets
import threading
import time
from pathlib import Path
from typing import Callable

from . import privacy

log = logging.getLogger("clovis.listen")

FILE_NAME = "listen-notes.json"
MAX_NOTES = 200
SUMMARY_DAYS = 7
KINDS = ("note", "liste", "resume")
UNREADABLE_CODES = ("json", "disque", "forme")   # la cause de `Unreadable` : jamais un chemin ni un message
SESSION_RE = re.compile(r"[0-9a-f]{16}")   # `token_hex(8)` : l'identifiant d'une séance, jamais un contenu


class Unreadable(OSError):
    """Lecture stricte : le fichier n'a pas pu être lu ou est illisible (jamais « rien de gardé »). `args[0]` : un code
    de `UNREADABLE_CODES` (json cassé, disque, forme inattendue) ; jamais un chemin."""


class ListenNotes:
    def __init__(self, path: Path | None = None, clock: Callable[[], float] = time.time):
        self._path, self._clock, self._lock = path, clock, threading.Lock()
        self._memory: list[dict] = []
        self._corrupt = False   # fichier lu mais illisible : mis de côté en `.bad` avant la prochaine écriture

    def _load(self, strict: bool = False) -> list[dict]:
        if self._path is None:
            return list(self._memory)
        try:
            data = json.loads(self._path.read_text(encoding="utf-8"))
        except FileNotFoundError:
            return []
        except ValueError:
            self._corrupt = True
            if strict:
                raise Unreadable("json") from None
            return []
        except OSError:
            if strict:
                raise Unreadable("disque") from None
            return []
        notes = data.get("notes") if isinstance(data, dict) else None
        if not isinstance(notes, list):
            self._corrupt = True
            if strict:
                raise Unreadable("forme") from None
            return []
        self._corrupt = False
        return [n for n in notes if isinstance(n, dict) and n.get("kind") in KINDS]

    def _save(self, notes: list[dict]) -> None:
        if self._path is None:
            self._memory = notes
        else:
            if self._corrupt:
                bad = self._path.with_name(self._path.name + ".bad")
                try:
                    os.replace(self._path, bad)   # jamais d'écrasement silencieux d'un fichier illisible
                    log.warning("écoute : fichier de notes illisible mis de côté (.bad)")
                except FileNotFoundError:
                    pass
                self._corrupt = False
            privacy.write_atomic(self._path, json.dumps({"notes": notes}, ensure_ascii=False))

    def _fresh(self, notes: list[dict]) -> list[dict]:
        limit = self._clock() - SUMMARY_DAYS * 86400
        return [n for n in notes if n["kind"] != "resume" or n.get("at", 0) >= limit]

    def _add(self, kind: str, title: str, items: list[str], session: str = "") -> str:
        entry = {"id": "n" + secrets.token_hex(4), "kind": kind, "title": privacy.redact(title)[:200],
                 "items": [privacy.redact(item)[:200] for item in items][:100], "at": self._clock()}
        if isinstance(session, str) and SESSION_RE.fullmatch(session):
            entry["session"] = session   # seul ajout : l'identifiant aléatoire de la séance, aucun contenu
        with self._lock:
            notes = [*self._fresh(self._load()), entry][-MAX_NOTES:]
            self._save(notes)   # lève OSError : l'appelant n'a rien rangé
        log.info("écoute : %s rangée (%d éléments)", kind, len(entry["items"]))
        return entry["id"]

    def add(self, kind: str, title: str, items: list[str], session: str = "") -> str:
        return self._add("liste" if kind == "liste" else "note", title, items, session)

    def add_summary(self, summary: str, session: str = "") -> str:
        return self._add("resume", summary, [], session)

    def list(self, session: str | None = None, strict: bool = False) -> list[dict]:
        """Sans argument : tout. Avec `session` : les seules entrées de cette séance. `strict` : lève `Unreadable`."""
        with self._lock:
            notes = self._fresh(self._load(strict))
        return notes if session is None else [n for n in notes if n.get("session") == session]

    def delete(self, note_id: str) -> bool:
        with self._lock:
            notes = self._load()
            kept = [n for n in notes if n.get("id") != note_id]
            if len(kept) == len(notes):
                return False
            self._save(kept)
        return True
