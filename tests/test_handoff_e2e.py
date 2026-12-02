"""Passation, bout en bout : le client Java (HandoffSession, socket brut) contre le VRAI serveur Python de passation.

Port libre, dossier factice complet (toute la liste blanche, journal de plusieurs jours, MP3 de 3 Mio). Le client est un
petit `main` de banc (`android/check/.../HandoffE2E.java`) compilé à la volée ; le test saute si javac est absent."""
import json
import os
import shutil
import subprocess
import threading
import time
from pathlib import Path

import pytest

from jarvis import handoff, lifecycle, runtime, server
from tests import handoff_harness as hh

ROOT = Path(__file__).resolve().parent.parent
PACKAGE = "app/jarvis/pocket"


def _tool(name: str) -> str | None:
    """JDK de JAVA_HOME s'il est là (le 17 du banc), sinon celui du PATH."""
    home = os.environ.get("JAVA_HOME")
    if home:
        for candidate in (Path(home) / "bin" / name, Path(home) / "bin" / (name + ".exe")):
            if candidate.exists():
                return str(candidate)
    return shutil.which(name)


JAVAC, JAVA = _tool("javac"), _tool("java")
pytestmark = pytest.mark.skipif(not (JAVAC and JAVA), reason="javac absent")


class FakeAgent:
    busy = False
    awaiting_confirmation = False


class FakeListen:
    def is_open(self) -> bool:
        return False


@pytest.fixture(scope="module")
def classes(tmp_path_factory):
    """Compile le client de banc (sources de l'app + aides du banc) une fois ; JDK 17 si on le trouve."""
    out = tmp_path_factory.mktemp("e2e-classes")
    source = "%s%s%s" % (ROOT / "android" / "src", os.pathsep, ROOT / "android" / "check")
    done = subprocess.run([JAVAC, "-encoding", "UTF-8", "--release", "17", "-sourcepath", source, "-d", str(out),
                           str(ROOT / "android" / "check" / PACKAGE / "HandoffE2E.java")],
                          capture_output=True, text=True, timeout=240)
    assert done.returncode == 0, done.stderr[-2000:]
    return out


@pytest.fixture
def env(monkeypatch, tmp_path):
    monkeypatch.delenv(runtime.ENV_HOST, raising=False)
    data = tmp_path / "data"
    hh.build_data(data)
    for day in range(2, 8):   # un journal de plusieurs jours
        (data / "journal" / ("2026-11-%02d.jsonl" % (20 + day))).write_bytes(b'{"texte": "jour-factice-%d"}\n' % day)
    monkeypatch.setattr(server, "CONFIG_DIR", data)
    monkeypatch.setattr(server, "CONFIG_FILE", data / "config.json")
    stops: list[str] = []
    monkeypatch.setattr(lifecycle, "stop_with_ceiling", lambda reason: stops.append(reason))   # jamais le vrai arrêt
    monkeypatch.setattr(handoff, "SETTLE_S", 0.0)
    monkeypatch.setattr(handoff, "GUARD_TICK_S", 0.01)
    monkeypatch.setattr(server.JarvisHandler, "agent", FakeAgent(), raising=False)
    monkeypatch.setattr(server.JarvisHandler, "listen_desk", FakeListen(), raising=False)
    handoff.reset()
    stop = threading.Event()
    handoff.arm(stop, data)
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.JarvisHandler)
    threading.Thread(target=httpd.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True).start()
    yield data, httpd.server_address[1], stops, tmp_path / "home"
    httpd.shutdown()
    httpd.server_close()
    handoff.reset()


def wait_stops(stops: list, timeout: float = 5.0) -> None:
    deadline = time.monotonic() + timeout
    while not stops and time.monotonic() < deadline:
        time.sleep(0.02)
    time.sleep(0.3)   # un second arrêt éventuel aurait le temps de paraître


def run_client(classes, port: int, home: Path, mode: str = "place") -> subprocess.CompletedProcess:
    return subprocess.run([JAVA, "-Dfile.encoding=UTF-8", "-cp", str(classes), "app.jarvis.pocket.HandoffE2E",
                           str(port), hh.BRIDGE_KEY, hh.PAIR_KEY, str(home), mode],
                          capture_output=True, text=True, timeout=180)


def expected_config(original: bytes) -> bytes:
    """Filtrage décrit au cahier § 2, réécrit ici (indépendant du code testé)."""
    config = json.loads(original)
    config.pop("pair_key", None)
    config.pop("portal_token", None)
    config["phone_backend"] = "app"
    return json.dumps(config, indent=2).encode("utf-8")


def tree(root: Path) -> dict:
    return {p.relative_to(root).as_posix(): p.read_bytes() for p in sorted(root.rglob("*")) if p.is_file()}


def test_java_client_copies_the_real_server_folder_byte_for_byte(env, classes):
    data, port, stops, home = env
    source = tree(data)
    done = run_client(classes, port, home)
    assert done.returncode == 0, done.stdout + done.stderr
    assert "RESULT ok=true raison=null fichiers=" in done.stdout and "google=copie" in done.stdout
    wait_stops(stops)
    assert stops == ["passation"], "arrêt demandé exactement une fois"
    final = tree(home / ".jarvis")
    assert not (home / ".jarvis.passation").exists()
    assert ".complet" not in final and not [n for n in final if n.endswith(".part")]
    expected = {name: source[name] for name in hh.COPIED}
    expected.update({name: data_bytes for name, data_bytes in source.items() if name.startswith("journal/2026-11-2")})
    expected["config.json"] = expected_config(source["config.json"])
    assert set(final) == set(expected), sorted(set(final) ^ set(expected))
    assert len(final["topo/topo-2026-12-01.mp3"]) == 3 * hh.MiB
    for name, content in expected.items():
        assert final[name] == content, name
    assert b"pair_key" not in final["config.json"] and b"portal_token" not in final["config.json"]
    assert tree(data) == source, "rien n'a été écrit dans le dossier de Termux"
    assert f"fichiers={len(final)} octets={sum(map(len, final.values()))} ignores={hh.EXPECTED_IGNORED}" in done.stdout


def test_java_client_abort_after_open_stops_the_real_server(env, classes):
    data, port, stops, home = env
    done = run_client(classes, port, home, "rien")   # place libre nulle : échec APRÈS l'open réussi
    assert done.returncode == 1, done.stdout + done.stderr
    assert "RESULT ok=false raison=place" in done.stdout
    wait_stops(stops)
    assert stops == ["passation"], "l'abandon (finish à zéros) libère Termux : un arrêt, pas deux"
    assert not (home / ".jarvis").exists() and not (home / ".jarvis.passation" / ".complet").exists()
