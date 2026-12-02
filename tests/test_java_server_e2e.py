"""Bout en bout app Java <-> serveur Python (lot 3, 1.57). Marqueur `java` : sauté sans JDK.

`android/check/app/jarvis/pocket/ServerTalkCheck.java` compile avec les VRAIES classes pures de l'app (`EventFollow`,
`TopoWire`, `ListenWire`, `BridgeJson`) et parle HTTP au VRAI serveur, lancé ici dans son propre processus (port libre
de 127.0.0.1, dossier de configuration temporaire, modèle et téléphone factices). La clé d'appairage passe sur l'entrée
standard du banc, jamais en argument. Non couvert : tout ce qui demande Android (HeadlessRun avec Context,
WakeService, JarvisHttp, voix, notifications) ; le transport HTTP du banc remplace JarvisHttp.
Nettoyage : seuls les processus lancés par ce test sont arrêtés, par leur PID (Popen), jamais par nom d'image.
"""
import os
import re
import shutil
import subprocess
import sys
import threading
from pathlib import Path

import pytest

pytestmark = [pytest.mark.java, pytest.mark.integration]

ROOT = Path(__file__).resolve().parent.parent
ANDROID = ROOT / "android"
CHECK = ANDROID / "check" / "app" / "jarvis" / "pocket" / "ServerTalkCheck.java"
SOURCES = ANDROID / "src"
START_TIMEOUT_S = 120
JAVA_TIMEOUT_S = 300


def _jdk_bin() -> Path | None:
    """JDK de android/build.sh (JAVA_HOME, sinon son chemin par défaut), sinon javac du PATH."""
    suffix = ".exe" if os.name == "nt" else ""
    candidates = [os.environ.get("JAVA_HOME")]
    build = (ANDROID / "build.sh").read_text(encoding="utf-8")
    found = re.search(r'JAVA_HOME:-([^}]+)\}', build)
    if found:
        raw = found.group(1).strip('"')
        candidates.append(re.sub(r"^/c/", "C:/", raw))
    for candidate in candidates:
        if candidate and (Path(candidate) / "bin" / ("javac" + suffix)).exists():
            return Path(candidate) / "bin"
    javac = shutil.which("javac")
    return Path(javac).parent if javac else None


JDK = _jdk_bin()
needs_jdk = pytest.mark.skipif(JDK is None, reason="JDK absent")

# Processus du serveur : même câblage que `server.serve()` (tests/notif_harness), config dans un dossier temporaire,
# modèle factice : sans « envoie » -> une phrase ; avec « envoie » -> lecture d'écran, appui sur Envoyer, phrase.
BOOTSTRAP = r'''
import json, sys, time
from pathlib import Path
root, tmp = Path(sys.argv[1]), Path(sys.argv[2])
sys.path[:0] = [str(root), str(root / "tests")]
import pytest
import notif_harness
from jarvis import llm, listen, listen_notes, phone, phone_bridge, policy, server
from jarvis import agent as agent_module

taps = tmp / "taps.txt"
mp = pytest.MonkeyPatch()
screen = phone.Screen(package="com.exemple", activity="Main", width=1000, height=2000, elements=tuple(
    phone.Element(index=i + 1, label=l, kind="Button", center=(100, 100 * (i + 1))) for i, l in enumerate(("Rechercher", "Envoyer"))))
mp.setattr(phone, "read_screen", lambda token: screen)
mp.setattr(phone, "tap", lambda token, x, y: taps.open("a").write("%d,%d\n" % (x, y)))
mp.setattr(agent_module.time, "sleep", lambda seconds: None)
# 1.76 : clé du pont FACTICE, la même que ServerTalkCheck.FAKE_BRIDGE_KEY (preuve du « oui » vocal)
mp.setattr(phone_bridge, "app_mac", lambda message: phone_bridge._mac("FauxCleDuPontPourLeBancJavaSeulementZero001", message))

def call(name, **args):
    return {"role": "assistant", "content": None, "tool_calls": [
        {"id": "c1", "type": "function", "function": {"name": name, "arguments": json.dumps(args)}}]}

def chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
    last = max(i for i, m in enumerate(messages) if m.get("role") == "user" and isinstance(m.get("content"), str))
    text = messages[last]["content"]
    done = sum(1 for m in messages[last:] if m.get("role") == "tool")
    if "envoie" in text and done == 0:
        return call("read_screen")
    if "envoie" in text and done == 1:
        return call("tap", index=2)
    return {"role": "assistant", "content": "Fait."}

mp.setattr(llm, "chat", chat)
QUOTE = "il faut que j'appelle le plombier demain matin"
REPLY = json.dumps({"summary": "Fuite d'eau.", "proposals": [
    {"kind": "note", "title": "Plombier", "items": [], "time": None, "body": "", "why": "Dit par vous.", "quote": QUOTE}]})
mp.setattr(llm, "chat_json_config", lambda cfg, messages, max_tokens=600: REPLY)
mp.setattr(listen, "MIN_SECONDS", 0)           # seuil de durée seul levé ; 30 mots restent exigés, horloge réelle
harness = notif_harness.start(mp, tmp, config={"confirm_mode": policy.CONFIRM_ALWAYS, "deepseek_key": "k",
                                               "mute_listen": "on", "keys": {"mistral": "k"}})
print("PRET %d %s" % (harness.port, notif_harness.KEY), flush=True)
sys.stdin.read()                              # le parent ferme l'entrée : arrêt propre
harness.close()
server.JarvisHandler.listen_desk.close()
'''


def _compile(out: Path) -> None:
    done = subprocess.run([str(JDK / "javac"), "-encoding", "UTF-8", "-sourcepath", str(SOURCES), "-d", str(out),
                           str(CHECK)], capture_output=True, text=True, timeout=300)
    assert done.returncode == 0, done.stderr[-2000:]


@needs_jdk
def test_java_app_code_talks_to_the_real_python_server(tmp_path):
    if not CHECK.exists():
        pytest.skip("ServerTalkCheck absent")
    classes = tmp_path / "classes"
    classes.mkdir()
    _compile(classes)
    script = tmp_path / "serve_for_java.py"
    script.write_text(BOOTSTRAP, encoding="utf-8")
    work = tmp_path / "serveur"
    work.mkdir()
    errors = (tmp_path / "serveur-stderr.log").open("wb")
    env = {**os.environ, "PYTHONIOENCODING": "utf-8", "PYTHONUNBUFFERED": "1"}
    env.pop("PYTHONPATH", None)
    server_proc = subprocess.Popen([sys.executable, str(script), str(ROOT), str(work)], stdin=subprocess.PIPE,
                                   stdout=subprocess.PIPE, stderr=errors, text=True, env=env, cwd=str(work))
    watchdog = threading.Timer(START_TIMEOUT_S, server_proc.kill)   # ce PID seulement
    watchdog.start()
    try:
        ready = server_proc.stdout.readline().split()
        watchdog.cancel()
        assert len(ready) == 3 and ready[0] == "PRET", "serveur non prêt : " + (tmp_path / "serveur-stderr.log").read_text(
            encoding="utf-8", errors="replace")[-1500:]
        port, key = int(ready[1]), ready[2]
        done = subprocess.run([str(JDK / "java"), "-Dfile.encoding=UTF-8", "-cp", str(classes),
                               "app.jarvis.pocket.ServerTalkCheck", str(port)], input=key + "\n", capture_output=True,
                              timeout=JAVA_TIMEOUT_S, encoding="utf-8", errors="replace")
        output = done.stdout + done.stderr
        assert done.returncode == 0, output[-3000:]
        assert [line.split()[1] for line in done.stdout.splitlines() if line.startswith("OK ")] == [
            "EventFollow", "SilenceWire", "TopoWire", "ListenWire"], output[-2000:]
        assert done.stdout.strip().endswith("FIN 0")
        taps = (work / "taps.txt").read_text(encoding="utf-8").split()
        assert taps == ["100,200"], "l'appui sur Envoyer n'a eu lieu qu'après le « oui », pas après le « non »"
    finally:
        watchdog.cancel()
        try:
            server_proc.stdin.close()
            server_proc.wait(timeout=15)
        except (subprocess.TimeoutExpired, OSError):
            server_proc.kill()
            server_proc.wait(timeout=10)
        errors.close()
