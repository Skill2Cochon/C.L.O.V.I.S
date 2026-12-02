"""19.5 : envoi multipart vers le Drive (`google_upload`). Aucun réseau : transport simulé."""
from __future__ import annotations

import json
import re

import pytest

from clovis import google_upload
from clovis.google_auth import GoogleError


class FakeAuth:
    def __init__(self):
        self.refreshed = 0
        self.fetch_calls = []

    def access_token(self) -> str:
        return "tok-1"

    def force_refresh(self) -> str:
        self.refreshed += 1
        return "tok-2"

    def fetch(self, *args):   # ne doit pas servir quand `fetch` est donné
        self.fetch_calls.append(args)
        return 200, b"{}"


def sender(*replies):
    queue, calls = list(replies), []

    def send(method, url, headers, body, timeout):
        calls.append((method, url, headers, body, timeout))
        reply = queue.pop(0)
        if isinstance(reply, Exception):
            raise reply
        status, payload = reply
        return status, json.dumps(payload).encode()

    send.calls = calls
    return send


OK = (200, {"id": "abc12345", "name": "topo.mp3", "size": "3"})


def test_envoi_multipart_complet():
    auth, send = FakeAuth(), sender(OK)
    data = b"ID3\x00\xff\xfb\x90\r\n--x"
    out = google_upload.upload(auth, "topo-2026-12-02.mp3", "dossier1", "audio/mpeg", data, fetch=send)
    assert out == {"id": "abc12345", "name": "topo.mp3", "size": "3"}
    (method, url, headers, body, timeout), = send.calls
    assert method == "POST" and timeout == 120
    assert url == "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name,size"
    assert headers["Authorization"] == "Bearer tok-1" and auth.fetch_calls == []
    mark = re.fullmatch(r"multipart/related; boundary=(\w+)", headers["Content-Type"]).group(1).encode()
    assert mark not in data and body.startswith(b"--" + mark) and body.endswith(b"--" + mark + b"--\r\n")
    head, media = body.split(b"--" + mark + b"\r\n")[1:3]
    meta = json.loads(head.split(b"\r\n\r\n", 1)[1].rsplit(b"\r\n", 1)[0])
    assert meta == {"name": "topo-2026-12-02.mp3", "parents": ["dossier1"]}
    assert b"Content-Type: audio/mpeg\r\n\r\n" + data + b"\r\n" in media


def test_frontiere_change_si_elle_est_dans_les_donnees(monkeypatch):
    seq = iter([bytes(16), bytes([1]) * 16])
    monkeypatch.setattr(google_upload.os, "urandom", lambda n: next(seq))
    pris = b"..clovis" + bytes(16).hex().encode()
    assert google_upload._boundary(pris) == b"clovis" + (bytes([1]) * 16).hex().encode()


def test_401_un_seul_nouveau_jeton():
    auth, send = FakeAuth(), sender((401, {}), OK)
    assert google_upload.upload(auth, "n", "p", "audio/mpeg", b"abc", fetch=send)["id"] == "abc12345"
    assert auth.refreshed == 1 and [c[2]["Authorization"] for c in send.calls] == ["Bearer tok-1", "Bearer tok-2"]
    auth, send = FakeAuth(), sender((401, {}), (401, {}))
    with pytest.raises(GoogleError) as error:
        google_upload.upload(auth, "n", "p", "audio/mpeg", b"abc", fetch=send)
    assert error.value.code == "http_401" and len(send.calls) == 2


@pytest.mark.parametrize("status", [500, 502, 503, 429])
def test_jamais_rejoue_sur_5xx(status):
    send = sender((status, {}), OK)
    with pytest.raises(GoogleError):
        google_upload.upload(FakeAuth(), "n", "p", "audio/mpeg", b"abc", fetch=send)
    assert len(send.calls) == 1


def test_coupure_jamais_rejouee_et_sans_detail():
    send = sender(OSError("secret-token-xyz"), OK)
    with pytest.raises(GoogleError) as error:
        google_upload.upload(FakeAuth(), "n", "p", "audio/mpeg", b"abc", fetch=send)
    assert error.value.code == "network" and "xyz" not in repr(error.value) and len(send.calls) == 1


def test_403_portee_et_quota():
    scope = (403, {"error": {"errors": [{"reason": "insufficientPermissions"}]}})
    with pytest.raises(GoogleError) as error:
        google_upload.upload(FakeAuth(), "n", "p", "audio/mpeg", b"abc", fetch=sender(scope))
    assert error.value.code == "drive_scope"
    quota = (403, {"error": {"errors": [{"reason": "userRateLimitExceeded"}]}})
    with pytest.raises(GoogleError) as error:
        google_upload.upload(FakeAuth(), "n", "p", "audio/mpeg", b"abc", fetch=sender(quota))
    assert error.value.code == "quota"


def test_defaut_fetch_du_compte_et_tailles_refusees():
    auth = FakeAuth()
    google_upload.upload(auth, "n", "p", "audio/mpeg", b"abc")
    assert auth.fetch_calls and auth.fetch_calls[0][0] == "POST"
    for bad in (b"", b"x" * (google_upload.SIZE_MAX + 1), "texte"):
        with pytest.raises(GoogleError) as error:
            google_upload.upload(auth, "n", "p", "audio/mpeg", bad, fetch=sender())
        assert error.value.code == "taille"


def test_reponse_illisible_donne_des_champs_vides():
    def send(method, url, headers, body, timeout):
        return 200, b"pas du json"
    assert google_upload.upload(FakeAuth(), "n", "p", "audio/mpeg", b"abc", fetch=send)["id"] == ""
