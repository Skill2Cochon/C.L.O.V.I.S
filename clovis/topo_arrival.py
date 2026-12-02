"""Arrivée du topo et mise en lecture du bureau topo : classe mixte de `TopoDesk`. Bibliothèque standard seule.

Mêmes méthodes qu'avant leur sortie de `topo.py`. Les constantes restent dans `topo` et sont relues à l'appel.
"""

from __future__ import annotations

import logging
import threading

from . import policy, topo_rules
from .topo_pc import _t
from .topo_rules import Card

log = logging.getLogger("clovis.topo")


class ArrivalMixin:
    """Arrivée d'un topo (bonjour, « mon topo »), lecture différée, commande posée pour l'app."""

    def _bonjour_fetch(self, deferred: bool, check: object, source: str = "bonjour") -> tuple[int, dict]:
        """Relève à la demande ; sauf pendant un tour, le topo qui arrive dans les 90 s est joué (usage unique).
        `source` : « bonjour » ou « topo » (« mon topo » : en plus, l'issue d'une relève sans fichier est dite)."""
        locked = self._is_locked()
        blocked = locked and self._locked_gate(check)[0]
        if not deferred and not blocked:
            self._bonjour_wait = {"until": self._mono() + _t.BONJOUR_WAIT_S, "locked_ok": locked, "source": source}
        status, body = self.fetch("demande")
        if status not in (202, 409):
            self._bonjour_wait = None
        return status, body

    def _bonjour_arrival(self, card: Card) -> None:
        """Appelé sous verrou à chaque topo reçu : joue celui que « bonjour » ou « mon topo » attendait, s'il arrive à temps."""
        wait, self._bonjour_wait = self._bonjour_wait, None
        if wait is None:
            return
        topo = wait.get("source") == "topo"
        # M2 : « mon topo » ne compte pas le temps de SA relève (sa fin lève l'attente, `_finish_wait`) ; « bonjour » garde ses 90 s.
        if self._mono() > wait["until"] and not (topo and self._running):
            if topo:
                self._tell(_t.LATE)   # trop tard pour le lire seul : on dit qu'il est là
            return
        if topo:
            self._topo_arrival(card, wait)
            return
        if policy.setting(self._config(), "routine_bonjour") != "on" or self.inactive_reason():
            log.info("topo : bonjour (abandon)")   # réglage coupé ou topo coupé entre-temps
            return
        if self._agent_busy():
            log.info("topo : bonjour (occupe)")   # un tour ou une carte d'accord ont commencé depuis le « bonjour »
            return
        if topo_rules.admit(card, self._now_local(), self._auto_played()):
            return
        if self._is_locked() and not wait["locked_ok"]:
            log.info("topo : bonjour (verrouille)")
            return
        if self.accept(card.date, card.sha256, "bonjour")[0] == 200:
            log.info("topo : bonjour (arrivee)")
            self._command_set("play", "bonjour", card.date, 0)

    def _topo_arrival(self, card: Card, wait: dict) -> None:
        """« mon topo » attendait : lecture à la demande (même au-delà de midi, comme la voix), mêmes garde-fous que « bonjour »."""
        reason = self.inactive_reason()
        if reason:
            self._tell(_t.INACTIVE if reason == "off" else _t.NO_DRIVE)
            return
        if self._agent_busy():
            # M1 : un tour ou une carte d'accord (celui de l'outil lui-même) tient l'agent : on réessaie à la fin du tour.
            log.info("topo : voix (occupe, nouvel essai)")
            self._topo_pending = wait
            self._schedule_arrival(card, wait, _t.ARRIVAL_TRIES)
            return
        if self._is_locked() and not wait["locked_ok"]:
            log.info("topo : voix (verrouille)")
            self._tell(_t.LOCKED)
            return
        day = self._day(card.date)
        if day is not None:
            self._claim_played(day, card)   # R4 : le déverrouillage ne le rejouera pas seul
        log.info("topo : voix (arrivee)")
        self._command_set("play", "voix", card.date, 0)

    def _schedule_arrival(self, card: Card, wait: dict, tries: int) -> None:
        timer = threading.Timer(_t.ARRIVAL_RETRY_S, self._retry_arrival, args=(card, wait, tries))
        timer.daemon = True
        timer.start()

    def _retry_arrival(self, card: Card, wait: dict, tries: int) -> None:
        """Nouvel essai de la lecture « mon topo » arrivée pendant un tour. Annulé par `cancel_wait` (stop, nouvelle
        conversation) ; à bout d'essais, la phrase `_t.LATE` dit que le topo est là."""
        with self._lock:
            if self._topo_pending is not wait:
                return
            if self._agent_busy():
                if tries > 0:
                    self._schedule_arrival(card, wait, tries - 1)
                    return
                self._topo_pending = None
                log.info("topo : voix (occupe, abandon)")
                self._tell(_t.LATE)
                return
            self._topo_pending = None
            self._topo_arrival(card, wait)

    def cancel_wait(self) -> None:
        """M3 : tout ordre d'arrêt, « nouvelle conversation » ou STOP retire l'attente de « bonjour » / « mon topo » et
        l'essai de lecture en cours : le topo qui arrive ensuite ne démarre pas seul."""
        with self._lock:
            self._bonjour_wait = None
            self._topo_pending = None
            self._deferred_post = None
            self._cancel_start_check()

    def _post_when_free(self, cause: str, date: str, position: int) -> None:
        """1.71 L1-d, sous verrou : la lecture demandée PENDANT un tour attend sa fin (essai toutes les `_t.ARRIVAL_RETRY_S`,
        `_t.ARRIVAL_TRIES` au plus), puis la commande est posée (avec `after_event` si la réponse vient d'être dite). Une
        demande plus récente remplace l'attente ; `cancel_wait` l'annule."""
        post = {"cause": cause, "date": date, "position": int(position)}
        self._deferred_post = post
        log.info("topo : lecture en attente de la fin du tour (cause %s)", cause)
        self._schedule_post(post, 1)

    def _schedule_post(self, post: dict, attempt: int) -> None:
        timer = threading.Timer(_t.ARRIVAL_RETRY_S, self._retry_post, args=(post, attempt))
        timer.daemon = True
        timer.start()

    def _retry_post(self, post: dict, attempt: int) -> None:
        with self._lock:
            if self._deferred_post is not post:
                return
            if self.inactive_reason():   # 1.71 C5 : réglage coupé ou portée retirée pendant l'attente
                self._deferred_post = None
                log.info("topo : lecture différée abandonnée (inactif)")
                return
            if self._agent_busy() and attempt < _t.ARRIVAL_TRIES:
                self._schedule_post(post, attempt + 1)
                return
            self._deferred_post = None
            log.info("topo : lecture posée après le tour (%d essais)", attempt)
            self._command_set("play", post["cause"], post["date"], post["position"])   # à bout d'essais aussi : la garde app reste

    def _command_set(self, action: str, cause: str, date: str, position: int, ttl_s: "float | None" = None) -> None:
        ttl_s = _t.COMMAND_TTL_S if ttl_s is None else ttl_s   # lu dans `topo` à l'appel (les tests y posent leurs valeurs)
        with self._lock:
            self._state["cmd_seq"] += 1
            self._command = {"seq": self._state["cmd_seq"], "action": action, "cause": cause, "date": date,
                             "position_s": int(position), "until": self._mono() + ttl_s}
            after = self._spoken_recently() if action == "play" else 0
            if after:
                self._command["after_event"] = after   # 1.71 L1-c : l'app attend la fin de cette phrase
            if action in _t.STOPPING_ACTIONS:
                self._deferred_post = None   # 1.71 C3 : un arrêt (outil, page, voix) annule la lecture en attente
            self._cancel_start_check()
            if action == "play" and cause in _t.CHECKED_CAUSES and not self._playing_now(date):
                self._arm_start_check(self._state["cmd_seq"], date)   # 1.71 C1 : jamais si le topo joue déjà
            self._touch()
        log.info("topo : commande %s (cause %s)", action, cause)
        if after:
            log.info("topo : commande play après la réponse %d", after)
