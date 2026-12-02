"""19.5 : rangement des topos de Jarvis dans le Drive de l'utilisateur. Bibliothèque standard seule.

Chemin : `Jarvis / Topos / AAAA-MM / topo-AAAA-MM-JJ.mp3|wav` puis `topo-AAAA-MM-JJ.json` (la fiche). Droit `drive.file` :
Jarvis ne voit que ses propres fichiers. Verbes GET et POST seulement : jamais de suppression, de renommage, de
déplacement ni de corbeille (un test lit la source). Idempotent : chaque dossier et chaque fichier est cherché avant
d'être créé, donc un envoi coupé puis refait ne crée pas de doublon. Journal : codes et nombres seulement.
"""
from __future__ import annotations

import json
import logging
import re
import urllib.parse
from datetime import date
from pathlib import Path

from . import google_auth, google_upload
from .google_auth import GoogleError
from .google_drive import _q

log = logging.getLogger("jarvis.topo")

DRIVE_ROOT_NAME = "Jarvis"   # provisoire : le nom public du produit n'est pas arrêté (au changement : nouveau dossier)
TOPOS_NAME = "Topos"
FILES_URL = "https://www.googleapis.com/drive/v3/files"
FOLDER_MIME = "application/vnd.google-apps.folder"
MIMES = {"mp3": "audio/mpeg", "wav": "audio/wav"}
CARD_FIELDS = ("date", "fabriqué_à", "sha256", "octets", "durée_s")   # les 5 champs de la carte
ID_RE = re.compile(r"[A-Za-z0-9_-]{5,128}")
AUDIO_MAX = google_upload.SIZE_MAX


def _scope_or(error: GoogleError) -> GoogleError:
    return GoogleError("drive_scope") if error.code == "portee" else error


class DriveShelf:
    """Range un topo dans `Jarvis/Topos/AAAA-MM`. `upload` et `api` sont injectables (tests sans réseau)."""

    def __init__(self, auth: object, upload=google_upload.upload, api=google_auth.api_json) -> None:
        self.auth, self._upload, self._api = auth, upload, api

    # ------------------------------------------------------------------ appels
    def _call(self, method: str, url: str, payload: dict | None = None, allow: tuple[int, ...] = ()) -> tuple[int, dict]:
        """Un appel JSON (GET ou POST). Un 403 de portée devient `drive_scope`. Rend (statut, objet)."""
        try:
            status, body = self._api(self.auth, method, url, payload, allow=(403, *allow))
        except GoogleError as error:
            raise _scope_or(error) from None
        except Exception:  # noqa: BLE001
            raise GoogleError("interne") from None
        if status == 403:
            raise _scope_or(GoogleError(google_auth._error_code(403, json.dumps(body, ensure_ascii=False).encode("utf-8"))))
        return status, body if isinstance(body, dict) else {}

    def _list(self, query: str) -> list[dict]:
        params = {"q": query, "fields": "files(id,name,size)", "pageSize": "10", "spaces": "drive",
                  "orderBy": "createdTime"}
        url = FILES_URL + "?" + urllib.parse.urlencode(params, quote_via=urllib.parse.quote)
        files = self._call("GET", url)[1].get("files")
        return [item for item in files if isinstance(item, dict)] if isinstance(files, list) else []

    # ------------------------------------------------------------------ dossiers
    def _kept_alive(self, folder_id: str) -> bool:
        """Le dossier gardé existe encore et n'est pas à la corbeille. Un 404 = oublié."""
        if not ID_RE.fullmatch(folder_id):
            return False
        url = f"{FILES_URL}/{folder_id}?fields=id,trashed,mimeType"
        status, body = self._call("GET", url, allow=(404,))
        return status != 404 and body.get("trashed") is False and body.get("mimeType") == FOLDER_MIME

    def _folder(self, kept: object, name: str, parent: str) -> str:
        """Identifiant du dossier : gardé revérifié, sinon cherché (nom + parent + genre), sinon créé."""
        if isinstance(kept, str) and kept and self._kept_alive(kept):
            return kept
        query = (f"name = '{_q(name)}' and '{_q(parent)}' in parents and mimeType = '{FOLDER_MIME}' "
                 "and trashed = false")
        for item in self._list(query):
            if isinstance(item.get("id"), str) and ID_RE.fullmatch(item["id"]):
                return item["id"]
        _, body = self._call("POST", FILES_URL + "?fields=id",
                             {"name": name, "mimeType": FOLDER_MIME, "parents": [parent]})
        found = body.get("id")
        if not isinstance(found, str) or not ID_RE.fullmatch(found):
            raise GoogleError("interne")
        return found

    # ------------------------------------------------------------------ fichiers
    def _same_size(self, month_id: str, name: str, size: int) -> bool:
        query = f"name = '{_q(name)}' and '{_q(month_id)}' in parents and trashed = false"
        return any(str(item.get("size", "")) == str(size) for item in self._list(query))

    def _put(self, month_id: str, name: str, mime: str, data: bytes) -> int:
        """Envoie `data` sauf s'il est déjà là, même taille. Après une coupure ou un 5xx : rien n'est rejoué, on
        cherche si le fichier est arrivé. Rend le nombre d'octets envoyés (0 s'il était déjà là)."""
        if self._same_size(month_id, name, len(data)):
            return 0
        try:
            self._upload(self.auth, name, month_id, mime, data)
        except GoogleError as error:
            if error.code == "network" or re.fullmatch(r"http_5\d\d", error.code):
                if self._same_size(month_id, name, len(data)):
                    return len(data)
            raise _scope_or(error) from None
        except Exception:  # noqa: BLE001
            raise GoogleError("interne") from None
        return len(data)

    @staticmethod
    def _card_bytes(card: dict) -> bytes:
        fiche = {key: card[key] for key in CARD_FIELDS if isinstance(card, dict) and key in card
                 and isinstance(card[key], (str, int, float, bool))}
        fiche.update({"moteur": "gemini", "voix": 2, "schema": 1})
        return json.dumps(fiche, ensure_ascii=False, sort_keys=True).encode("utf-8")

    # ------------------------------------------------------------------ entrée
    def store(self, day: date, audio_path: Path, kind: str, card: dict, folders: dict) -> tuple[dict, dict]:
        """Range l'audio puis la fiche. Rend ({"code": "ok", "octets": n}, dossiers connus mis à jour). Lève GoogleError
        seulement (`drive_scope`, `quota`, `network`, `taille`, `format`, `interne`, `http_<n>`) ; le dictionnaire des
        dossiers déjà trouvés est alors joint à l'erreur (`error.folders`)."""
        known = dict(folders) if isinstance(folders, dict) else {}
        month = f"{day.year:04d}-{day.month:02d}"
        known = {key: value for key, value in known.items() if key in ("root", "topos", month)}   # pas de mois anciens
        try:
            return self._store(day, audio_path, kind, card, known)
        except GoogleError as error:
            error.folders = known
            log.warning("topo auto : drive (ko, %s)", error.code)
            raise
        except Exception:  # noqa: BLE001
            failure = GoogleError("interne")
            failure.folders = known
            log.warning("topo auto : drive (ko, interne)")
            raise failure from None

    def _store(self, day: date, audio_path: Path, kind: str, card: dict, known: dict) -> tuple[dict, dict]:
        if kind not in MIMES:
            raise GoogleError("format")
        try:
            data = Path(audio_path).read_bytes()
        except OSError:
            raise GoogleError("interne") from None
        if not data or len(data) > AUDIO_MAX:
            raise GoogleError("taille")
        month = f"{day.year:04d}-{day.month:02d}"
        stem = f"topo-{day.isoformat()}"
        known["root"] = self._folder(known.get("root"), DRIVE_ROOT_NAME, "root")
        known["topos"] = self._folder(known.get("topos"), TOPOS_NAME, known["root"])
        known[month] = self._folder(known.get(month), month, known["topos"])
        sent = self._put(known[month], f"{stem}.{kind}", MIMES[kind], data)
        self._put(known[month], f"{stem}.json", "application/json", self._card_bytes(card))
        log.info("topo auto : drive (ok, octets %d)", sent)
        return {"code": "ok", "octets": len(data)}, known
