"""Dialogue Python <-> Java du pont (lot 3 ; spec §5 et §8). Marqueur `java` : sauté sans JDK.

Écrit en L1 (piste SERVEUR), actif dès que la piste APP livre en L2 :
- `android/check/app/clovis/pocket/BridgeContractCheck.java`, lancé avec le chemin de la fixture en argument
  (`../tests/fixtures`, relatif à `android/`) ; code de sortie 0 = contrat respecté ;
- `android/check/app/clovis/pocket/BridgeServeCheck.java` : `BridgeHttp` + `BridgeAuth` + `BridgeRouter` avec un faux
  `PhoneActions`, lié à 127.0.0.1 sur le port donné en premier argument (Host attendu `127.0.0.1:<port>`), secret lu
  sur l'entrée standard (une ligne), écrit `PRET <port>` sur sa sortie quand il écoute, s'arrête quand l'entrée se ferme.
  Le faux `PhoneActions` rend pour la batterie `{"percentage": 50, "status": "CHARGING", ...}` et accepte le volume.
Noms et textes inventés.
"""
import os
import shutil
import socket
import subprocess
from pathlib import Path

import pytest

from clovis import phone, phone_bridge, phone_compare

pytestmark = pytest.mark.java

ROOT = Path(__file__).resolve().parent.parent
ANDROID = ROOT / "android"
CHECKS = ANDROID / "check" / "app" / "clovis" / "pocket"
SOURCES = ANDROID / "src"
SECRET = "Q" * 30 + "r-_" + "s" * 10


def _jdk_bin() -> Path | None:
    for candidate in (os.environ.get("JAVA_HOME"), ):
        if candidate and (Path(candidate) / "bin" / "javac").with_suffix(".exe" if os.name == "nt" else "").exists():
            return Path(candidate) / "bin"
    javac = shutil.which("javac")
    return Path(javac).parent if javac else None


JDK = _jdk_bin()
needs_jdk = pytest.mark.skipif(JDK is None, reason="JDK absent")


def _compile(check: str, out: Path) -> None:
    source = CHECKS / (check + ".java")
    if not source.exists():
        pytest.skip("%s pas encore livré (piste APP, sous-lot L2)" % check)
    done = subprocess.run([str(JDK / "javac"), "-encoding", "UTF-8", "-sourcepath", str(SOURCES), "-d", str(out),
                           str(source)], capture_output=True, text=True, timeout=300)
    assert done.returncode == 0, done.stderr[-2000:]


@needs_jdk
def test_java_contract_check_agrees_with_the_fixture(tmp_path):
    _compile("BridgeContractCheck", tmp_path)
    done = subprocess.run([str(JDK / "java"), "-Dfile.encoding=UTF-8", "-cp", str(tmp_path),
                           "app.clovis.pocket.BridgeContractCheck", "../tests/fixtures"],
                          cwd=str(ANDROID), capture_output=True, text=True, timeout=120)
    assert done.returncode == 0, (done.stdout + done.stderr)[-2000:]


def _free_port() -> int:
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        return probe.getsockname()[1]


@needs_jdk
def test_python_client_talks_to_the_java_router(tmp_path, monkeypatch):
    _compile("BridgeServeCheck", tmp_path)
    port = _free_port()
    java = subprocess.Popen([str(JDK / "java"), "-Dfile.encoding=UTF-8", "-cp", str(tmp_path),
                             "app.clovis.pocket.BridgeServeCheck", str(port)],
                            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    try:
        java.stdin.write(SECRET + "\n")
        java.stdin.flush()
        assert java.stdout.readline().strip() == "PRET %d" % port
        secrets_dir = tmp_path / "clovis"
        secrets_dir.mkdir()
        (secrets_dir / "bridge.json").write_text('{"secret": "%s"}\n' % SECRET, encoding="utf-8")
        monkeypatch.setattr(phone_bridge, "BRIDGE_URL", "http://127.0.0.1:%d" % port)
        monkeypatch.setattr(phone_bridge, "CONFIG_DIR", secrets_dir)
        phone_bridge.reset()
        hello = phone_bridge.hello(fresh=True)
        assert hello is not None and "/v1/battery" in hello.routes
        assert phone_bridge.invoke("battery")["percentage"] == 50
        phone_bridge.invoke("set_volume", "music", 3)
        _assert_reads_match_measured_termux()
        (secrets_dir / "bridge.json").write_text('{"secret": "%s"}\n' % ("W" * 43), encoding="utf-8")
        with pytest.raises(phone_bridge.BridgeDown):   # mauvais secret : 401 ou réponse mal signée
            phone_bridge.invoke("battery")
        with pytest.raises(phone.PhoneError):
            phone_bridge.invoke("contacts")
    finally:
        java.stdin.close()
        try:
            java.wait(timeout=10)
        except subprocess.TimeoutExpired:
            java.kill()   # processus lancé par ce test, et lui seul
        phone_bridge.reset()


# Formes RELEVÉES sur le téléphone d'essai le 15/11 (termux-call-log, termux-sms-list, termux-notification-list) ; valeurs
# inventées. `sender` n'existe que pour un numéro du carnet, `lines` que pour une notification qui en a.
MEASURED_TERMUX = {
    "call_log": [
        {"date": "2026-11-15 09:00:00", "duration": "00:00", "name": "", "phone_number": "0470000002", "sim_id": "1",
         "type": "MISSED"},
        {"date": "2026-11-15 10:00:00", "duration": "1:02:05", "name": "Nom Inventé", "phone_number": "0470000005",
         "sim_id": "1", "type": "INCOMING"},
    ],
    "sms_list": [
        {"_id": 7, "address": "0470000003", "body": "texte inventé", "number": "0470000003", "read": False,
         "received": "2026-11-15 09:00:00", "threadid": 7, "type": "inbox"},
        {"_id": 8, "address": "0470000004", "body": "texte inventé", "number": "0470000004", "read": True,
         "received": "2026-11-15 10:00:00", "sender": "You", "threadid": 7, "type": "sent"},
    ],
    "notifications": [
        {"content": "texte inventé", "group": "", "id": 1, "key": "k1", "lines": ["ligne inventée"],
         "packageName": "org.exemple", "tag": "", "title": "Titre inventé", "when": "2026-11-15 10:00:00"},
        {"content": "texte inventé", "group": "groupe-inventé", "id": 2, "key": "k2", "packageName": "org.exemple",
         "tag": "conv", "title": "Titre inventé", "when": "2026-11-15 10:00:00"},
    ],
}


def _assert_reads_match_measured_termux() -> None:
    """Le pont Java rend les clés, les types et l'ordre (croissant) relevés chez Termux:API."""
    calls = phone_bridge.invoke("call_log", 30)
    texts = phone_bridge.invoke("sms_list", 50)
    for name, got in (("call_log", calls), ("sms_list", texts),
                      ("notifications", phone_bridge.invoke("notifications"))):
        entry = phone_compare.compare_read(name, lambda name=name: MEASURED_TERMUX[name], lambda got=got: got)
        assert entry["same_count"] and entry["same_keys"] and entry["same_types"], entry
    assert [c["phone_number"] for c in calls] == ["0470000002", "0470000005"]      # le plus récent en dernier
    assert [c["duration"] for c in calls] == ["00:00", "1:02:05"] and calls[0]["name"] == ""
    assert [t["_id"] for t in texts] == [7, 8] and "sender" not in texts[0] and texts[1]["sender"] == "You"   # envoyé + carnet
    assert all(t["address"] == t["number"] for t in texts)


def test_permission_request_codes_are_unique():
    """Chaque code passé à requestPermissions est distinct : MainActivity aiguille la réponse sur ce seul code."""
    import re
    pattern = re.compile(r"static\s+final\s+int\s+(REQ_\w+|REQUEST_CODE)\s*=\s*(\d+)\s*;")
    seen: dict[int, str] = {}
    for path in sorted((SOURCES / "app" / "clovis" / "pocket").glob("*.java")):
        for name, value in pattern.findall(path.read_text(encoding="utf-8")):
            owner = f"{path.stem}.{name}"
            assert int(value) not in seen, f"code {value} partagé par {seen.get(int(value))} et {owner}"
            seen[int(value)] = owner
    assert "PhoneAccess.REQUEST_CODE" in seen.values()
