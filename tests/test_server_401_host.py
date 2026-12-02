"""Le 401 du serveur porte son hôte (cahier termux2 § 6, relecture 02, constat 1).

L'application distingue ainsi un 401 de son serveur intégré (`host` = `app`) d'un 401 du serveur Termux (`host` = `termux`,
ou rien du tout pour une ancienne version). Le champ ne dépend pas de la clé offerte et ne révèle rien."""
from __future__ import annotations

import json

import pytest

from clovis import runtime
from tests.test_clovis import request, running_server  # noqa: F401  (fixture du serveur de test)


def corps(texte: str) -> dict:
    return json.loads(texte)


@pytest.mark.integration
@pytest.mark.parametrize("hote_serveur, attendu", [("app", "app"), ("termux", "termux"), (None, "termux")])
def test_401_get_porte_l_hote(running_server, monkeypatch, hote_serveur, attendu):
    if hote_serveur is None:
        monkeypatch.delenv(runtime.ENV_HOST, raising=False)
    else:
        monkeypatch.setenv(runtime.ENV_HOST, hote_serveur)
    for cle in (None, "mauvaise"):
        status, texte = request("/api/settings", key=cle)
        assert status == 401
        assert corps(texte)["host"] == attendu
        assert corps(texte)["error"]


@pytest.mark.integration
def test_401_post_porte_l_hote(running_server, monkeypatch):
    monkeypatch.setenv(runtime.ENV_HOST, "app")
    status, texte = request("/api/chat", body={"text": "coucou"})
    assert status == 401 and corps(texte)["host"] == "app"
    status, texte = request("/api/chat", key="mauvaise", body={"text": "coucou"})
    assert status == 401 and corps(texte)["host"] == "app"


@pytest.mark.integration
def test_401_ne_contient_aucune_cle(running_server, monkeypatch):
    monkeypatch.setenv(runtime.ENV_HOST, "app")
    status, texte = request("/api/settings", key="mauvaise")
    assert status == 401 and running_server not in texte and "mauvaise" not in texte
    assert set(corps(texte)) == {"error", "host"}


@pytest.mark.integration
def test_le_200_de_settings_porte_toujours_l_hote(running_server, monkeypatch):
    monkeypatch.setenv(runtime.ENV_HOST, "app")
    status, texte = request("/api/settings", key=running_server)
    assert status == 200 and corps(texte)["host"] == "app"
