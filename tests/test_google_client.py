"""1.49 : connexion Google « en un bouton » par un identifiant client intégré (`clovis/google_client.py`).

Cas : intégré absent (comportement 1.48 exact), intégré présent (la connexion démarre sans rien coller), identifiant
collé prioritaire, intégré invalide ignoré ; la valeur n'est jamais rendue par une route ni écrite dans un journal.
Aucun réseau : `begin` n'appelle pas Google (il ouvre seulement l'écouteur 127.0.0.1)."""
from __future__ import annotations

import json
import logging
import urllib.parse

import pytest

from clovis import google_client, google_wiring, server
from tests import notif_harness as nh

BUILTIN_ID = "987654321098-builtinclient0001.apps.googleusercontent.com"
BUILTIN_SECRET = "GOCSPX-builtin-valeur-01"
PASTED_ID = "123456789012-abcdefgh12345678.apps.googleusercontent.com"
PASTED_SECRET = "GOCSPX-colle-par-l-utilisateur"


@pytest.fixture
def h(monkeypatch, tmp_path):
    harness = nh.start(monkeypatch, tmp_path)
    yield harness
    harness.close()


def _builtin(monkeypatch, client_id=BUILTIN_ID, secret=BUILTIN_SECRET):
    monkeypatch.setattr(google_client, "CLIENT_ID", client_id)
    monkeypatch.setattr(google_client, "CLIENT_SECRET", secret)


def _client_of(auth_url: str) -> str:
    return dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(auth_url).query))["client_id"]


# ------------------------------------------------------------------ module

def test_no_client_is_shipped():
    # Dépôt public : chacun crée son client Google ; ni identifiant ni secret n'est livré.
    assert google_client.CLIENT_SECRET == ""
    assert google_client.CLIENT_ID == "" and google_client.builtin_client() is None


def test_a_valid_builtin_is_returned_and_an_invalid_one_is_ignored_without_logging_it(monkeypatch, caplog):
    _builtin(monkeypatch)
    assert google_client.builtin_client() == (BUILTIN_ID, BUILTIN_SECRET)
    caplog.set_level(logging.DEBUG)
    for bad_id, bad_secret in (("pas-un-id", ""), (BUILTIN_ID, "avec espace"), (BUILTIN_ID, "x" * 101), (5, "")):
        _builtin(monkeypatch, bad_id, bad_secret)
        assert google_client.builtin_client() is None
    assert "client intégré invalide" in caplog.text and "pas-un-id" not in caplog.text and "avec espace" not in caplog.text


def test_a_builtin_without_secret_is_accepted():
    # le secret est facultatif pour un client « Desktop » d'après la doc Google : un intégré sans secret reste valable
    assert google_client.valid(BUILTIN_ID, "") is True


# ------------------------------------------------------------------ absent : la 1.48 exactement

def test_absent_the_status_says_builtin_false_and_an_empty_connect_is_refused(h):
    status, body = h.call("/api/google/status")
    assert status == 200 and body["builtin"] is False and body["connected"] is False
    assert h.call("/api/google/connect", {}) == (400, {"error": "client_id invalide"})
    assert h.call("/api/google/connect", {"client_id": "", "client_secret": ""}) == (400, {"error": "client_id invalide"})


def test_absent_a_pasted_client_still_starts_the_connection(h):
    status, body = h.call("/api/google/connect", {"client_id": PASTED_ID, "client_secret": PASTED_SECRET})
    assert status == 200 and _client_of(body["auth_url"]) == PASTED_ID


def test_the_offline_status_also_carries_builtin_false():
    assert google_wiring.GoogleHub.offline_status()["builtin"] is False


# ------------------------------------------------------------------ présent

def test_present_the_status_says_builtin_true_and_never_the_value(h, monkeypatch):
    _builtin(monkeypatch)
    status, body = h.call("/api/google/status")
    text = json.dumps(body)
    assert status == 200 and body["builtin"] is True
    assert BUILTIN_ID not in text and BUILTIN_SECRET not in text


def test_present_an_empty_connect_uses_the_builtin_client(h, monkeypatch):
    _builtin(monkeypatch)
    status, body = h.call("/api/google/connect", {})
    assert status == 200 and body["expires_s"] == 600
    assert _client_of(body["auth_url"]) == BUILTIN_ID                     # l'adresse de Google porte l'identifiant (public)
    assert BUILTIN_SECRET not in json.dumps(body)                         # le secret, lui, ne sort jamais
    assert h.call("/api/google/status")[1]["pending"] is True


def test_present_a_pasted_client_wins_over_the_builtin(h, monkeypatch):
    _builtin(monkeypatch)
    status, body = h.call("/api/google/connect", {"client_id": PASTED_ID, "client_secret": PASTED_SECRET})
    assert status == 200 and _client_of(body["auth_url"]) == PASTED_ID


def test_present_a_bad_pasted_client_is_refused_and_never_replaced_by_the_builtin(h, monkeypatch):
    _builtin(monkeypatch)
    assert h.call("/api/google/connect", {"client_id": "pas-un-id", "client_secret": ""}) == (
        400, {"error": "client_id invalide"})
    assert h.call("/api/google/connect", {"client_secret": "s"}) == (400, {"error": "client_id invalide"})
    assert h.call("/api/google/status")[1]["pending"] is False


def test_present_but_invalid_builtin_behaves_as_absent(h, monkeypatch):
    _builtin(monkeypatch, "pas-un-id", "")
    assert h.call("/api/google/status")[1]["builtin"] is False
    assert h.call("/api/google/connect", {}) == (400, {"error": "client_id invalide"})


def test_present_a_connected_account_is_still_a_409(h, monkeypatch):
    _builtin(monkeypatch)
    server.ClovisHandler.google.auth.connected = lambda: True
    assert h.call("/api/google/connect", {}) == (409, {"error": "deja"})


def test_without_the_module_the_builtin_is_absent(h, monkeypatch):
    _builtin(monkeypatch)
    server.ClovisHandler.google._client_mod = None
    assert h.call("/api/google/status")[1]["builtin"] is False
    assert h.call("/api/google/connect", {})[0] == 400


# ------------------------------------------------------------------ journal

def test_the_builtin_value_is_never_logged(h, monkeypatch, caplog):
    _builtin(monkeypatch)
    caplog.set_level(logging.DEBUG)
    h.call("/api/google/status")
    h.call("/api/google/connect", {})
    h.call("/api/google/disconnect", {})
    h.call("/api/google/connect", {"client_id": PASTED_ID, "client_secret": PASTED_SECRET})
    text = caplog.text
    for value in (BUILTIN_ID, BUILTIN_SECRET, PASTED_ID, PASTED_SECRET, "987654321098", "builtinclient0001"):
        assert value not in text, value
    assert "google : connexion avec le client intégré" in text
    assert "google : connexion avec un client collé" in text


def test_present_an_empty_connect_never_writes_the_builtin_secret_to_the_file(h, monkeypatch):
    _builtin(monkeypatch)
    assert h.call("/api/google/connect", {})[0] == 200
    text = server.ClovisHandler.google.auth.path.read_text(encoding="utf-8")
    assert BUILTIN_SECRET not in text and json.loads(text)["client_source"] == "builtin"
