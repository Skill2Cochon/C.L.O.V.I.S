"""Connexion au compte Google (lot L6, 1.48) : OAuth 2.0 code + PKCE, client « Desktop app », bibliothèque standard seule.

Le client (identifiant et secret) est collé par l'utilisateur dans la page. Le navigateur du téléphone ouvre l'adresse
de consentement ; Google renvoie vers `http://127.0.0.1:<port libre>/oauth`, servi par un écouteur temporaire de ce
module (fermé après le premier retour valable ou 600 s). Cet écouteur n'a pas la clé d'appairage : il est protégé par
`state` (aléatoire, comparé en temps constant) et par PKCE S256.

Fichier `~/.clovis/google.json` (600, écriture atomique) : écrit SEULEMENT par ce module (y compris la partie `gmail`,
par `save_gmail_state`). Jetons et secret : jamais dans un journal, jamais rendus par `status()`. Client intégré
(1.49, `google_client`) : le fichier garde l'identifiant et `client_source = "builtin"`, jamais le secret ; le secret
est relu dans le code à chaque échange (un secret changé dans le code atteint donc un compte déjà relié).

Tous les appels réseau passent par `fetch` (injectable) ; seuls quatre hôtes sont permis. Aucun test ne fait de requête.
Journal : codes et nombres seulement.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import logging
import re
import secrets
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Callable

from . import privacy

log = logging.getLogger("clovis.google")

FILE_NAME = "google.json"
# 1.51 / 2.0 : portées par service et classification Google OAuth (Non sensible / Sensible / Restreint).
# `VERIFIED_SERVICES` regroupe les portées Non sensibles + Sensibles (validation Google gratuite, sans audit CASA)
# permettant de supprimer l'écran « Application non vérifiée / À vos risques et périls ».
SCOPES_BY_SERVICE: dict[str, tuple[str, ...]] = {
    "gmail": ("https://www.googleapis.com/auth/gmail.modify",),
    "calendar": ("https://www.googleapis.com/auth/calendar.events",),
    "tasks": ("https://www.googleapis.com/auth/tasks",),
    "drive": ("https://www.googleapis.com/auth/drive.readonly",),
    "drivefile": ("https://www.googleapis.com/auth/drive.file",),   # 19.5 / 2.0 : topos, Docs & Sheets de Clovis (Non sensible)
    "profile": ("openid", "https://www.googleapis.com/auth/userinfo.email", "https://www.googleapis.com/auth/userinfo.profile"),
    "contacts": ("https://www.googleapis.com/auth/contacts.readonly",),
    "youtube": ("https://www.googleapis.com/auth/youtube.readonly",),
    "calendar_list": ("https://www.googleapis.com/auth/calendar.readonly",),
}
SCOPE_TIERS: dict[str, str] = {
    "profile": "non_sensitive",
    "drivefile": "non_sensitive",
    "calendar": "sensitive",
    "calendar_list": "sensitive",
    "tasks": "sensitive",
    "contacts": "sensitive",
    "youtube": "sensitive",
    "gmail": "restricted",
    "drive": "restricted",
}
INITIAL_SERVICES: tuple[str, ...] = ("profile",)
SERVICE_GROUPS: dict[str, tuple[str, ...]] = {"agenda": ("calendar", "calendar_list")}
BASE_SERVICES: tuple[str, ...] = ("gmail", "calendar", "tasks")
# Google interdit de demander `drive.file` et `youtube.readonly` dans une même requête OAuth
# (« scopes that cannot be requested together ») : YouTube s'ajoute séparément avec un jeton isolé.
VERIFIED_SERVICES: tuple[str, ...] = ("profile", "calendar", "calendar_list", "tasks", "drivefile", "contacts")
ISOLATED_EXTRA_SERVICES: frozenset[str] = frozenset({"youtube", "gmail"})
EXTRA_SERVICES: tuple[str, ...] = (
    "gmail", "calendar", "calendar_list", "agenda", "tasks",
    "drive", "drivefile", "profile", "contacts", "youtube",
)
SCOPES: tuple[str, ...] = tuple(scope for service in BASE_SERVICES for scope in SCOPES_BY_SERVICE[service])   # INCHANGÉ
VERIFIED_SCOPES: tuple[str, ...] = tuple(scope for service in VERIFIED_SERVICES for scope in SCOPES_BY_SERVICE[service])
KNOWN_SCOPES: tuple[str, ...] = tuple(scope for scopes in SCOPES_BY_SERVICE.values() for scope in scopes)


def expand_service(service: str) -> tuple[str, ...]:
    """Développe un nom de service ou de groupe modulaire (ex. `agenda` -> `calendar` + `calendar_list`)."""
    if service in SERVICE_GROUPS:
        return SERVICE_GROUPS[service]
    return (service,) if service in SCOPES_BY_SERVICE else ()
ALLOWED_HOSTS = frozenset({
    "accounts.google.com", "oauth2.googleapis.com", "openidconnect.googleapis.com",
    "gmail.googleapis.com", "www.googleapis.com", "tasks.googleapis.com",
    "people.googleapis.com", "docs.googleapis.com", "sheets.googleapis.com", "youtube.googleapis.com",
})   # 1.62 : Tasks ; 2.0 : OpenID userinfo, People/Contacts, Docs, Sheets, YouTube
AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
TOKEN_URL = "https://oauth2.googleapis.com/token"
REVOKE_URL = "https://oauth2.googleapis.com/revoke"
PENDING_S = 600
REFRESH_MARGIN_S = 60
HTTP_TIMEOUT_S = 15.0
CLIENT_ID_RE = re.compile(r"^[0-9]{6,20}-[a-z0-9]{8,64}\.apps\.googleusercontent\.com$")
CLIENT_SECRET_RE = re.compile(r"^[\x21-\x7e]{0,100}$")
ERROR_FIELD_RE = re.compile(r"^[a-z_]{1,40}$")
QUOTA_REASONS =("ratelimitexceeded", "userratelimitexceeded", "quotaexceeded", "dailylimitexceeded")
API_OFF_REASONS = ("accessnotconfigured", "service_disabled")
SCOPE_REASONS = ("insufficientpermissions", "access_token_scope_insufficient", "insufficient authentication scopes")
DEAD_RETRY_S = 300       # jeton révoqué : pas de nouvel appel au point d'échange avant ce délai (même jeton)
RETRY_PAUSE_S = 1.0      # une lecture (GET) en 429 ou 5xx est retentée une fois après cette pause
RETRY_STATUSES = (429, 500, 502, 503, 504)
OK_PAGE = "<!doctype html><meta charset=utf-8><title>Clovis</title><p>Compte relié. Revenez dans Clovis.</p>"
KO_PAGE = "<!doctype html><meta charset=utf-8><title>Clovis</title><p>Connexion refusée.</p>"

Fetch = Callable[[str, str, "dict[str, str]", "bytes | None", float], "tuple[int, bytes]"]


class GoogleError(Exception):
    """Échec d'un appel Google ; `code` vaut not_connected, bad_client, denied, state, exchange, revoked, network, quota, http_<n>."""

    def __init__(self, code: str, detail: str = "") -> None:
        super().__init__(code)
        self.code = code
        self.detail = detail   # champ « error » rendu par Google (40 caractères [a-z_] au plus) ; jamais error_description


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):   # noqa: D102
        return None   # urllib lève alors HTTPError (30x), rendu comme (statut, corps)


_OPENER = urllib.request.build_opener(_NoRedirect)


def http_fetch(method: str, url: str, headers: dict[str, str], body: bytes | None, timeout: float) -> tuple[int, bytes]:
    """Appel HTTPS réel (urllib). Hôte hors liste : refus. Une erreur HTTP rend (statut, corps) ; une panne réseau lève OSError."""
    if (urllib.parse.urlsplit(url).hostname or "") not in ALLOWED_HOSTS or not url.startswith("https://"):
        raise OSError("hôte non permis")
    request = urllib.request.Request(url, data=body, headers=headers, method=method)
    try:
        # aucune redirection suivie : le 30x est rendu tel quel (le jeton `Authorization` ne quitte jamais l'hôte permis)
        with _OPENER.open(request, timeout=timeout) as response:  # noqa: S310 (hôte contrôlé ci-dessus)
            return response.status, response.read()
    except urllib.error.HTTPError as error:
        try:
            return error.code, error.read()
        finally:
            error.close()


def _b64url(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode("ascii")


def _lifetime(value: object) -> int:
    """Durée de vie d'un jeton d'accès en secondes ; toute valeur absente, non numérique ou non positive vaut 3600."""
    try:
        seconds = int(value) if value is not None and not isinstance(value, bool) else 3600
    except (TypeError, ValueError, OverflowError):
        return 3600
    return seconds if seconds > 0 else 3600


def _json(body: bytes) -> dict:
    try:
        value = json.loads(body.decode("utf-8")) if body else {}
    except (ValueError, UnicodeDecodeError):
        return {}
    return value if isinstance(value, dict) else {}


def _google_error_field(tokens: dict) -> str:
    """Champ « error » d'une réponse du point d'échange, borné à 40 caractères [a-z_] ; « unknown » s'il a une autre forme."""
    value = tokens.get("error")
    if not isinstance(value, str) or not value:
        return ""
    value = value[:40]
    return value if ERROR_FIELD_RE.fullmatch(value) else "unknown"


def _error_code(status: int, body: bytes) -> str:
    """Code §L6 d'une réponse d'erreur de l'API. Un 403 se lit à sa raison (jamais à son message) : `api_coupee` (API non
    activée dans le projet), `portee` (accès non accordé), `quota`, sinon `http_403` (refus). Le code seul sort d'ici."""
    if status == 429:
        return "quota"
    if status == 403:
        text = body.decode("utf-8", "replace").lower()
        if any(reason in text for reason in API_OFF_REASONS):
            return "api_coupee"
        if any(reason in text for reason in SCOPE_REASONS):
            return "portee"
        if any(reason in text for reason in QUOTA_REASONS):
            return "quota"
    return f"http_{status}"


class GoogleAuth:
    """État de la connexion Google : fichier privé, connexion en cours, jetons d'accès."""

    def __init__(self, path: Path, fetch: Fetch = http_fetch, clock: Callable[[], float] = time.time,
                 builtin: Callable[[], "tuple[str, str] | None"] | None = None) -> None:
        self.path = Path(path)
        self.fetch = fetch
        self.clock = clock
        self._builtin = builtin   # client intégré courant (identifiant, secret) ou None ; lu à chaque rafraîchissement
        self._lock = threading.RLock()
        self._refresh_lock = threading.Lock()
        self._pending: dict | None = None
        self._server: ThreadingHTTPServer | None = None
        self._timer: threading.Timer | None = None
        self._error = ""
        self._dead: "tuple[str, float, str] | None" = None   # (jeton de rafraîchissement refusé, heure, code), en mémoire seulement
        self._expired_state = ""   # state de la dernière attente expirée (un retour tardif rend « expired » une fois)
        self._expired_extra = ""   # service de cette attente expirée si c'était un consentement supplémentaire
        self._extra_error = ""   # 1.51 : échec du dernier consentement supplémentaire (jamais `_error` : Gmail reste relié)
        self._last_noise = float("-inf")   # dernier journal d'un retour sans attente (une ligne par minute au plus)

    # ------------------------------------------------------------------ fichier
    def _load(self) -> dict:
        try:
            value = json.loads(self.path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return {}
        return value if isinstance(value, dict) else {}

    def _save(self, data: dict) -> None:
        privacy.write_atomic(self.path, json.dumps(data, ensure_ascii=False))

    # ------------------------------------------------------------------ état
    def connected(self) -> bool:
        return bool(self._load().get("refresh_token"))

    def needs_relink(self) -> bool:
        """Vrai si le jeton relié a été refusé par Google (accès retiré ou client refusé) : une nouvelle connexion est permise."""
        dead = self._dead
        return bool(dead and dead[2] in ("revoked", "bad_client") and dead[0] == self._load().get("refresh_token"))

    def _pending_alive(self) -> bool:
        return self._pending is not None and self.clock() < self._pending["expires"]

    def _extra_alive(self) -> str:
        """Service d'un consentement supplémentaire en attente (« drive »), sinon ""."""
        return str(self._pending.get("extra") or "") if self._pending_alive() else ""

    def services(self) -> dict[str, bool]:
        """Services dont la portée est accordée (le compte doit être relié)."""
        data = self._load()
        scopes = data.get("scopes") if isinstance(data.get("scopes"), list) else []
        linked = bool(data.get("refresh_token"))
        return {name: linked and all(scope in scopes for scope in needed) for name, needed in SCOPES_BY_SERVICE.items()}

    @staticmethod
    def _isolated_held_scopes(data: dict) -> set[str]:
        """Portées des services isolés effectivement tenues via un jeton dédié dans `extra_tokens`."""
        extra_tokens = data.get("extra_tokens") if isinstance(data.get("extra_tokens"), dict) else {}
        return {
            s
            for name in ISOLATED_EXTRA_SERVICES
            if isinstance(extra_tokens.get(name), dict) and extra_tokens[name].get("refresh_token")
            for s in SCOPES_BY_SERVICE.get(name, ())
        }

    def drop_scope(self, service: str) -> None:
        """Oublie les portées d'un service refusées par Google (accès retiré chez lui). Les autres portées et le jeton
        restent : Gmail, Agenda et Tâches continuent."""
        with self._lock:
            data = self._load()
            scopes = data.get("scopes") if isinstance(data.get("scopes"), list) else []
            left = [s for s in scopes if s not in SCOPES_BY_SERVICE.get(service, ())]
            extra_tokens = data.get("extra_tokens")
            dropped_token = isinstance(extra_tokens, dict) and extra_tokens.pop(service, None) is not None
            if left != scopes or dropped_token:
                data["scopes"] = left
                self._save(data)
                log.warning("google : accès %s retiré chez Google", service)

    def has_scope(self, service: str) -> bool:
        with self._lock:
            return bool(self.services().get(service, False))

    def status(self) -> dict:
        with self._lock:
            data = self._load()
            scopes = data.get("scopes") if isinstance(data.get("scopes"), list) else []
            since = data.get("connected_at")
            return {
                "connected": bool(data.get("refresh_token")),
                "client_set": bool(data.get("client_id")),
                "pending": self._pending_alive() and not self._extra_alive(),
                "scopes": [s for s in scopes if isinstance(s, str)],
                "since": since if isinstance(since, int) else 0,
                "error": self._error,
                "relink": self.needs_relink(),
                "services": self.services(),
                "extra_pending": self._extra_alive(),
                "extra_error": self._extra_error,
            }

    def gmail_state(self) -> dict:
        with self._lock:
            state = self._load().get("gmail")
            return dict(state) if isinstance(state, dict) else {}

    def save_gmail_state(self, state: dict) -> None:
        with self._lock:
            data = self._load()
            if not data.get("refresh_token"):
                raise GoogleError("not_connected")
            data["gmail"] = dict(state)
            self._save(data)

    # ------------------------------------------------------------------ connexion
    def _client_fields(self, client_id: str, client_secret: str, builtin: bool, scheme: bool = False) -> dict:
        """Ce que le fichier garde du client : l'intégré n'y laisse jamais son secret (relu dans le code)."""
        if builtin:
            fields = {"client_id": client_id, "client_source": "builtin"}
            if scheme:
                fields["redirect_mode"] = "scheme"
            return fields
        return {"client_id": client_id, "client_secret": client_secret, "client_source": "colle"}

    @staticmethod
    def _store_client(data: dict, fields: dict) -> None:
        data.pop("client_secret", None)
        data.pop("redirect_mode", None)
        data.update(fields)

    def _refresh_secret(self, data: dict) -> str:
        """Secret du rafraîchissement : celui du code pour un client intégré (s'il a le même identifiant), sinon le fichier."""
        if data.get("client_source") == "builtin":
            if data.get("redirect_mode") == "scheme":
                return ""   # client Android : aucun secret, jamais envoyé
            current = None
            if self._builtin is not None:
                try:
                    current = self._builtin()
                except Exception as error:  # noqa: BLE001
                    log.warning("google : client intégré illisible (%s)", type(error).__name__)
            if current and current[0] == data.get("client_id"):
                return current[1]
            return ""
        return str(data.get("client_secret") or "")

    def begin(self, client_id: str, client_secret: str, builtin: bool = False, redirect: str | None = None,
              services: tuple[str, ...] | None = None) -> dict:
        """Démarre une connexion. `redirect` (URI à schéma personnalisé, client intégré Android) : aucun écouteur loopback
        n'est ouvert, aucun secret n'est gardé ni envoyé ; le retour arrive par `callback`. Sans `redirect` : loopback (1.49).
        `services` (2.0) : permet de ne demander que des services précis (ex. `VERIFIED_SERVICES` sans audit CASA)."""
        if not isinstance(client_id, str) or not CLIENT_ID_RE.match(client_id):
            raise GoogleError("bad_client")
        if not isinstance(client_secret, str) or not CLIENT_SECRET_RE.match(client_secret):
            raise GoogleError("bad_client")
        scheme = redirect is not None
        if scheme and not isinstance(redirect, str):
            raise GoogleError("bad_client")
        if services is not None:
            if not services or any(s not in SCOPES_BY_SERVICE for s in services):
                raise GoogleError("bad_client")
            wanted_scopes = tuple(scope for s in services for scope in SCOPES_BY_SERVICE[s])
        else:
            wanted_scopes = SCOPES
        with self._lock:
            if self.connected() and not self.needs_relink():
                raise GoogleError("deja")
            self._close_listener()
            self._expired_state = ""
            verifier = secrets.token_urlsafe(64)
            state = secrets.token_urlsafe(32)
            if scheme:
                self._start_timer()
                client_secret, port_note = "", "retour par schéma"
            else:
                server = self._open_listener()
                port = server.server_address[1]
                redirect = f"http://127.0.0.1:{port}/oauth"
                port_note = f"port {port}"
            self._pending = {
                "state": state, "verifier": verifier, "client_id": client_id, "client_secret": client_secret,
                "redirect": redirect, "expires": self.clock() + PENDING_S, "builtin": bool(builtin), "scheme": scheme,
                "state_logged": False,
            }
            data = self._load()
            data["version"] = 1
            self._store_client(data, self._client_fields(client_id, client_secret, bool(builtin), scheme and bool(builtin)))
            self._save(data)
            self._error = ""
            query = urllib.parse.urlencode({
                "client_id": client_id, "redirect_uri": redirect, "response_type": "code", "scope": " ".join(wanted_scopes),
                "state": state, "code_challenge": _b64url(hashlib.sha256(verifier.encode("ascii")).digest()),
                "code_challenge_method": "S256", "access_type": "offline", "prompt": "consent",
            })
            log.info("google : connexion commencée (%s)", port_note)
            return {"auth_url": f"{AUTH_URL}?{query}", "expires_s": PENDING_S}

    def begin_extra(self, service: str, client_id: str, redirect: str | None = None,
                    client_secret: str = "") -> dict:
        """1.51 / 2.14 : consentement supplémentaire pour un compte déjà relié (client intégré « scheme » ou collé
        « loopback »). Supporte les services unitaires et les groupes (`agenda`)."""
        if service not in EXTRA_SERVICES:
            raise GoogleError("bad_client")
        if not isinstance(client_id, str) or not CLIENT_ID_RE.match(client_id):
            raise GoogleError("bad_client")
        if not isinstance(client_secret, str) or not CLIENT_SECRET_RE.match(client_secret):
            raise GoogleError("bad_client")
        scheme = redirect is not None
        if scheme and not isinstance(redirect, str):
            raise GoogleError("bad_client")
        with self._lock:
            data = self._load()
            if not data.get("refresh_token"):
                raise GoogleError("not_connected")
            if data.get("client_id") != client_id:
                raise GoogleError("bad_client")
            if scheme:
                if data.get("client_source") != "builtin" or data.get("redirect_mode") != "scheme" or not redirect:
                    raise GoogleError("bad_client")
            self._close_listener()
            self._expired_state = self._expired_extra = ""
            verifier = secrets.token_urlsafe(64)
            state = secrets.token_urlsafe(32)
            if scheme:
                self._start_timer()
                used_redirect = redirect
                used_secret = ""
            else:
                server = self._open_listener()
                port = server.server_address[1]
                used_redirect = f"http://127.0.0.1:{port}/oauth"
                used_secret = client_secret or self._refresh_secret(data)
            self._pending = {
                "state": state, "verifier": verifier, "client_id": client_id, "client_secret": used_secret,
                "redirect": used_redirect, "expires": self.clock() + PENDING_S,
                "builtin": data.get("client_source") == "builtin", "scheme": scheme, "state_logged": False,
                "extra": service,
            }
            self._extra_error = ""
            targets = expand_service(service)
            wanted_new = [scope for target in targets for scope in SCOPES_BY_SERVICE[target]]
            isolated = service in ISOLATED_EXTRA_SERVICES
            isolated_held = self._isolated_held_scopes(data)
            existing = [s for s in (data.get("scopes") if isinstance(data.get("scopes"), list) else []) if isinstance(s, str)]
            has_isolated = bool(isolated_held)
            if not isolated and has_isolated:
                # Évite que Google fusionne une portée isolée (ex. youtube.readonly, gmail.modify) via include_granted_scopes.
                wanted: list[str] = [s for s in existing if s not in isolated_held]
                for s in wanted_new:
                    if s not in wanted:
                        wanted.append(s)
                params = {
                    "client_id": client_id, "redirect_uri": used_redirect, "response_type": "code",
                    "scope": " ".join(wanted), "state": state,
                    "code_challenge": _b64url(hashlib.sha256(verifier.encode("ascii")).digest()),
                    "code_challenge_method": "S256", "access_type": "offline", "prompt": "consent",
                }
            else:
                params = {
                    "client_id": client_id, "redirect_uri": used_redirect, "response_type": "code",
                    "scope": " ".join(wanted_new), "state": state,
                    "code_challenge": _b64url(hashlib.sha256(verifier.encode("ascii")).digest()),
                    "code_challenge_method": "S256", "access_type": "offline", "prompt": "consent",
                }
                if not isolated:
                    params["include_granted_scopes"] = "true"
            query = urllib.parse.urlencode(params)
            log.info("google : accès supplémentaire commencé (%s)", service)
            return {"auth_url": f"{AUTH_URL}?{query}", "expires_s": PENDING_S}

    def disconnect_service(self, service: str) -> bool:
        """2.14 : retire localement (et révoque le jeton isolé s'il existe) un connecteur ou groupe sans déconnecter le compte."""
        targets = expand_service(service)
        if not targets:
            return False
        with self._lock:
            data = self._load()
            if not data.get("refresh_token"):
                return False
            scopes = data.get("scopes") if isinstance(data.get("scopes"), list) else []
            to_drop = {s for target in targets for s in SCOPES_BY_SERVICE.get(target, ())}
            extra_tokens = data.get("extra_tokens") if isinstance(data.get("extra_tokens"), dict) else {}
            changed = any(s in to_drop for s in scopes)
            for target in targets:
                entry = extra_tokens.get(target)
                if isinstance(entry, dict):
                    changed = True
                    tok = entry.get("refresh_token") or entry.get("access_token")
                    if tok:
                        try:
                            self.fetch(
                                "POST", REVOKE_URL, {"Content-Type": "application/x-www-form-urlencoded"},
                                urllib.parse.urlencode({"token": tok}).encode("ascii"), HTTP_TIMEOUT_S)
                        except Exception:  # noqa: BLE001
                            pass
            for target in targets:
                self.drop_scope(target)
            return changed

    def _open_listener(self) -> ThreadingHTTPServer:
        auth = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self) -> None:  # noqa: N802 (nom imposé)
                parts = urllib.parse.urlsplit(self.path)
                if parts.path != "/oauth":
                    self._reply(404, KO_PAGE)
                    return
                query = {k: v[0] for k, v in urllib.parse.parse_qs(parts.query).items() if v}
                self._reply(200 if auth.handle_callback(query) else 400, None)

            def _reply(self, status: int, page: str | None) -> None:
                if page is None:
                    page = OK_PAGE if status == 200 else KO_PAGE
                body = page.encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(body)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args: object) -> None:  # aucune ligne : l'adresse porte le code
                return

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        server.daemon_threads = True
        threading.Thread(target=server.serve_forever, name="google-oauth", daemon=True).start()
        self._server = server
        self._start_timer()
        return server

    def _start_timer(self) -> None:
        """Minuteur d'expiration de l'attente (les deux modes de retour)."""
        timer = threading.Timer(PENDING_S, self._expire)
        timer.daemon = True
        timer.start()
        self._timer = timer

    def _expire(self) -> None:
        with self._lock:
            pending = self._pending
            if pending is not None:
                self._pending = None
                self._expired_state = str(pending["state"])
                self._expired_extra = str(pending.get("extra") or "")
                if self._expired_extra:
                    self._refuse_extra(self._expired_extra, "expired")
                else:
                    self._error = "expired"
                    log.warning("google : connexion refusée (expired)")
            self._close_listener()

    def _close_listener(self) -> None:
        server, timer = self._server, self._timer
        self._server = self._timer = None
        if timer is not None:
            timer.cancel()
        if server is not None:
            threading.Thread(target=self._shutdown, args=(server,), daemon=True).start()

    @staticmethod
    def _shutdown(server: ThreadingHTTPServer) -> None:
        try:
            server.shutdown()
            server.server_close()
        except OSError:
            pass

    def handle_callback(self, query: dict[str, str]) -> bool:
        """Retour du navigateur (écouteur loopback). Vrai si le compte est relié. Aucun contenu de la requête n'est journalisé."""
        return self._process(query, precise=False) == ""

    def callback(self, query: dict[str, str]) -> str:
        """Retour par schéma d'URI (POST /api/google/callback). Rend "" si le compte est relié, sinon un code :
        state, denied, exchange, bad_client, network, expired, no_pending. `state` faux : l'attente reste ouverte."""
        return self._process(query, precise=True)

    def _process(self, query: dict[str, str], precise: bool) -> str:
        with self._lock:
            pending = self._pending
            if pending is None:
                if not precise:
                    return self._refuse("state")
                return self._late_return(query)
            if self.clock() >= pending["expires"]:
                if precise:
                    self._pending = None
                    self._expired_state = self._expired_extra = ""
                    self._close_listener()
                if pending.get("extra") and precise:
                    return self._refuse_extra(str(pending["extra"]), "expired")
                return self._refuse("expired" if precise else "state")
            if not hmac.compare_digest(str(query.get("state", "")).encode(), pending["state"].encode()):
                if precise:   # un retour forgé n'écrase pas l'état affiché et ne journalise qu'une fois par attente
                    if not pending["state_logged"]:
                        pending["state_logged"] = True
                        log.warning("google : connexion refusée (state)")
                    return "state"
                return self._refuse("state")  # la connexion reste ouverte : un inconnu ne la ferme pas
            self._pending = None  # un seul essai par connexion
            if pending.get("extra"):
                return self._finish_extra(pending, query)
            if query.get("error") or not query.get("code"):
                self._close_listener()
                return self._refuse("denied")
            try:
                tokens = self._exchange(pending, query["code"])
            except GoogleError as error:
                self._close_listener()
                label = "exchange" if error.code in ("exchange", "bad_client") else error.code
                return self._refuse(error.code, error.detail, label)
            self._close_listener()
            now = int(self.clock())
            data = self._load()
            granted = str(tokens.get("scope", "")).split()
            self._store_client(data, self._client_fields(
                pending["client_id"], pending["client_secret"], bool(pending.get("builtin")),
                bool(pending.get("scheme")) and bool(pending.get("builtin"))))
            data.update({
                "version": 1, "refresh_token": tokens["refresh_token"], "access_token": tokens["access_token"],
                "access_expires": now + _lifetime(tokens.get("expires_in")),
                "scopes": [s for s in granted if s in KNOWN_SCOPES] or list(SCOPES), "connected_at": now,
            })
            data.setdefault("gmail", {})
            self._save(data)
            self._error = ""
            log.info("google : connecté (%d portées)", len(data["scopes"]))
            return ""

    def _finish_extra(self, pending: dict, query: dict[str, str]) -> str:
        """Retour d'un consentement supplémentaire. En cas de refus ou d'échec RIEN n'est effacé : seul `extra_error` change."""
        service = str(pending["extra"])
        isolated = service in ISOLATED_EXTRA_SERVICES
        if query.get("error") or not query.get("code"):
            self._close_listener()
            return self._refuse_extra(service, "denied")
        prior = self._load()
        prior_extra = (prior.get("extra_tokens") or {}).get(service) if isinstance(prior.get("extra_tokens"), dict) else None
        need_refresh = isolated and not (isinstance(prior_extra, dict) and prior_extra.get("refresh_token"))
        try:
            tokens = self._exchange(pending, query["code"], need_refresh=need_refresh)
        except GoogleError as error:
            self._close_listener()
            return self._refuse_extra(service, "exchange" if error.code in ("exchange", "bad_client") else error.code,
                                      error.detail)
        self._close_listener()
        data = self._load()
        if not data.get("refresh_token"):
            return self._refuse_extra(service, "not_connected")
        granted = {s for s in str(tokens.get("scope", "")).split() if s in KNOWN_SCOPES}
        old = data.get("scopes") if isinstance(data.get("scopes"), list) else []
        needed = [scope for target in expand_service(service) for scope in SCOPES_BY_SERVICE[target]]
        if not all(scope in granted for scope in needed):
            return self._refuse_extra(service, "denied")   # case décochée chez Google : l'accès n'a pas été donné
        expires = int(self.clock()) + _lifetime(tokens.get("expires_in"))
        if isolated:
            # Service isolé (ex. YouTube, Gmail) : jeton propre sans jamais écraser le jeton principal.
            data["scopes"] = [s for s in KNOWN_SCOPES if s in granted or s in old]
            extra_tokens = data.get("extra_tokens") if isinstance(data.get("extra_tokens"), dict) else {}
            entry = dict(extra_tokens.get(service)) if isinstance(extra_tokens.get(service), dict) else {}
            entry["access_token"] = tokens["access_token"]
            entry["access_expires"] = expires
            if tokens.get("refresh_token"):
                entry["refresh_token"] = tokens["refresh_token"]
            extra_tokens[service] = entry
            data["extra_tokens"] = extra_tokens
        else:
            isolated_held = self._isolated_held_scopes(data)
            data["scopes"] = [s for s in KNOWN_SCOPES if s in granted or s in isolated_held]
            data["access_token"] = tokens["access_token"]
            data["access_expires"] = expires
            if tokens.get("refresh_token"):
                data["refresh_token"] = tokens["refresh_token"]
        self._save(data)
        self._extra_error = ""
        log.info("google : accès %s accordé", service)
        return ""

    def _refuse_extra(self, service: str, code: str, detail: str = "") -> str:
        self._extra_error = code
        log.warning("google : accès %s refusé (%s%s)", service, code, ", " + detail if detail else "")
        return code

    def _late_return(self, query: dict[str, str]) -> str:
        """Retour par schéma sans attente : « expired » (une fois) si c'est celui de l'attente expirée, sinon « no_pending ».
        N'écrase jamais l'état affiché (`_error`) ; journal « expired » déjà écrit par `_expire`, « no_pending » une fois par minute."""
        expired = self._expired_state
        if expired and hmac.compare_digest(str(query.get("state", "")).encode(), expired.encode()):
            self._expired_state = ""
            if self._expired_extra:
                self._extra_error = "expired"
                self._expired_extra = ""
            else:
                self._error = "expired"
            return "expired"
        now = self.clock()
        if now - self._last_noise >= 60:
            self._last_noise = now
            log.warning("google : connexion refusée (no_pending)")
        return "no_pending"

    def _refuse(self, code: str, detail: str = "", label: str = "") -> str:
        """Note l'échec et rend son code. Le journal ne porte que son libellé (le code, ou « exchange » pour un échec du
        point d'échange) et, pour l'échange, le champ « error » de Google."""
        self._error = code
        label = label or code
        if detail:
            log.warning("google : connexion refusée (%s, %s)", label, detail)
        else:
            log.warning("google : connexion refusée (%s)", label)
        return code

    def _exchange(self, pending: dict, code: str, need_refresh: bool = True) -> dict:
        form = {
            "code": code, "client_id": pending["client_id"], "redirect_uri": pending["redirect"],
            "grant_type": "authorization_code", "code_verifier": pending["verifier"],
        }
        if pending["client_secret"] and not pending.get("scheme"):
            form["client_secret"] = pending["client_secret"]
        status, body = self._token_call(form)
        tokens = _json(body)
        detail = _google_error_field(tokens)
        if status == 401 or tokens.get("error") == "invalid_client":
            raise GoogleError("bad_client", detail)
        if status != 200 or not tokens.get("access_token") or (need_refresh and not tokens.get("refresh_token")):
            raise GoogleError("exchange", detail)
        return tokens

    def _token_call(self, form: dict[str, str]) -> tuple[int, bytes]:
        headers = {"Content-Type": "application/x-www-form-urlencoded", "Accept": "application/json"}
        try:
            return self.fetch("POST", TOKEN_URL, headers, urllib.parse.urlencode(form).encode("ascii"), HTTP_TIMEOUT_S)
        except Exception:  # noqa: BLE001 (toute panne de transport = réseau)
            raise GoogleError("network") from None

    # ------------------------------------------------------------------ jetons
    def access_token(self) -> str:
        with self._lock:
            data = self._load()
            refresh = data.get("refresh_token")
            if not refresh:
                raise GoogleError("not_connected")
            token, expires = data.get("access_token"), data.get("access_expires")
            if token and isinstance(expires, (int, float)) and expires - self.clock() > REFRESH_MARGIN_S:
                return str(token)
        return self._refresh_unlocked(fresh_ok=True)

    def force_refresh(self) -> str:
        """Nouveau jeton d'accès sans regarder l'échéance (après un 401)."""
        with self._lock:
            if not self._load().get("refresh_token"):
                raise GoogleError("not_connected")
        return self._refresh_unlocked(fresh_ok=False)

    def _refresh_unlocked(self, fresh_ok: bool) -> str:
        """Rafraîchit SANS tenir `_lock` pendant l'appel réseau (le statut et les réglages ne l'attendent plus) ; un seul
        rafraîchissement à la fois. Au retour, l'état est relu : une déconnexion survenue entre-temps n'est jamais défaite."""
        with self._refresh_lock:
            with self._lock:
                data = self._load()
                if not data.get("refresh_token"):
                    raise GoogleError("not_connected")
                token, expires = data.get("access_token"), data.get("access_expires")
                if fresh_ok and token and isinstance(expires, (int, float)) and expires - self.clock() > REFRESH_MARGIN_S:
                    return str(token)   # un autre fil vient de le faire
                dead = self._dead
                if dead and dead[0] == data["refresh_token"] and self.clock() - dead[1] < DEAD_RETRY_S:
                    raise GoogleError(dead[2])   # même jeton déjà refusé : aucun appel, aucune ligne de journal
                form = {"client_id": data.get("client_id", ""), "refresh_token": data["refresh_token"], "grant_type": "refresh_token"}
                secret = self._refresh_secret(data)
                if secret:
                    form["client_secret"] = secret
                used = data["refresh_token"]
            try:
                status, body = self._token_call(form)
            except GoogleError as error:
                self._error = error.code
                log.warning("google : appel en échec (%s)", error.code)
                raise
            reply = _json(body)
            if status != 200 or not reply.get("access_token"):
                code = "revoked" if reply.get("error") == "invalid_grant" else (
                    "bad_client" if reply.get("error") == "invalid_client" else _error_code(status, body))
                self._error = code
                if code in ("revoked", "bad_client"):
                    self._dead = (used, self.clock(), code)
                log.warning("google : appel en échec (%s)", code)
                raise GoogleError(code)
            lifetime = _lifetime(reply.get("expires_in"))
            with self._lock:
                latest = self._load()
                if latest.get("refresh_token") != used:
                    raise GoogleError("not_connected")   # déconnecté ou reconnecté pendant l'appel : rien n'est réécrit
                latest["access_token"] = reply["access_token"]
                latest["access_expires"] = int(self.clock()) + lifetime
                refreshed_raw = str(reply.get("scope") or "").strip()
                if refreshed_raw:
                    refreshed = {s for s in refreshed_raw.split() if s in KNOWN_SCOPES}
                    if refreshed:
                        isolated_held = self._isolated_held_scopes(latest)
                        latest["scopes"] = [s for s in KNOWN_SCOPES if s in refreshed or s in isolated_held]
                self._save(latest)
                self._error = ""
                self._dead = None
            log.info("google : jeton rafraîchi")
            return str(reply["access_token"])

    def scoped_auth(self, service: str) -> "_ScopedAuth":
        """Vue d'authentification pour un service à jeton isolé (ex. YouTube), avec repli transparent sur le jeton principal."""
        return _ScopedAuth(self, service)

    def _extra_access_token(self, service: str, force: bool = False) -> str:
        with self._lock:
            data = self._load()
            extra = (data.get("extra_tokens") or {}).get(service) if isinstance(data.get("extra_tokens"), dict) else None
            if not isinstance(extra, dict) or not extra.get("refresh_token"):
                has_isolated = False
            else:
                has_isolated = True
                token, expires = extra.get("access_token"), extra.get("access_expires")
                if not force and token and isinstance(expires, (int, float)) and expires - self.clock() > REFRESH_MARGIN_S:
                    return str(token)
        if not has_isolated:
            return self.force_refresh() if force else self.access_token()
        return self._refresh_extra_unlocked(service, fresh_ok=not force)

    def _refresh_extra_unlocked(self, service: str, fresh_ok: bool) -> str:
        with self._refresh_lock:
            with self._lock:
                data = self._load()
                extra = (data.get("extra_tokens") or {}).get(service) if isinstance(data.get("extra_tokens"), dict) else None
                if not isinstance(extra, dict) or not extra.get("refresh_token"):
                    raise GoogleError("not_connected")
                token, expires = extra.get("access_token"), extra.get("access_expires")
                if fresh_ok and token and isinstance(expires, (int, float)) and expires - self.clock() > REFRESH_MARGIN_S:
                    return str(token)
                used = str(extra["refresh_token"])
                form = {"client_id": data.get("client_id", ""), "refresh_token": used, "grant_type": "refresh_token"}
                secret = self._refresh_secret(data)
                if secret:
                    form["client_secret"] = secret
            status, body = self._token_call(form)
            reply = _json(body)
            if status != 200 or not reply.get("access_token"):
                code = "revoked" if reply.get("error") == "invalid_grant" else (
                    "bad_client" if reply.get("error") == "invalid_client" else _error_code(status, body))
                log.warning("google : appel %s en échec (%s)", service, code)
                if code == "revoked":
                    self.drop_scope(service)
                raise GoogleError(code)
            refreshed_raw = str(reply.get("scope") or "").strip()
            if refreshed_raw:
                refreshed = {s for s in refreshed_raw.split() if s in KNOWN_SCOPES}
                needed = [scope for target in expand_service(service) for scope in SCOPES_BY_SERVICE[target]]
                if not all(scope in refreshed for scope in needed):
                    self.drop_scope(service)
                    raise GoogleError("portee")
            lifetime = _lifetime(reply.get("expires_in"))
            with self._lock:
                latest = self._load()
                latest_extras = latest.get("extra_tokens") if isinstance(latest.get("extra_tokens"), dict) else {}
                latest_entry = latest_extras.get(service) if isinstance(latest_extras.get(service), dict) else None
                if latest_entry is None or latest_entry.get("refresh_token") != used:
                    raise GoogleError("not_connected")
                latest_entry["access_token"] = reply["access_token"]
                latest_entry["access_expires"] = int(self.clock()) + lifetime
                latest_extras[service] = latest_entry
                latest["extra_tokens"] = latest_extras
                self._save(latest)
            log.info("google : jeton %s rafraîchi", service)
            return str(reply["access_token"])

    # ------------------------------------------------------------------ fin
    def disconnect(self) -> bool:
        """Révoque (si possible) puis efface le fichier. Vrai si Google a confirmé la révocation."""
        with self._lock:
            data = self._load()
            self._pending = None
            self._expired_state = ""
            self._close_listener()
            revoked = False
            token = data.get("refresh_token") or data.get("access_token")
            if token:
                try:
                    status, _ = self.fetch(
                        "POST", REVOKE_URL, {"Content-Type": "application/x-www-form-urlencoded"},
                        urllib.parse.urlencode({"token": token}).encode("ascii"), HTTP_TIMEOUT_S)
                    revoked = status == 200
                except Exception:  # noqa: BLE001
                    revoked = False
            extra_tokens = data.get("extra_tokens")
            if isinstance(extra_tokens, dict):
                for entry in extra_tokens.values():
                    extra_tok = entry.get("refresh_token") or entry.get("access_token") if isinstance(entry, dict) else None
                    if extra_tok and extra_tok != token:
                        try:
                            self.fetch(
                                "POST", REVOKE_URL, {"Content-Type": "application/x-www-form-urlencoded"},
                                urllib.parse.urlencode({"token": extra_tok}).encode("ascii"), HTTP_TIMEOUT_S)
                        except Exception:  # noqa: BLE001
                            pass
            try:
                self.path.unlink()
            except OSError:
                pass
            self._error = ""
            log.info("google : déconnecté (révocation %s)", "oui" if revoked else "non")
            return revoked

    def close(self) -> None:
        with self._lock:
            self._pending = None
            self._close_listener()


class _ScopedAuth:
    """Adaptateur léger exposant l'interface attendue par `api_json` pour un service à jeton isolé."""

    def __init__(self, parent: GoogleAuth, service: str) -> None:
        self._parent = parent
        self._service = service

    @property
    def fetch(self) -> Fetch:
        return self._parent.fetch

    def access_token(self) -> str:
        return self._parent._extra_access_token(self._service, force=False)

    def force_refresh(self) -> str:
        return self._parent._extra_access_token(self._service, force=True)


def api_json(auth: GoogleAuth, method: str, url: str, payload: dict | None = None, allow: tuple[int, ...] = ()) -> tuple[int, dict]:
    """Appel JSON authentifié d'une API Google. Rend (statut, objet). Lève GoogleError (network, quota, http_<n>, ...).

    Les statuts de `allow` ne lèvent pas (l'appelant les traite). Un 401 déclenche un seul nouveau jeton.
    """
    host = urllib.parse.urlsplit(url).hostname or ""
    if host not in ALLOWED_HOSTS or not url.startswith("https://"):
        raise GoogleError("network")
    body = json.dumps(payload).encode("utf-8") if payload is not None else None
    retried, attempt = False, 0
    while attempt < 2:
        token = auth.access_token() if attempt == 0 else auth.force_refresh()
        headers = {"Authorization": f"Bearer {token}", "Accept": "application/json"}
        if body is not None:
            headers["Content-Type"] = "application/json; charset=utf-8"
        try:
            status, raw = auth.fetch(method, url, headers, body, HTTP_TIMEOUT_S)
        except Exception:  # noqa: BLE001
            log.warning("google : appel en échec (network)")
            raise GoogleError("network") from None
        if status == 401 and attempt == 0:
            attempt = 1
            continue
        if 200 <= status < 300:
            return status, _json(raw)
        if status in allow:
            return status, _json(raw)
        if method == "GET" and status in RETRY_STATUSES and not retried:
            retried = True   # une seule reprise, lectures seulement : jamais une création rejouée
            log.info("google : lecture retentée (%s)", _error_code(status, raw))
            time.sleep(RETRY_PAUSE_S)
            continue
        code = _error_code(status, raw)
        log.warning("google : appel en échec (%s)", code)
        raise GoogleError(code)
    raise GoogleError("http_401")
