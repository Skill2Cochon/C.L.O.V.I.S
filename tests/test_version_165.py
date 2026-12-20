"""1.65 : UN SEUL numéro de version (clovis/VERSION) pour l'app, le serveur et la page."""
import json
import re
import threading
import urllib.request
from pathlib import Path

import pytest

from clovis import agent as agent_module
from clovis import attachments, key_health, llm_failover, phone, server, version

ROOT = Path(__file__).parent.parent
VERSION_FILE = ROOT / "clovis" / "VERSION"
BUILD = (ROOT / "android" / "build.sh").read_text(encoding="utf-8")
MANIFEST = (ROOT / "android" / "AndroidManifest.xml").read_text(encoding="utf-8")
HTML = (ROOT / "clovis" / "ui" / "index.html").read_text(encoding="utf-8")
CHANGES = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")


def test_version_file_is_one_well_formed_line():
    raw = VERSION_FILE.read_bytes()
    assert raw.endswith(b"\n") and b"\r" not in raw and raw.count(b"\n") == 1
    assert re.fullmatch(r"[0-9]+\.[0-9]+", raw.decode().strip())
    assert version.VERSION == raw.decode().strip() == "2.18"


def test_version_code_formula_and_growth():
    assert version.version_code("1.65") == 65
    assert version.version_code("1.99") == 99
    assert version.version_code("2.0") == 1000
    assert version.version_code("2.1") == 1001
    assert version.version_code("2.2") == 1002
    assert version.version_code("2.3") == 1003
    assert version.version_code("2.4") == 1004
    assert version.version_code("2.5") == 1005
    assert version.version_code("2.6") == 1006
    assert version.version_code("2.7") == 1007
    assert version.version_code("2.8") == 1008
    assert version.version_code("2.9") == 1009
    assert version.version_code("2.10") == 1010
    assert version.version_code("2.11") == 1011
    assert version.version_code("2.12") == 1012
    assert version.version_code("2.13") == 1013
    assert version.version_code("2.14") == 1014
    assert version.version_code("2.15") == 1015
    assert version.version_code("2.16") == 1016
    assert version.version_code("2.17") == 1017
    assert version.version_code("2.18") == 1018
    assert version.version_code("1.61") == 61
    order = ["1.9", "1.10", "1.65", "1.99", "2.0", "2.1", "10.0"]
    codes = [version.version_code(v) for v in order]
    assert codes == sorted(codes) and len(set(codes)) == len(codes)


@pytest.mark.parametrize("bad", ["", "1", "1.", ".5", "v1.65", "1.65.1", "1.x", "0.5", "1.1000", "1.-3", "1.65\n1.66"])
def test_version_rejects_malformed_numbers(bad):
    with pytest.raises(ValueError):
        version.version_code(bad)


def test_build_script_reads_the_version_file_and_carries_no_number():
    assert "clovis/VERSION" in BUILD and "VERSION_CODE=$(( (VERSION_MAJOR - 1) * 1000 + VERSION_MINOR ))" in BUILD
    assert re.search(r"--version-code\s+\"\$VERSION_CODE\"\s+--version-name\s+\"\$VERSION_NAME\"", BUILD)
    assert not re.search(r"--version-(code|name)\s+[0-9]", BUILD)
    assert not re.search(r"versionCode=\?\"[0-9]", BUILD)
    assert "mal formé" in BUILD and "manque" in BUILD


def test_manifest_matches_the_version_file():
    name = version.VERSION
    assert re.search(r'android:versionName="%s"' % re.escape(name), MANIFEST)
    assert re.search(r'android:versionCode="%d"' % version.version_code(name), MANIFEST)


@pytest.fixture
def srv(monkeypatch, tmp_path):
    monkeypatch.setattr(server, "CONFIG_DIR", tmp_path)
    monkeypatch.setattr(server, "CONFIG_FILE", tmp_path / "config.json")
    monkeypatch.setattr(server, "LONG_POLL_S", 0.05)
    monkeypatch.setattr(phone, "portal_alive", lambda token: False)
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    key_health.reset_all()
    llm_failover.reset()
    bus = server.EventBus()
    server.ClovisHandler.bus = bus
    server.ClovisHandler.agent = agent_module.Agent(server.load_config, bus.emit)
    server.ClovisHandler.copilot = None
    httpd = server.ThreadingHTTPServer((server.HOST, 0), server.ClovisHandler)
    monkeypatch.setattr(server, "PORT", httpd.server_address[1])
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield server.load_config()["pair_key"]
    httpd.shutdown()
    httpd.server_close()


def test_settings_route_renders_the_version(srv):
    req = urllib.request.Request("http://127.0.0.1:%d/api/settings" % server.PORT, headers={"X-Clovis-Key": srv})
    with urllib.request.urlopen(req, timeout=5) as response:
        body = json.loads(response.read().decode())
    assert body["version"] == version.VERSION


def test_server_logs_its_version_once_at_start():
    assert 'log.info("Clovis %s écoute sur http://%s:%d", version_file.VERSION, HOST, PORT)' in (
        ROOT / "clovis" / "server.py").read_text(encoding="utf-8")


def test_about_page_has_the_three_texts_and_compares_numbers_not_strings():
    assert '"Version " + server + "."' in HTML
    assert '"Application " + info.version + ", serveur " + server + ". Mets l\'application à jour pour avoir le même numéro."' in HTML
    assert "Le serveur ne donne pas encore son numéro." in HTML and "trop ancienne pour donner son numéro" in HTML
    body = HTML[HTML.index("const versionParts"):HTML.index("function renderVersion")]
    assert ".map(Number)" in body and "===" in body
    assert not re.search(r"versions*[!=]==?s*(serverVersion|serverb)", HTML)
    assert "serverVersion = typeof data.version === \"string\"" in HTML   # un serveur 1.64 sans le champ : null, rien ne casse


def test_latest_changelog_section_has_the_version_file_number():
    numbers = re.findall(r"^## ([0-9]+\.[0-9]+) \(", CHANGES, flags=re.M)
    assert numbers, "aucune section « ## X.Y (date) » dans CHANGELOG.md"
    latest = max(numbers, key=version.parse)
    assert latest == version.VERSION, "une livraison a oublié d'avancer clovis/VERSION ou d'écrire sa section"
