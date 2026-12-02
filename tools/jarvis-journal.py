"""Journal des conversations de Jarvis : JSONL du téléphone vers Markdown (cahier v1.15, section 4.3).

Usage : .venv\\Scripts\\python.exe tools\\jarvis-journal.py [--days N] [--logcat] [--serial S] [--adb CHEMIN]

Chemin d'adb, dans cet ordre : --adb, variable d'environnement JARVIS_ADB, platform-tools voisin du projet
(..\\platform-tools\\adb.exe, l'ancien défaut), adb trouvé dans le PATH, sinon le chemin voisin (échec propre).

Ne jamais afficher de contenu du journal dans la console : seulement des nombres et des chemins.
"""
import argparse
import functools
import json
import os
import shutil
import subprocess
import sys
from datetime import date, timedelta
from pathlib import Path

REMOTE_DIR = "/data/data/com.termux/files/home/.jarvis/journal"
ROOT = Path(__file__).resolve().parent.parent
OUT_DIR = ROOT / "journal"
ADB_ENV = "JARVIS_ADB"
SIBLING_ADB = ROOT.parent / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
NO_TOPIC = "Hors sujet"
ADB_TIMEOUT_S = 30


# ---------------------------------------------------------------- rendu pur

def parse_lines(raw_lines):
    """Renvoie (événements valides, nombre de lignes invalides sautées)."""
    events, skipped = [], 0
    for raw in raw_lines:
        if not raw.strip():
            continue
        try:
            obj = json.loads(raw)
        except ValueError:
            skipped += 1
            continue
        if isinstance(obj, dict):
            events.append(obj)
        else:
            skipped += 1
    return events, skipped


def _hour(ev):
    t = str(ev.get("t", ""))
    return t[11:19] if len(t) >= 19 else (t or "--:--:--")


def _s(ev, key):
    value = ev.get(key, "")
    return "" if value is None else " ".join(str(value).split())


def _render_event(ev):
    kind, h = _s(ev, "kind"), _hour(ev)
    if kind == "demande":
        who = "Utilisateur" if _s(ev, "src") != "copilote" else "Copilote"
        return f"- {h} **{who}** : {_s(ev, 'text')}"
    if kind == "reponse":
        suffix = " (attend une réponse)" if ev.get("expects_answer") else ""
        return f"- {h} **Jarvis** : {_s(ev, 'text')}{suffix}"
    if kind == "geste":
        return f"    - {h} geste `{_s(ev, 'tool')}` {_s(ev, 'args')} -> {_s(ev, 'result')}"
    if kind == "carte":
        return f"- {h} carte d'accord : {_s(ev, 'summary')} -> {_s(ev, 'answer')}"
    if kind == "erreur":
        return f"- {h} erreur : {_s(ev, 'text')}"
    if kind == "budget":
        return (f"- {h} budget d'actions : {_s(ev, 'used')}/{_s(ev, 'limit')} "
                f"({_s(ev, 'reason')})")
    if kind == "sujet":
        return f"- {h} sujet « {_s(ev, 'title')} » [{_s(ev, 'status')}] {_s(ev, 'summary')}"
    if kind == "copilote":
        who = _s(ev, "person")
        app = _s(ev, "app")
        return (f"- {h} copilote {_s(ev, 'event')} ({app}, {who}) : {_s(ev, 'summary')}")
    if kind == "traite":
        c = ev.get("counts") if isinstance(ev.get("counts"), dict) else {}
        return (f"- {h} traité « {_s(ev, 'title')} » : {_s(ev, 'summary')} "
                f"({c.get('demandes', 0)} demandes, {c.get('reponses', 0)} réponses, "
                f"{c.get('gestes', 0)} gestes)")
    fields = ", ".join(f"{k}={_s(ev, k)}" for k in sorted(ev) if k not in ("t", "kind", "topic"))
    return f"- {h} {kind or 'inconnu'} : {fields}"


def group_by_topic(events):
    groups = {}
    for ev in events:
        topic = _s(ev, "topic") or NO_TOPIC
        groups.setdefault(topic, []).append(ev)
    return groups


def render_markdown(day, events, logcat_lines=None):
    """JSONL déjà analysé (liste de dicts) -> texte Markdown du jour."""
    out = [f"# Journal Jarvis du {day}", ""]
    for topic, evs in group_by_topic(events).items():
        out.append(f"## {topic}")
        out.extend(_render_event(e) for e in evs)
        out.append("")
    if logcat_lines:
        out.append("## Mot d'éveil (logcat)")
        out.extend(f"- {line}" for line in logcat_lines)
        out.append("")
    return "\n".join(out)


def filter_logcat(text, day):
    """Lignes JarvisWake de la journée (format logcat « MM-JJ HH:MM:SS »)."""
    prefix = f"{day.month:02d}-{day.day:02d} "
    return [ln.strip() for ln in text.splitlines()
            if ln.startswith(prefix) and "JarvisWake" in ln]


# ---------------------------------------------------------------- adb isolé

def adb_path(option, environ, exists=os.path.isfile, which=shutil.which):
    """Chemin d'adb (fonction pure, rien n'est lancé) : `option` (--adb), puis `environ[JARVIS_ADB]`, puis
    platform-tools voisin du projet s'il existe, puis adb du PATH ; en dernier recours le chemin voisin."""
    for chosen in (option, environ.get(ADB_ENV)):
        if chosen and str(chosen).strip():
            return str(chosen).strip()
    sibling = str(SIBLING_ADB)
    if exists(sibling):
        return sibling
    return which("adb") or sibling


def run_adb(args, serial=None, exe=None):
    """Seule fonction qui touche adb ; renvoie la sortie texte ('' si échec)."""
    cmd = [exe or adb_path(None, os.environ)] + (["-s", serial] if serial else []) + args
    try:
        res = subprocess.run(cmd, capture_output=True, timeout=ADB_TIMEOUT_S)
    except (OSError, subprocess.SubprocessError):
        return ""
    if res.returncode != 0:
        return ""
    return res.stdout.decode("utf-8", errors="replace")


def fetch_day(day, serial=None, adb=run_adb):
    path = f"{REMOTE_DIR}/{day.isoformat()}.jsonl"
    return adb(["exec-out", "run-as", "com.termux", "cat", path], serial)


def fetch_logcat(serial=None, adb=run_adb):
    return adb(["logcat", "-d"], serial)


# ---------------------------------------------------------------- orchestration

def export(days, with_logcat=False, serial=None, today=None, adb=run_adb, out_dir=OUT_DIR):
    today = today or date.today()
    logcat = fetch_logcat(serial, adb) if with_logcat else ""
    written, total_lines, total_skipped = [], 0, 0
    for offset in range(days):
        day = today - timedelta(days=offset)
        raw = fetch_day(day, serial, adb)
        if not raw.strip():
            continue
        events, skipped = parse_lines(raw.splitlines())
        total_lines += len(events)
        total_skipped += skipped
        md = render_markdown(day, events, filter_logcat(logcat, day) if with_logcat else None)
        out_dir.mkdir(parents=True, exist_ok=True)
        target = out_dir / f"{day.isoformat()}.md"
        target.write_text(md, encoding="utf-8", newline="\n")
        written.append(target)
    return written, total_lines, total_skipped


def main(argv=None, environ=None):
    p = argparse.ArgumentParser(description="Journal Jarvis -> Markdown")
    p.add_argument("--days", type=int, default=1)
    p.add_argument("--logcat", action="store_true")
    p.add_argument("--serial", default=None)
    p.add_argument("--adb", default=None, help="chemin d'adb (sinon %s, puis platform-tools voisin, puis PATH)"
                   % ADB_ENV)
    args = p.parse_args(argv)
    if args.days < 1:
        print("--days doit être au moins 1", file=sys.stderr)
        return 2
    exe = adb_path(args.adb, os.environ if environ is None else environ)
    written, lines, skipped = export(args.days, args.logcat, args.serial, adb=functools.partial(run_adb, exe=exe))
    print(f"{len(written)} jour(s), {lines} ligne(s), {skipped} ignorée(s)")
    for path in written:
        print(path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
