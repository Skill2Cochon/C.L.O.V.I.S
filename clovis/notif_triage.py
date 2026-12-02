"""1.48 L2 : tri des notifications AVANT tout appel au modèle. Décision pure + compteurs ; aucun texte, aucun nom.

Ordre du contrat (§L2) : 1. niveau `ignore` ; 2. paquet bloqué ; 3. groupe ; 4. code, 2FA, banque ; 5. doublon ;
6. WhatsApp à titre générique ; 7. Gmail hors carnet sans Google connecté ; 8. niveau `silent` ; 9. économiseur actif et
niveau autre qu'`important`. Sinon : messagerie -> dossier (modèle), autre paquet -> dossier `notice` (sans modèle).
"""
from __future__ import annotations

import logging
import threading
import time
from dataclasses import dataclass
from typing import Callable

from . import notif_levels

log = logging.getLogger("clovis.tri")

DROP, HOLD, MODEL, NOTICE = "drop", "hold", "model", "notice"
LINE_EVERY_S = 600.0


@dataclass(frozen=True)
class Flags:
    blocked: bool = False
    group: bool = False
    sensitive: str = ""          # "" | "code_2fa" | "sensible"
    duplicate: bool = False
    generic_title: bool = False
    mail_unknown: bool = False   # Gmail : expéditeur hors carnet et aucun compte Google relié
    saver: bool = False          # économiseur de batterie d'Android actif


@dataclass(frozen=True)
class Verdict:
    action: str                  # DROP | HOLD | MODEL | NOTICE
    reason: str = ""             # une raison du contrat (§0) ou ""


def decide(level: str, flags: Flags, messaging: bool) -> Verdict:
    if level == notif_levels.IGNORE:
        return Verdict(DROP, "niveau_ignore")
    if flags.blocked:
        return Verdict(DROP, "bloquee")
    if flags.group:
        return Verdict(DROP, "groupe")
    if flags.sensitive:
        return Verdict(DROP, flags.sensitive)
    if flags.duplicate:
        return Verdict(DROP, "doublon")
    if flags.generic_title:
        return Verdict(DROP, "titre_generique")
    if flags.mail_unknown:
        return Verdict(DROP, "hors_carnet")
    if level == notif_levels.SILENT:
        return Verdict(DROP, "niveau_silent")
    if flags.saver and level != notif_levels.IMPORTANT:
        return Verdict(HOLD, "economie")
    return Verdict(MODEL if messaging else NOTICE)


class Tally:
    """Compteurs cumulés depuis le démarrage. La ligne `tri : …` s'écrit au plus une fois par 10 minutes, sur un
    événement (jamais par une minuterie)."""

    def __init__(self, clock: Callable[[], float] = time.monotonic) -> None:
        self._clock = clock
        self._lock = threading.Lock()
        self.received = self.skipped = self.model = 0
        self._last_line = clock()

    def count(self, verdict: Verdict, replay: bool = False) -> None:
        with self._lock:
            if not replay:
                self.received += 1
            if verdict.action in (DROP, NOTICE):
                self.skipped += 1
        if verdict.action == DROP:
            log.info("tri : écartée (%s)", verdict.reason)
        self._maybe_line()

    def note_model(self) -> None:
        """Un dossier vient d'être créé pour le modèle (poussée ou sondage)."""
        with self._lock:
            self.model += 1

    def _maybe_line(self) -> None:
        with self._lock:
            now = self._clock()
            if now - self._last_line < LINE_EVERY_S:
                return
            self._last_line = now
            received, skipped, model = self.received, self.skipped, self.model
        log.info("tri : %d reçues, %d écartées sans modèle, %d au modèle (depuis le démarrage)", received, skipped, model)

    def snapshot(self) -> tuple[int, int, int]:
        with self._lock:
            return self.received, self.skipped, self.model
