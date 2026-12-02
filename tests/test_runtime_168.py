"""1.68 : `jarvis/runtime.py`, seul lecteur de l'environnement (hôte du serveur, dossier de données, autorités TLS)."""
import os
from pathlib import Path

import pytest

from jarvis import attachments, phone_bridge, runtime, server


def test_data_dir_default_is_the_old_constant():
    assert runtime.data_dir(env={}) == Path.home() / ".jarvis"
    if runtime.ENV_DATA_DIR not in os.environ:
        assert server.CONFIG_DIR == Path.home() / ".jarvis"
        assert server.CONFIG_FILE == server.CONFIG_DIR / "config.json"
        assert phone_bridge.CONFIG_DIR == Path.home() / ".jarvis"
        assert attachments.UPLOAD_DIR == Path.home() / ".jarvis" / "uploads"


def test_data_dir_takes_an_absolute_env_value(tmp_path):
    assert runtime.data_dir(env={runtime.ENV_DATA_DIR: str(tmp_path)}) == tmp_path


def test_data_dir_ignores_an_empty_env():
    assert runtime.data_dir(env={runtime.ENV_DATA_DIR: ""}) == Path.home() / ".jarvis"


@pytest.mark.parametrize("value", ["relatif/dossier", "dossier-relatif", "~/x"])
def test_data_dir_refuses_a_relative_env_value_without_echoing_it(value):
    with pytest.raises(ValueError) as caught:
        runtime.data_dir(env={runtime.ENV_DATA_DIR: value})
    assert value not in str(caught.value) and runtime.ENV_DATA_DIR in str(caught.value)


def test_data_dir_refuses_parent_references(tmp_path):
    with pytest.raises(ValueError):
        runtime.data_dir(env={runtime.ENV_DATA_DIR: str(tmp_path / ".." / "x")})
    with pytest.raises(ValueError):
        runtime.data_dir(str(tmp_path / ".." / "x"))


def test_the_env_value_is_read_in_both_modes(tmp_path):
    """Contrat réel (1.68) : variable facultative, lue quel que soit l'hôte ; absente sous Termux = chemin inchangé."""
    for host in ("termux", "app"):
        env = {runtime.ENV_HOST: host, runtime.ENV_DATA_DIR: str(tmp_path)}
        assert runtime.data_dir(env=env) == tmp_path


def test_data_dir_explicit_wins_and_must_be_absolute(tmp_path):
    other = tmp_path / "autre"
    assert runtime.data_dir(other, env={runtime.ENV_DATA_DIR: str(tmp_path)}) == other
    with pytest.raises(ValueError):
        runtime.data_dir("relatif")


def test_data_dir_reads_the_process_environment_by_default(monkeypatch, tmp_path):
    monkeypatch.setenv(runtime.ENV_DATA_DIR, str(tmp_path))
    assert runtime.data_dir() == tmp_path


def test_server_host_only_app_or_termux(monkeypatch):
    assert runtime.HOST_APP == "app" and runtime.HOST_TERMUX == "termux"
    assert runtime.server_host({runtime.ENV_HOST: "app"}) == "app"
    for value in ("App", "", "x", " app"):
        assert runtime.server_host({runtime.ENV_HOST: value}) == "termux"
    assert runtime.server_host({}) == "termux"
    monkeypatch.setenv(runtime.ENV_HOST, "app")
    assert runtime.server_host() == "app"


def test_ca_file_empty_is_none(monkeypatch):
    assert runtime.ENV_CA_FILE == "SSL_CERT_FILE"
    assert runtime.ca_file({}) is None
    assert runtime.ca_file({runtime.ENV_CA_FILE: ""}) is None
    assert runtime.ca_file({runtime.ENV_CA_FILE: "/x/ca.pem"}) == "/x/ca.pem"
    monkeypatch.setenv(runtime.ENV_CA_FILE, "/y/ca.pem")
    assert runtime.ca_file() == "/y/ca.pem"
