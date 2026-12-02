"""Étape 1.70 (notes internes § 3, D4, R11, R12) : adoption de la clé d'appairage déposée par l'application.

Aucun réseau. Le dossier est un dossier temporaire ; `load` et `save` sont de petits doubles qui se comportent comme
`server.load_config` et `server.save_config`. Les droits et le propriétaire (POSIX) sont testés par injection de `fstat`."""
import json
import logging
import os
import stat as stat_module
from types import SimpleNamespace

import pytest

from jarvis import pairing_pending, phone_bridge, runtime, server

NEW = "A" * 20 + "b" * 20 + "_-9"          # 43 caractères
OLD = "old-key-of-termux-mode"
NAME = "pair.pending.json"


class Store:
    """Config en mémoire : mêmes gestes que `load_config` / `save_config`."""

    def __init__(self, config):
        self.config = config
        self.saved = []
        self.fail = None
        self.during_save = None

    def load(self):
        return dict(self.config)

    def save(self, config):
        if self.fail:
            raise self.fail
        if self.during_save:
            self.during_save()
        self.config = dict(config)
        self.saved.append(dict(config))
        return config


@pytest.fixture
def store():
    return Store({"pair_key": OLD, "phone_backend": "app", "other": [1, 2]})


def put(tmp_path, text, mode=0o600):
    path = tmp_path / NAME
    path.write_text(text, encoding="utf-8", newline="")
    if os.name != "nt":
        os.chmod(path, mode)
    return path


def valid(value=NEW):
    return json.dumps({"pair_key": value}) + "\n"


def run(tmp_path, store, **kwargs):
    return pairing_pending.adopt(tmp_path, store.load, store.save, **kwargs)


# ---------------------------------------------------------------- cas acceptés ou sans effet

def test_adopted_replaces_key_keeps_other_fields_and_deletes_file(tmp_path, store):
    path = put(tmp_path, valid())
    assert run(tmp_path, store) == "adoptée"
    assert store.config == {"pair_key": NEW, "phone_backend": "app", "other": [1, 2]}
    assert not path.exists()


def test_already_there_deletes_file_without_writing(tmp_path, store):
    store.config["pair_key"] = NEW
    path = put(tmp_path, valid())
    assert run(tmp_path, store) == "déjà là"
    assert store.saved == [] and not path.exists()


def test_absent_touches_nothing_and_does_not_load(tmp_path):
    def boom():
        raise AssertionError("load ne doit pas être appelé")
    assert pairing_pending.adopt(tmp_path, boom, boom) == "absente"


# ---------------------------------------------------------------- refus : fichier effacé, clé gardée

@pytest.mark.parametrize("text", [
    "pas du json",
    "",
    "[]",
    json.dumps({"pair_key": NEW, "extra": 1}) + "\n",
    json.dumps({"autre": NEW}) + "\n",
    json.dumps({"pair_key": 12345}) + "\n",
    json.dumps({"pair_key": None}) + "\n",
    json.dumps({"pair_key": NEW[:-1]}) + "\n",
    json.dumps({"pair_key": NEW + "A"}) + "\n",
    json.dumps({"pair_key": NEW[:-1] + "="}) + "\n",
    json.dumps({"pair_key": NEW[:-1] + "\n"}) + "\n",
    json.dumps({"pair_key": NEW[:-1] + "é"}) + "\n",
])
def test_malformed_is_refused_and_deleted(tmp_path, store, text):
    path = put(tmp_path, text)
    assert run(tmp_path, store) == "refusée"
    assert store.saved == [] and store.config["pair_key"] == OLD
    assert not path.exists()


def test_too_big_is_refused_and_deleted(tmp_path, store):
    path = put(tmp_path, json.dumps({"pair_key": NEW, "pad": "x" * 600}) + "\n")
    assert run(tmp_path, store) == "refusée"
    assert store.config["pair_key"] == OLD and not path.exists()


def test_exactly_512_bytes_is_not_too_big(tmp_path, store):
    body = json.dumps({"pair_key": NEW})
    path = put(tmp_path, body + " " * (512 - len(body)))
    assert path.stat().st_size == 512
    assert run(tmp_path, store) == "adoptée"


def test_symlink_is_refused_and_target_kept(tmp_path, store):
    target = tmp_path / "ailleurs.json"
    target.write_text(valid(), encoding="utf-8")
    link = tmp_path / NAME
    try:
        os.symlink(target, link)
    except (OSError, NotImplementedError):
        pytest.skip("liens symboliques indisponibles ici")
    assert run(tmp_path, store) == "refusée"
    assert store.config["pair_key"] == OLD
    assert not link.is_symlink() and target.exists()


def test_directory_in_place_of_file_is_refused(tmp_path, store):
    (tmp_path / NAME).mkdir()
    assert run(tmp_path, store) == "refusée"
    assert store.config["pair_key"] == OLD


def fake_fstat(real_mode, uid):
    def inner(fd):
        real = os.fstat(fd)
        return SimpleNamespace(st_mode=real_mode, st_uid=uid, st_size=real.st_size)
    return inner


def test_open_rights_are_refused_by_injected_stat(tmp_path, store):
    path = put(tmp_path, valid())
    result = run(tmp_path, store, fstat=fake_fstat(stat_module.S_IFREG | 0o644, 1000), uid=lambda: 1000, posix=True)
    assert result == "refusée" and store.config["pair_key"] == OLD and not path.exists()


def test_wrong_owner_is_refused_by_injected_stat(tmp_path, store):
    path = put(tmp_path, valid())
    result = run(tmp_path, store, fstat=fake_fstat(stat_module.S_IFREG | 0o600, 1001), uid=lambda: 1000, posix=True)
    assert result == "refusée" and store.config["pair_key"] == OLD and not path.exists()


def test_right_owner_and_rights_pass_by_injected_stat(tmp_path, store):
    put(tmp_path, valid())
    result = run(tmp_path, store, fstat=fake_fstat(stat_module.S_IFREG | 0o600, 1000), uid=lambda: 1000, posix=True)
    assert result == "adoptée"


# ---------------------------------------------------------------- écriture impossible, remplacement en cours de route

def test_write_failure_keeps_file_and_key(tmp_path, store):
    store.fail = OSError(28, "plein")
    path = put(tmp_path, valid())
    assert run(tmp_path, store) == "refusée"
    assert path.exists() and store.config["pair_key"] == OLD


def test_file_replaced_during_adoption_is_not_deleted(tmp_path, store):
    path = put(tmp_path, valid())
    other = "Z" * 43
    store.during_save = lambda: path.write_text(valid(other), encoding="utf-8")
    assert run(tmp_path, store) == "adoptée"
    assert store.config["pair_key"] == NEW
    assert json.loads(path.read_text(encoding="utf-8")) == {"pair_key": other}   # la clé neuve attend son tour


# ---------------------------------------------------------------- journal

@pytest.mark.parametrize("case", ["adoptée", "déjà là", "malformée", "écriture"])
def test_value_never_in_log(tmp_path, store, caplog, case):
    caplog.set_level(logging.DEBUG)
    if case == "déjà là":
        store.config["pair_key"] = NEW
    if case == "écriture":
        store.fail = OSError(28, "plein")
    text = valid() if case != "malformée" else json.dumps({"pair_key": NEW, "x": 1}) + "\n"
    put(tmp_path, text)
    run(tmp_path, store)
    assert caplog.records, "au moins une ligne de journal attendue"
    assert NEW not in caplog.text and OLD not in caplog.text


def test_adopted_log_line_matches_the_cahier(tmp_path, store, caplog):
    caplog.set_level(logging.INFO)
    put(tmp_path, valid())
    run(tmp_path, store)
    assert "clé d'appairage : adoptée" in caplog.text


# ---------------------------------------------------------------- appel depuis serve() : mode app seulement, avant load_config

class _Stop(Exception):
    pass


def _serve_until_config(monkeypatch, order):
    monkeypatch.setattr(server, "open_server", lambda: object())
    monkeypatch.setattr(server.pairing_pending, "adopt", lambda *a, **k: order.append("adopt") or "absente")

    def fake_load():
        order.append("config")
        raise _Stop
    monkeypatch.setattr(server, "load_config", fake_load)
    with pytest.raises(_Stop):
        server.serve()


def test_serve_adopts_in_app_mode_before_load_config(monkeypatch):
    monkeypatch.setenv(runtime.ENV_HOST, "app")
    order = []
    _serve_until_config(monkeypatch, order)
    assert order == ["adopt", "config"]


def test_serve_does_not_adopt_in_termux_mode(monkeypatch):
    monkeypatch.delenv(runtime.ENV_HOST, raising=False)
    order = []
    _serve_until_config(monkeypatch, order)
    assert order == ["config"]


def test_serve_does_not_adopt_when_already_running(monkeypatch):
    """R11/R12 : un lancement « serveur déjà lancé » ne consomme pas le fichier en attente."""
    monkeypatch.setenv(runtime.ENV_HOST, "app")
    order = []
    monkeypatch.setattr(server, "open_server", lambda: None)
    monkeypatch.setattr(server.pairing_pending, "adopt", lambda *a, **k: order.append("adopt"))
    server.serve()
    assert order == []


def test_serve_passes_config_dir_and_config_functions(monkeypatch):
    monkeypatch.setenv(runtime.ENV_HOST, "app")
    seen = []
    monkeypatch.setattr(server, "open_server", lambda: object())
    monkeypatch.setattr(server.pairing_pending, "adopt", lambda *a, **k: seen.append(a) or "absente")
    monkeypatch.setattr(server, "load_config", lambda: (_ for _ in ()).throw(_Stop()))
    with pytest.raises(_Stop):
        server.serve()
    directory, load, save = seen[0]
    assert directory == server.CONFIG_DIR and save is server.save_config and load is not None


# ---------------------------------------------------------------- compatibilité des formats avec le pont

def test_pending_bridge_text_is_read_by_phone_bridge(tmp_path):
    """Littéral partagé avec `PendingFiles` (Java) et `setup/jarvis-bridge-register` : une ligne JSON + saut de ligne."""
    value = "Q" * 43
    path = tmp_path / "bridge.pending.json"
    path.write_text('{"secret": "%s"}\n' % value, encoding="utf-8", newline="")
    assert phone_bridge._read_secret(path) == value
    assert path.read_bytes() == b'{"secret": "' + value.encode() + b'"}\n'


def test_pending_pair_text_is_read_by_adopt(tmp_path, store):
    put(tmp_path, '{"pair_key": "%s"}\n' % NEW)
    assert run(tmp_path, store) == "adoptée"
