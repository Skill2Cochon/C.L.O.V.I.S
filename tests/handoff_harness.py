"""Aide des tests de passation : jeu de données factices, client signé (formules écrites ICI, sans `handoff`)."""
import hashlib
import hmac
import http.client
import json
import os
import secrets
import time
from pathlib import Path

CONTRACT = json.loads((Path(__file__).parent / "fixtures" / "handoff_contract.json").read_text(encoding="utf-8"))
BRIDGE_KEY = CONTRACT["secret"]
PAIR_KEY = CONTRACT["pair_key"]
MiB = 1024 * 1024


def mac(key: str, message: str) -> str:
    return hmac.new(key.encode("ascii"), message.encode("utf-8"), hashlib.sha256).hexdigest()


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


DERIVED = mac(BRIDGE_KEY, "jarvis-handoff-v1")

CONFIG = {"pair_key": PAIR_KEY, "portal_token": "jeton-factice", "phone_backend": "termux", "deepseek_key": "sk-factice-123",
          "onboarding_done": "on", "champ_inconnu": {"liste": [1, 2, 3]}, "keys": {"autre": "cle-factice-xyz"}}
MEMORY = b'{"topics": ["a\\u00e9", "b"],\r\n "n": 2}\n'
MP3 = bytes((i * 7) % 256 for i in range(3 * MiB))

COPIED = {
    "memory.json": MEMORY, "people.json": b'{"p": []}', "style.json": b'{"s": 1}', "notes.json": b'[1, 2]',
    "reminders.json": b'[]', "routines.json": b'{"r": 1}', "routines-events.json": b'[]', "routines.json.bad": b"pas {json",
    "self.json": b'{}', "intro.json": b'{}', "listen-notes.json": b'[]', "listen-notes.json.bad": b"\x00\x01",
    "access.json": b'{}', "copilot.json": b'{"call_mark": 1}', "notif_ledger.json": b'{"ids": []}',
    "notif_ledger.salt": bytes(range(32)), "pc_link_etat.json": b'{}',
    "google.json": b'{"client_source": "builtin", "refresh_token": "rt-factice"}',
    "journal/2026-11-30.jsonl": b'{"texte": "confidence-factice-un"}\n',
    "journal/2026-12-01.jsonl": b'{"texte": "confidence-factice-deux"}\n',
    "topo/state.json": b'{"last": "2026-12-01"}', "topo/topo-2026-12-01.mp3": MP3,
}
EXCLUDED_FILES = [
    "pc_link_etat.json.illisible-1-ab", "key_health.json", "bridge.pending.json", ".bridge.abcd.tmp",
    ".bridge.pending.AbC123", "pair.pending.json", "server.log", "server.log.1", "crash.log", "no-autostart",
    "config.tmp", "memory.json.tmp", "copilot.tmp", "key_health.tmp", "notif_ledger.tmp", ".pc_link-xyz.tmp",
    ".access.abc.tmp", "unknown.dat", "uploads/pj.bin", "uploads/pj.bin.json", "mystery/x.bin",
    "topo/tmp/topo-2026-12-01.part", "journal/notes.txt",
]
# éléments ignorés : bridge.json (secret) n'est pas compté ci-dessus ; dossiers uploads, mystery, topo/tmp = 1 chacun
IGNORED_TOP = [n for n in EXCLUDED_FILES if "/" not in n] + ["bridge.json", "uploads", "mystery"]
EXPECTED_IGNORED = len(IGNORED_TOP) + 2   # + topo/tmp et journal/notes.txt


def build_data(root: Path, config: dict | None = None) -> None:
    root.mkdir(parents=True, exist_ok=True)
    (root / "config.json").write_text(json.dumps(config or CONFIG, indent=2), encoding="utf-8")
    (root / "bridge.json").write_text(json.dumps({"secret": BRIDGE_KEY}), encoding="utf-8")
    for name, data in {**COPIED, **{n: b"x" for n in EXCLUDED_FILES}}.items():
        target = root / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)


def snapshot(root: Path) -> dict:
    """Noms, tailles et mtime_ns de tout le dossier, hors `server.log`."""
    result = {}
    for path in sorted(root.rglob("*")):
        if path.name == "server.log":
            continue
        info = path.lstat()
        result[path.relative_to(root).as_posix()] = (info.st_size, info.st_mtime_ns)
    return result


class Reply:
    def __init__(self, status: int, headers: list[tuple[str, str]], body: bytes):
        self.status, self.headers, self.body = status, headers, body

    def header(self, name: str) -> str | None:
        return next((v for k, v in self.headers if k.lower() == name.lower()), None)

    def json(self) -> dict:
        return json.loads(self.body)

    def stable_headers(self) -> list[tuple[str, str]]:
        return [(k, v) for k, v in self.headers if k.lower() != "date"]


class Client:
    """Client d'un serveur de test : signe comme le contrat (formules locales, indépendantes du code testé)."""

    def __init__(self, port: int):
        self.port = port
        self.session: str | None = None
        self.last_nonce = ""

    def raw(self, method: str, path: str, body: bytes | None, headers: dict) -> Reply:
        """Une requête. Le serveur refuse sans lire le corps (401, 503) et ferme : Windows peut alors annuler la
        connexion avant la lecture de la réponse (RST). On réessaie les requêtes NON signées (sans effet pour un refus) ;
        une requête signée n'est jamais renvoyée : la reprise serait un rejeu (nonce déjà vu, échec compté)."""
        signed = any(name.lower() == "x-handoff-sig" for name in headers)
        attempts = 1 if signed else 3
        for attempt in range(attempts):
            conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
            try:
                conn.request(method, path, body=body, headers=headers)
                response = conn.getresponse()
                return Reply(response.status, response.getheaders(), response.read())
            except (ConnectionError, http.client.RemoteDisconnected):
                if attempt == attempts - 1:
                    raise
            finally:
                conn.close()

    def signed_headers(self, path: str, body: bytes, *, method: str = "POST", time_ms: int | None = None,
                       nonce: str | None = None, key: str = DERIVED, proof_key: str = PAIR_KEY) -> dict:
        stamp = str(int(time.time() * 1000) if time_ms is None else time_ms)
        nonce = nonce or secrets.token_hex(16)
        self.last_nonce = nonce
        message = "handoff-req\n%s\n%s\n%s\n%s\n%s" % (method, path, stamp, nonce, sha(body))
        proof = hmac.new(proof_key.encode(), nonce.encode(), hashlib.sha256).hexdigest()
        return {"X-Handoff-Time": stamp, "X-Handoff-Nonce": nonce, "X-Handoff-Sig": mac(key, message),
                "X-Handoff-Proof": proof, "Content-Length": str(len(body))}

    def call(self, route: str, payload: dict | bytes | None = None, *, extra: dict | None = None, **kw) -> Reply:
        path = "/api/handoff/" + route
        body = payload if isinstance(payload, bytes) else json.dumps(payload or {}).encode("utf-8")
        headers = self.signed_headers(path, body, **kw)
        headers.update(extra or {})
        return self.raw("POST", path, body, headers)

    def open(self, **kw) -> Reply:
        reply = self.call("open", {}, **kw)
        if reply.status == 200:
            self.session = reply.json()["session"]
        return reply

    def chunk(self, name: str, offset: int, length: int, **kw) -> Reply:
        return self.call("chunk", {"session": self.session, "name": name, "offset": offset, "length": length}, **kw)

    def finish(self, files: list[dict], **kw) -> Reply:
        digest = sha(json.dumps(sorted(files, key=lambda f: f["name"]), sort_keys=True, separators=(",", ":"),
                                ensure_ascii=False).encode("utf-8"))
        return self.call("finish", {"session": self.session, "manifest_sha256": digest, "count": len(files)}, **kw)

    def fetch(self, name: str, size: int) -> bytes:
        out = b""
        while len(out) < size:
            reply = self.chunk(name, len(out), MiB)
            assert reply.status == 200, reply.body
            out += reply.body
        return out

    def verify(self, path: str, reply: Reply, nonce: str | None = None) -> bool:
        """Vrai si la réponse porte une signature `handoff-resp` valable (clé dérivée)."""
        message = "handoff-resp\n%s\n%s\n%d\n%s" % (path, nonce or self.last_nonce, reply.status, sha(reply.body))
        offered = reply.header("X-Handoff-Sig") or ""
        return hmac.compare_digest(offered, mac(DERIVED, message))


def move_ns(path: Path, delta_ns: int) -> None:
    info = path.stat()
    os.utime(path, ns=(info.st_atime_ns, info.st_mtime_ns + delta_ns))
