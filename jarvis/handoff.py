"""Passation des données de Termux vers le serveur intégré, côté serveur Termux (notes internes).

Trois routes POST signées (`/api/handoff/open`, `chunk`, `finish`), une session par vie du processus, toutes les autres
routes gelées pendant la copie, arrêt à la fin. Rien n'est écrit dans le dossier de données ; le secret du pont et la clé
d'appairage sont lus en lecture seule. Une requête non valable rend False : le chemin normal répond 401 comme sans clé.
Journal : nombres et verdicts seulement, jamais un nom du journal personnel, une valeur, un chemin ni une exception."""
import hmac
import json
import logging
import secrets
import threading
import time
from pathlib import Path

from . import handoff_files as hf
from . import lifecycle, pc_call, runtime
from .handoff_auth import PREFIX, derive_key, precheck, request_sig, response_sig   # noqa: F401  (réexportés : tests)
from .handoff_auth import load_keys as _load_keys

log = logging.getLogger("jarvis.handoff")

CHUNK_MAX = 1024 * 1024
WINDOW_MS = 10_000
MAX_FAILURES = 5
SETTLE_S = 2.0          # attente après `stop.set()` : les fils d'arrière-plan s'arrêtent
IDLE_S = 60.0
TOTAL_S = 600.0
GUARD_TICK_S = 0.5
GRACE_S = 5.0           # le gardien n'arrête lui-même qu'après cette grâce, si l'arrêt normal n'a pas été demandé
_JSON = "application/json; charset=utf-8"
_lock = threading.RLock()


def _monotonic() -> float:
    return time.monotonic()


def _now_ms() -> int:
    return int(time.time() * 1000)


class _State:
    def __init__(self):
        self.armed, self.stop, self.directory = False, None, None
        self.failures, self.closed, self.nonces = 0, False, {}
        self.frozen, self.opened, self.ended, self.dead = False, False, False, False
        self.stop_requested, self.session, self.manifest = False, "", None
        self.opened_at, self.touched, self.ended_at, self.inflight = 0.0, 0.0, 0.0, 0
        self.wake = threading.Event()


_S = _State()


def reset() -> None:
    """Oublie tout (tests) : l'ancien fil gardien se retire, l'état repart à zéro."""
    global _S
    old, _S = _S, _State()
    old.dead = True
    old.wake.set()


def arm(stop: threading.Event, directory) -> None:
    """Appelé par `serve()` : l'événement `stop` à lever à l'open et le dossier de données. Aucun fil, aucune lecture."""
    _S.stop, _S.directory, _S.armed = stop, Path(directory), True


def _send(handler, status: int, body: bytes, kind: str, extra: tuple = ()) -> None:
    handler.send_response(status)
    for name, value in (("Content-Type", kind), ("Content-Length", str(len(body))), ("Cache-Control", "no-store"),
                        ("X-Content-Type-Options", "nosniff"), *extra):
        handler.send_header(name, value)
    handler.end_headers()
    handler.wfile.write(body)
    handler.wfile.flush()


def _frozen_reply(handler, close: bool) -> None:
    """503 « passation en cours » ; pour un POST : corps non lu, connexion fermée."""
    handler.close_connection = handler.close_connection or close
    _send(handler, 503, b'{"error": "passation en cours"}', _JSON, (("Connection", "close"),) if close else ())


def frozen(handler) -> bool:
    """Crochet de `do_GET` : 503 sur toute route une fois gelé."""
    if not _S.frozen:
        return False
    _frozen_reply(handler, False)
    return True


def _reply(handler, key: str, nonce: str, status: int, body: bytes, kind: str) -> None:
    _send(handler, status, body, kind, (("X-Handoff-Sig", response_sig(key, handler.path, nonce, status, body)),))


def _err(status: int, code: str) -> tuple:
    return status, json.dumps({"error": code}).encode("utf-8"), _JSON


def _precheck(handler) -> dict | None:
    return precheck(handler, _ROUTES)


def _count_failure(state: _State) -> None:
    """Échec compté et journalisé (nombre seulement) ; 5 échecs ferment la route AVANT l'ouverture (cahier § 7)."""
    with _lock:
        state.failures += 1
        state.closed = state.closed or state.failures >= MAX_FAILURES
        count = state.failures
    log.info("passation : échec d'authentification, %d", count)


def _authentic(state: _State, values: dict, path: str, body: bytes, keys: tuple) -> bool:
    """Signature et preuve en temps constant, hors verrou ; puis, dans UNE seule section, horloge, nonce jamais vu et
    inscription : deux requêtes identiques en parallèle ne passent pas toutes les deux."""
    stamp, nonce = values["X-Handoff-Time"], values["X-Handoff-Nonce"]
    expected = request_sig(derive_key(keys[0]), "POST", path, stamp, nonce, body)
    proof = pc_call.hello_proof(keys[1], nonce) or ""
    valid = hmac.compare_digest(values["X-Handoff-Sig"], expected)
    valid = hmac.compare_digest(values["X-Handoff-Proof"], proof) and valid
    with _lock:
        now = _now_ms()
        if not valid or abs(now - int(stamp)) > WINDOW_MS or nonce in state.nonces:
            _count_failure(state)
            return False
        state.nonces = {n: t for n, t in state.nonces.items() if t >= now - 2 * WINDOW_MS}
        state.nonces[nonce] = int(stamp)
    return True


def _mark_end(state: _State, reason: str) -> None:
    """Fin de session : le processus reste gelé jusqu'à l'arrêt, même si la session n'avait jamais été ouverte."""
    with _lock:
        if state.ended:
            return
        state.ended, state.frozen, state.ended_at = True, True, _monotonic()
    log.info("passation : finie" if reason == "finie" else "passation : fin (%s)" % reason)


def _request_stop(state: _State) -> None:
    """Arrêt du processus, demandé une seule fois ; jamais de dégel ensuite."""
    with _lock:
        if state.stop_requested or state.dead:
            return
        state.stop_requested = True
    lifecycle.stop_with_ceiling("passation")


def _verdict(state: _State) -> str | None:
    with _lock:
        if state.ended or state.dead:
            return None
        now = _monotonic()
        if now - state.opened_at > TOTAL_S:
            return "delai"
        return "inactivite" if state.inflight == 0 and now - state.touched > IDLE_S else None


def _guard(state: _State) -> None:
    """Fil démon créé à l'open : 60 s sans requête (hors traitement) ou 10 min au total."""
    while not state.wake.wait(GUARD_TICK_S):
        reason = _verdict(state)
        if reason is not None:
            _mark_end(state, reason)
            _request_stop(state)
            return
        if state.ended and _backstop(state):
            return


def _backstop(state: _State) -> bool:
    """Session finie : l'arrêt normal part après la réponse. S'il n'est pas demandé après la grâce (et sans requête en
    cours), le gardien le demande. Vrai = le gardien n'a plus rien à faire."""
    if state.stop_requested:
        return True
    with _lock:
        late = state.inflight == 0 and _monotonic() - state.ended_at > GRACE_S
    if late:
        _request_stop(state)
    return late


def _fail(state: _State, code: str) -> tuple:
    _mark_end(state, code)
    return _err(409, code)


def _session_refusal(state: _State) -> tuple | None:
    if not state.opened or state.ended or state.manifest is None:
        return _err(409, "session")
    if _monotonic() - state.opened_at > TOTAL_S:
        return _fail(state, "delai")
    return None


def _parse(body: bytes, schema: dict) -> dict | None:
    """Objet JSON aux clés EXACTES du schéma, types stricts (un booléen n'est pas un entier)."""
    try:
        data = json.loads(body.decode("utf-8"))
    except ValueError:
        return None
    if not isinstance(data, dict) or set(data) != set(schema):
        return None
    return data if all(type(data[name]) is kind for name, kind in schema.items()) else None


def _same_session(state: _State, offered: str) -> bool:
    return hmac.compare_digest(offered.encode("utf-8"), state.session.encode("utf-8"))


def _busy(handler) -> bool:
    agent, desk = getattr(handler, "agent", None), getattr(handler, "listen_desk", None)
    working = agent is not None and (agent.busy or agent.awaiting_confirmation)
    queued = getattr(agent, "queue_size", 0)   # demandes en file derrière la demande en cours, si l'agent le dit
    return bool(working or (isinstance(queued, int) and queued > 0) or (desk is not None and desk.is_open()))


def _freeze(state: _State, handler) -> str | None:
    """Sous verrou : geler, relire « occupé », dégeler si occupé (ou si l'agent ne répond pas : dans le doute, on
    n'ouvre pas). None = session ouverte, sinon le code du refus."""
    with _lock:
        if state.opened or state.ended or state.stop_requested:
            return "session"
        state.frozen = True
        try:
            occupied = _busy(handler)
        except Exception:
            occupied = True
        if occupied:
            state.frozen = False
            return "occupe"
        state.opened, state.session = True, secrets.token_hex(16)
        state.opened_at = state.touched = _monotonic()
    return None


def _manifest(state: _State) -> hf.Manifest | tuple:
    """Configuration relue APRÈS l'attente (un réglage en cours d'écriture a eu le temps de finir), puis manifeste."""
    try:
        snapshot = hf.read_config(state.directory)
    except (OSError, ValueError):
        return _fail(state, "config")
    try:
        return hf.build(state.directory, snapshot)
    except hf.Ceiling:
        return _fail(state, "plafond")
    except hf.Changed:
        return _fail(state, "change")
    except OSError:
        return _fail(state, "lecture")


def _open(handler, state: _State, body: bytes) -> tuple:
    if state.opened or state.ended or state.stop_requested:
        return _err(409, "session")
    if _busy(handler):
        return _err(409, "occupe")
    try:
        hf.read_config(state.directory)   # lisibilité seulement (arbitrage 11) : la lecture utile vient après l'attente
    except (OSError, ValueError):
        return _err(409, "config")
    refused = _freeze(state, handler)
    if refused:
        return _err(409, refused)
    state.stop.set()
    threading.Thread(target=_guard, args=(state,), name="jarvis-handoff-guard", daemon=True).start()
    log.info("passation : ouverte")
    time.sleep(SETTLE_S)
    if _busy(handler):   # occupé après l'attente : `stop` est déjà levé, la session finit et le processus s'arrête
        return _fail(state, "occupe")
    manifest = _manifest(state)
    if isinstance(manifest, tuple):
        return manifest
    state.manifest = manifest
    for line in hf.describe(manifest):
        log.info("passation : %s", line)
    payload = {"session": state.session, "expires": max(0, int(TOTAL_S - (_monotonic() - state.opened_at))),
               "files": manifest.files, "ignored": manifest.ignored, "total": manifest.total, "google": manifest.google}
    return 200, json.dumps(payload).encode("utf-8"), _JSON


def _chunk(handler, state: _State, body: bytes) -> tuple:
    refused = _session_refusal(state)
    if refused:
        return refused
    request = _parse(body, {"session": str, "name": str, "offset": int, "length": int})
    if request is None or not _same_session(state, request["session"]):
        return _err(400, "requete")
    name, offset, length = request["name"], request["offset"], request["length"]
    manifest, record = state.manifest, state.manifest.records.get(request["name"])
    size = len(manifest.snapshot.data) if name == hf.CONFIG_NAME else getattr(record, "size", None)
    if size is None or not 0 < length <= CHUNK_MAX or not 0 <= offset < size:
        return _err(400, "requete")
    try:
        if name == hf.CONFIG_NAME:   # servie depuis la mémoire figée ; l'original est revérifié
            hf.check_unchanged(str(state.directory / hf.CONFIG_NAME), manifest.snapshot.key)
            data = manifest.snapshot.data[offset:offset + length]
        else:
            data = hf.read_range(record, offset, length)
    except (hf.Changed, OSError):
        return _fail(state, "change")
    return 200, data, "application/octet-stream"


def _recheck(state: _State) -> None:
    """Nouveau `lstat` de tout et liste blanche refaite : mêmes noms exigés (fichier apparu = changement)."""
    manifest = state.manifest
    for record in manifest.records.values():
        hf.check_unchanged(record.path, (record.size, record.mtime_ns, record.ino))
    hf.check_unchanged(str(state.directory / hf.CONFIG_NAME), manifest.snapshot.key)
    if sorted(e.name for e in hf.scan(state.directory).entries) != sorted(manifest.records):
        raise hf.Changed("noms")


def _finish(handler, state: _State, body: bytes) -> tuple:
    refused = _session_refusal(state)
    if refused:
        return refused
    request = _parse(body, {"session": str, "manifest_sha256": str, "count": int})
    if request is None or not _same_session(state, request["session"]):
        return _err(400, "requete")
    files = state.manifest.files
    if not hmac.compare_digest(request["manifest_sha256"].encode("utf-8"), hf.manifest_digest(files).encode("ascii")) \
            or request["count"] != len(files):
        return _fail(state, "empreinte")
    try:
        _recheck(state)
    except (hf.Changed, hf.Ceiling, OSError):
        return _fail(state, "change")
    _mark_end(state, "finie")
    return 200, json.dumps({"ok": True, "count": len(files)}).encode("utf-8"), _JSON


_ROUTES = {"open": _open, "chunk": _chunk, "finish": _finish}


def _serve(handler, state: _State, values: dict, body: bytes, key: str) -> None:
    with _lock:
        state.inflight += 1
        state.touched = _monotonic()
    try:
        try:
            status, payload, kind = _ROUTES[handler.path[len(PREFIX):]](handler, state, body)
        except Exception:   # jamais de texte d'exception au journal : une panne met fin à la session
            log.info("passation : erreur interne")
            status, payload, kind = _fail(state, "lecture")
        _reply(handler, key, values["X-Handoff-Nonce"], status, payload, kind)
    finally:
        with _lock:
            state.inflight -= 1
            state.touched = _monotonic()
        if state.ended:
            _request_stop(state)   # APRÈS l'envoi complet de la réponse, ou après son échec (client parti)


def _try_serve(handler, state: _State) -> bool:
    """Les échecs d'une session OUVERTE sont comptés mais ne ferment rien : l'app authentifiée reste servie (§ 7)."""
    if (state.closed and not state.opened) or (values := _precheck(handler)) is None:
        return False
    keys = _load_keys(state.directory)
    if keys is None:
        return False
    body = handler.rfile.read(int(values["Content-Length"]))
    if len(body) != int(values["Content-Length"]) or not _authentic(state, values, handler.path, body, keys):
        return False
    _serve(handler, state, values, body, derive_key(keys[0]))
    return True


def handle(handler) -> bool:
    """Crochet de `do_POST`. True = réponse envoyée ; False = chemin normal (401 comme sans clé)."""
    state = _S
    if not state.armed or runtime.server_host() != runtime.HOST_TERMUX:
        return False
    was_frozen = state.frozen
    if _try_serve(handler, state):
        return True
    if was_frozen or state.frozen:
        _frozen_reply(handler, True)
        return True
    return False
