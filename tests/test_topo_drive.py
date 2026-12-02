"""19.5 : rangement des topos dans le Drive (`topo_drive`). Aucun réseau : faux Drive en mémoire."""
from __future__ import annotations

import json
import re
import urllib.parse
from datetime import date
from pathlib import Path

import pytest

from clovis import topo_drive
from clovis.google_auth import GoogleError

DAY = date(2026, 12, 2)
CARD = {"date": "2026-12-02", "fabriqué_à": "2026-12-02T05:20:00", "sha256": "a" * 64, "octets": 5, "durée_s": 780,
        "texte": "ne doit pas partir"}
AUDIO = b"ID3\x04\x00audio-du-jour"


class FakeDrive:
    """Faux Drive : dossiers et fichiers en mémoire ; refuse tout autre verbe que GET et POST."""

    def __init__(self):
        self.items: dict[str, dict] = {}
        self.calls: list[tuple[str, str]] = []
        self.uploads: list[tuple[str, str, str, bytes]] = []
        self.next = 0
        self.fail: dict[str, object] = {}     # clé "GET:list", "POST:create", "upload" -> GoogleError ou (statut) ...
        self.forget: set[str] = set()

    def _new(self, name, mime, parent, data=b""):
        self.next += 1
        ident = f"id{self.next:06d}"
        self.items[ident] = {"id": ident, "name": name, "mimeType": mime, "parent": parent, "trashed": False,
                             "data": data}
        return ident

    def api(self, auth, method, url, payload=None, allow=()):
        assert method in ("GET", "POST"), method
        assert "trashed=true" not in url.replace(" ", "").lower() and "trashed" not in json.dumps(payload or {})
        self.calls.append((method, url))
        parts = urllib.parse.urlsplit(url)
        query = dict(urllib.parse.parse_qsl(parts.query))
        if method == "POST":
            assert parts.path == "/drive/v3/files"
            if "POST" in self.fail:
                raise self.fail["POST"]
            assert payload["mimeType"] == topo_drive.FOLDER_MIME
            return 200, {"id": self._new(payload["name"], payload["mimeType"], payload["parents"][0])}
        match = re.fullmatch(r"/drive/v3/files/(\w+)", parts.path)
        if match:
            item = self.items.get(match.group(1))
            if item is None or item["id"] in self.forget:
                return 404, {}
            return 200, {"id": item["id"], "trashed": item["trashed"], "mimeType": item["mimeType"]}
        assert parts.path == "/drive/v3/files"
        if "GET" in self.fail:
            raise self.fail["GET"]
        q = query["q"]
        name = re.search(r"name = '((?:[^'\\]|\\.)*)'", q).group(1).replace("\\'", "'").replace("\\\\", "\\")
        parent = re.search(r"and '([^']+)' in parents", q).group(1)
        assert "trashed = false" in q
        want_folder = "mimeType = " in q
        found = [{"id": i["id"], "name": i["name"], "size": str(len(i["data"]))} for i in self.items.values()
                 if i["name"] == name and i["parent"] == parent and not i["trashed"]
                 and (i["mimeType"] == topo_drive.FOLDER_MIME) == want_folder]
        return 200, {"files": found}

    def upload(self, auth, name, parent, mime, data, fetch=None):
        if "upload" in self.fail:
            error = self.fail["upload"]
            if getattr(error, "landed", False):
                self._new(name, mime, parent, data)
            raise error
        ident = self._new(name, mime, parent, data)
        self.uploads.append((name, parent, mime, data))
        return {"id": ident, "name": name, "size": str(len(data))}

    def shelf(self):
        return topo_drive.DriveShelf(object(), upload=self.upload, api=self.api)

    def folders_named(self, name):
        return [i for i in self.items.values() if i["name"] == name and i["mimeType"] == topo_drive.FOLDER_MIME]


@pytest.fixture
def audio(tmp_path):
    path = tmp_path / "topo.mp3"
    path.write_bytes(AUDIO)
    return path


def test_chemin_complet_et_fiche(audio):
    drive = FakeDrive()
    result, folders = drive.shelf().store(DAY, audio, "mp3", CARD, {})
    assert result == {"code": "ok", "octets": len(AUDIO)}
    root, topos, month = (drive.items[folders[k]] for k in ("root", "topos", "2026-12"))
    assert (root["name"], root["parent"]) == (topo_drive.DRIVE_ROOT_NAME, "root") and topo_drive.DRIVE_ROOT_NAME == "Clovis"
    assert (topos["name"], topos["parent"]) == ("Topos", root["id"])
    assert (month["name"], month["parent"]) == ("2026-12", topos["id"])
    (n1, p1, m1, d1), (n2, p2, m2, d2) = drive.uploads
    assert (n1, m1, d1, p1) == ("topo-2026-12-02.mp3", "audio/mpeg", AUDIO, month["id"])
    assert (n2, m2, p2) == ("topo-2026-12-02.json", "application/json", month["id"])
    fiche = json.loads(d2.decode("utf-8"))
    assert fiche == {"date": "2026-12-02", "fabriqué_à": "2026-12-02T05:20:00", "sha256": "a" * 64, "octets": 5,
                     "durée_s": 780, "moteur": "gemini", "voix": 2, "schema": 1}


def test_wav_prend_l_extension_wav(audio):
    drive = FakeDrive()
    drive.shelf().store(DAY, audio, "wav", CARD, {})
    assert drive.uploads[0][0] == "topo-2026-12-02.wav" and drive.uploads[0][2] == "audio/wav"


def test_deuxieme_passage_ne_cree_rien_et_ne_renvoie_pas(audio):
    drive = FakeDrive()
    _, folders = drive.shelf().store(DAY, audio, "mp3", CARD, {})
    count = len(drive.items)
    result, again = drive.shelf().store(DAY, audio, "mp3", CARD, folders)
    assert result["code"] == "ok" and again == folders and len(drive.items) == count and len(drive.uploads) == 2
    # sans mémoire des identifiants : tout est retrouvé par recherche, aucun doublon
    _, found = drive.shelf().store(DAY, audio, "mp3", CARD, {})
    assert found == folders and len(drive.items) == count


def test_dossier_gardé_corbeille_ou_404_est_recherche_de_nouveau(audio):
    drive = FakeDrive()
    _, folders = drive.shelf().store(DAY, audio, "mp3", CARD, {})
    drive.forget.add(folders["2026-12"])          # 404 sur le dossier du mois : oublié puis recherché
    _, again = drive.shelf().store(DAY, audio, "mp3", CARD, folders)
    assert again["2026-12"] == folders["2026-12"]
    drive.items[folders["topos"]]["trashed"] = True   # à la corbeille : un autre est créé, l'ancien n'est pas touché
    _, third = drive.shelf().store(DAY, audio, "mp3", CARD, folders)
    assert third["topos"] != folders["topos"] and drive.items[folders["topos"]]["trashed"] is True


def test_identifiant_garde_invalide_ou_ancien_mois_est_ecarte(audio):
    drive = FakeDrive()
    _, folders = drive.shelf().store(DAY, audio, "mp3", CARD, {"root": "../x", "2026-11": "idvieux1"})
    assert set(folders) == {"root", "topos", "2026-12"} and folders["root"] != "../x"


def test_nom_avec_apostrophe_protege_dans_la_requete():
    assert topo_drive._q("l'été\\") == "l\\'été\\\\"


def test_taille_differente_est_envoyee_sans_rien_supprimer(audio):
    drive = FakeDrive()
    _, folders = drive.shelf().store(DAY, audio, "mp3", CARD, {})
    audio.write_bytes(AUDIO + b"plus")
    drive.shelf().store(DAY, audio, "mp3", CARD, folders)
    mp3s = [i for i in drive.items.values() if i["name"].endswith(".mp3")]
    assert len(mp3s) == 2 and all(not i["trashed"] for i in mp3s)


@pytest.mark.parametrize("code", ["network", "http_503", "http_500"])
def test_envoi_coupe_mais_arrive_n_est_pas_rejoue(audio, code):
    drive = FakeDrive()
    error = GoogleError(code)
    error.landed = True
    drive.fail["upload"] = error
    result, _ = drive.shelf().store(DAY, audio, "mp3", CARD, {})
    assert result["code"] == "ok"
    names = [i["name"] for i in drive.items.values() if i["mimeType"] != topo_drive.FOLDER_MIME]
    assert names.count("topo-2026-12-02.mp3") == 1


def test_envoi_coupe_pas_arrive_leve_l_erreur_avec_les_dossiers(audio):
    drive = FakeDrive()
    drive.fail["upload"] = GoogleError("network")
    with pytest.raises(GoogleError) as error:
        drive.shelf().store(DAY, audio, "mp3", CARD, {})
    assert error.value.code == "network" and set(error.value.folders) == {"root", "topos", "2026-12"}


@pytest.mark.parametrize("raised,code", [(GoogleError("portee"), "drive_scope"), (GoogleError("quota"), "quota"),
                                         (GoogleError("drive_scope"), "drive_scope")])
def test_erreurs_de_google_gardent_leur_code(audio, raised, code):
    drive = FakeDrive()
    drive.fail["GET"] = raised
    with pytest.raises(GoogleError) as error:
        drive.shelf().store(DAY, audio, "mp3", CARD, {})
    assert error.value.code == code and drive.uploads == []


def test_echec_de_creation_de_dossier():
    drive = FakeDrive()
    drive.fail["POST"] = GoogleError("http_500")
    with pytest.raises(GoogleError) as error:
        drive.shelf().store(DAY, Path(__file__), "mp3", CARD, {})
    assert error.value.code == "http_500"


def test_aucune_exception_hors_google_error(tmp_path, audio):
    drive = FakeDrive()
    with pytest.raises(GoogleError) as error:
        drive.shelf().store(DAY, tmp_path / "absent.mp3", "mp3", CARD, {})
    assert error.value.code == "interne"
    with pytest.raises(GoogleError) as error:
        drive.shelf().store(DAY, audio, "ogg", CARD, {})
    assert error.value.code == "format"

    def boom(*args, **kwargs):
        raise ValueError("secret-token-xyz")

    with pytest.raises(GoogleError) as error:
        topo_drive.DriveShelf(object(), upload=drive.upload, api=boom).store(DAY, audio, "mp3", CARD, {})
    assert error.value.code == "interne" and "xyz" not in repr(error.value)
    empty = tmp_path / "vide.mp3"
    empty.write_bytes(b"")
    with pytest.raises(GoogleError) as error:
        drive.shelf().store(DAY, empty, "mp3", CARD, {})
    assert error.value.code == "taille"


def test_403_de_portee_sur_get_devient_drive_scope(audio):
    drive = FakeDrive()
    original = drive.api

    def refuse(auth, method, url, payload=None, allow=()):
        assert 403 in allow
        return 403, {"error": {"errors": [{"reason": "insufficientPermissions"}]}}

    with pytest.raises(GoogleError) as error:
        topo_drive.DriveShelf(object(), upload=drive.upload, api=refuse).store(DAY, audio, "mp3", CARD, {})
    assert error.value.code == "drive_scope" and original


def test_source_sans_verbe_interdit():
    source = Path(topo_drive.__file__).read_text(encoding="utf-8")
    for banned in ("PATCH", "DELETE", "PUT", "trashed=true", "trashed = true", "emptyTrash", "files/trash"):
        assert banned not in source, banned
    assert source.count("trashed") == source.count("trashed = false") + source.count("id,trashed,mimeType") + source.count('"trashed")')
    assert set(re.findall(r'self\._call\("([A-Z]+)"', source)) == {"GET", "POST"}


def test_le_journal_ne_garde_que_codes_et_nombres(audio, caplog):
    drive = FakeDrive()
    with caplog.at_level("INFO"):
        drive.shelf().store(DAY, audio, "mp3", CARD, {})
    text = "\n".join(r.getMessage() for r in caplog.records)
    assert "ne doit pas partir" not in text and "id0000" not in text and "topo auto : drive (ok, octets" in text
