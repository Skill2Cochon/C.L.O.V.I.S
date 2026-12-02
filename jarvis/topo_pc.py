"""Relève du PC (Drive « Jarvis-topo ») du bureau topo : classe mixte de `TopoDesk`. Bibliothèque standard seule.

Mêmes méthodes qu'avant leur sortie de `topo.py`. Les constantes restent dans `topo` et sont relues à l'appel
(`_t`), pour que les réglages posés sur ce module agissent encore.
"""

from __future__ import annotations

import hashlib
import logging
import os
from pathlib import Path

from . import google_drive, topo_rules
from .google_auth import GoogleError
from .topo_rules import Card

log = logging.getLogger("jarvis.topo")


class _LazyTopo:
    """Lit un nom du module `topo` au moment de l'appel (import tardif : `topo` importe ce module)."""

    def __getattr__(self, name: str) -> object:
        from . import topo
        return getattr(topo, name)


_t = _LazyTopo()


class PcFetch:
    """Relève du PC : dossier, fiche, MP3, refus, réception."""

    def _forget_drive_scope(self) -> None:
        """Google refuse la portée Drive (accès retiré chez Google) : on l'oublie, le topo devient inactif (drive_scope)
        et les réglages proposent de nouveau le bouton. Gmail, Agenda et Tâches ne sont pas touchés."""
        drop = getattr(self._hub, "drop_scope", None)
        if callable(drop):
            try:
                drop("drive")
            except Exception as error:  # noqa: BLE001
                log.warning("topo : portée Drive non retirée (%s)", type(error).__name__)

    def _folder(self, auth: object, date: str) -> "str | None":
        with self._lock:
            known, searched = self._state["folder_id"], self._state["folder_day"] == date
            miss = self._folder_miss
            wait = _t.DEMAND_RETRY_S if self._cause == "demande" else _t.FOLDER_RETRY_S
        if known:
            return known
        if searched and miss is not None and self._mono() - miss < wait:
            return None   # pas de recherche en boucle : toutes les 10 minutes au plus (une minute pour une demande)
        found = self._drive.find_folder(auth)
        with self._lock:
            self._state["folder_day"] = date
            self._folder_miss = None if found else self._mono()
            if found:
                self._state["folder_id"] = found
            self._save()
        return found

    def _fetch_once(self) -> str:
        auth = self._hub.auth
        date = self._now_local().date().isoformat()
        with self._lock:
            day = self._day(date)
            if day is not None and day["source"] == "auto" and Card.from_dict(day["card"]) is not None:
                return "auto"   # 19.6 : la fiche du jour est celle du topo autonome, jamais remplacée
        auto = self.auto
        if auto is not None:
            if auto.holding(self._cause):
                return "auto_en_cours"   # fabrication en cours : une relève du minuteur ou de l'écran n'appelle pas le PC
            if not self._hub.has_scope("drive") and self._auto_on(self._config()):
                return "absent"   # pas d'accès Drive du PC : aucun appel
        folder = self._folder(auth, date)
        if not folder:
            return "absent"
        try:
            entries = self._drive.list_day(auth, folder, date)
        except GoogleError as error:
            if error.code == "http_404":   # dossier disparu : on le cherchera de nouveau demain
                with self._lock:
                    self._state["folder_id"] = self._state["folder_day"] = ""
                    self._save()
            raise
        if entries.get("json") is None or entries.get("mp3") is None:
            return "absent"   # fiche sans MP3, ou MP3 sans fiche : rien à faire tant que la fiche n'est pas la dernière écrite
        sink = _t._BytesSink()
        try:
            self._drive.download(auth, entries["json"]["id"], google_drive.JSON_MAX, sink, self._stream)
        except GoogleError as error:
            if error.code == "trop_gros":
                return self._refuse(date, "champs", "gros:" + str(entries["json"].get("id", "")))
            raise
        raw = bytes(sink.data)
        card = topo_rules.parse_card(raw, date)
        if isinstance(card, str):
            return self._refuse(date, card, hashlib.sha256(raw).hexdigest())
        with self._lock:
            day = self._day(date)
            if day and Card.from_dict(day["card"]) and Card.from_dict(day["card"]).sha256 == card.sha256 \
                    and self._received(day):
                return "deja"
        reason = topo_rules.check_entry(card, entries["mp3"])
        if reason:
            mp3 = entries["mp3"] if isinstance(entries["mp3"], dict) else {}
            return self._refuse(date, reason, "%s:%s:%s" % (card.sha256, reason, mp3.get("size")))
        return self._receive(auth, entries["mp3"], card)

    def _refuse(self, date: str, reason: str, fingerprint: str = "") -> str:
        """Un refus compte une fois par fiche (même empreinte = même refus) : la même fiche relue toutes les 5 minutes ne
        fait plus perdre la journée ; un nouveau dépôt, lui, recompte."""
        with self._lock:
            key = (date, fingerprint)
            counted = bool(fingerprint) and key in self._refused
            if not counted:
                day = self._day(date, create=True)
                day["refusals"] += 1
                if fingerprint:
                    self._refused.add(key)
                self._save()
        log.warning("topo : refusé %s (%s)%s", date, reason, " déjà compté" if counted else "")
        return "refuse"

    def _receive(self, auth: object, entry: dict, card: Card) -> str:
        tmp = self.dir / _t.TMP_DIR / f"topo-{card.date}.part"
        handle = os.fdopen(os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | _t.BINARY, 0o600), "wb")
        sink, started = _t._HashSink(handle), self._mono()
        try:
            try:
                self._drive.download(auth, entry["id"], google_drive.MP3_MAX, sink, self._stream)
            finally:
                handle.close()
        except GoogleError as error:
            self._unlink(tmp)
            if error.code == "trop_gros":
                return self._refuse(card.date, "taille")
            raise
        if sink.count != card.octets:
            self._unlink(tmp)
            return self._refuse(card.date, "taille", card.sha256 + ":taille:" + str(sink.count))
        if sink.digest.hexdigest() != card.sha256:
            self._unlink(tmp)
            return self._refuse(card.date, "empreinte", card.sha256 + ":empreinte")
        with self._lock:
            day = self._day(card.date)
            if day is not None and day["source"] == "auto" and Card.from_dict(day["card"]) is not None:
                self._unlink(tmp)   # 19.6 (3) : le topo autonome est arrivé pendant le téléchargement
                return "auto"
            os.replace(tmp, self._file(card.date))
            day = self._day(card.date, create=True)
            cause = self._cause
            seen = self._unlock_seen
            if seen is not None and self._mono() - seen <= topo_rules.UNLOCK_WINDOW_S:
                cause, self._unlock_at = "ecran", seen   # déverrouillage vu pendant cette relève : les 90 s partent de lui
            day.update(card=card.to_dict(), received_at=int(self._clock()), taken=False, position_s=0, playing=False,
                       paused=False, finished=False, received_cause=cause, source="pc")
            self._purge()
            self._touch()
            self._bonjour_arrival(card)
        log.info("topo : reçu %s, %d octets, %.1f s, empreinte ok", card.date, card.octets, self._mono() - started)
        return "nouveau"

    @staticmethod
    def _unlink(path: Path) -> None:
        try:
            path.unlink()
        except OSError:
            pass
