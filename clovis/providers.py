"""Table des fournisseurs de modèle (spec v2-lot4 §1 écran 6, §3.1, §3.4, §4) et essai de clé en deux temps.

Chaque fournisseur : URL de base, format (OpenAI ou Anthropic), particularités (réflexion coupée, paramètre de
longueur, cache), recette de l'essai de clé, page des clés. Règle de sécurité : une clé ne part QUE vers l'hôte de
son fournisseur (`custom` : l'hôte de la `base_url` enregistrée avec la clé). Rien ici ne journalise ni ne renvoie
une clé ; les corps d'erreur ne servent qu'à classer (jamais recopiés).

Docs relues le 15/11/2026 (texte brut des pages officielles). « NV » = non vérifié dans la doc pendant l'écriture.
- DeepSeek : api-docs.deepseek.com (GET /models, codes 401 clé, 402 solde, 422 paramètres, 429 débit ; modèles
  `deepseek-flash`, `deepseek-v4-pro`).
- Anthropic : docs.claude.com/en/api/errors (401 authentication_error, 402 billing_error, 403, 404 not_found,
  429 rate_limit_error, 529 overloaded) et /en/api/models-list (GET /v1/models, en-têtes `x-api-key` et
  `anthropic-version`) ; `claude-haiku-5-5` cité par la doc des messages.
- Gemini : ai.google.dev/gemini-api/docs/openai (base `/v1beta/openai/`, Bearer, `GET .../models`,
  `reasoning_effort: "none"` coupe la réflexion des modèles 2.5 seulement).
- Groq : console.groq.com/docs/models et /errors (GET https://api.groq.com/openai/v1/models, 401, 429).
- OpenAI : platform.openai.com/docs/guides/error-codes (401 clé, 429 `insufficient_quota`,
  `credit_balance_exhausted`, `organization_spend_limit_exceeded` = crédit, sinon débit).
- OpenRouter : openrouter.ai/docs/api/reference/limits et errors (GET /api/v1/key pour la clé, 402 crédit, 429).
- Mistral : docs.mistral.ai/api (POST /v1/chat/completions, GET /v1/models).
"""
import json
import re
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from typing import Callable

FORMAT_OPENAI = "openai"
FORMAT_ANTHROPIC = "anthropic"
ANTHROPIC_VERSION = "2023-06-01"
CUSTOM = "custom"
DEEPSEEK = "deepseek"
DEFAULT_PROVIDER = DEEPSEEK
# Ordre d'affichage de l'écran Fournisseur (choix arrêté du lot 4) ; aucun n'est pré-coché.
DISPLAY_ORDER = ("mistral", "anthropic", "gemini", "deepseek", "openai", "groq", "openrouter", CUSTOM)
# Valeurs du réglage `llm_provider`, dans l'ordre du tableau §3.1.
PROVIDER_IDS = (DEEPSEEK, "anthropic", "mistral", "gemini", "openai", "groq", "openrouter", CUSTOM)
PROBE_TIMEOUT_S = 15
USER_AGENT = "Clovis/1"
PROBE_MAX_TOKENS = 8
ERROR_READ_BYTES = 4000
BASE_URL_MAX = 200
# Codes de l'essai de clé (§3.4) ; « ok » = clé valide.
OK, BAD_KEY, NO_CREDIT, RATE, NETWORK, BAD_MODEL, NO_KEY = (
    "ok", "bad_key", "no_credit", "rate", "network", "bad_model", "no_key")
CREDIT_CODES = frozenset({"insufficient_quota", "credit_balance_exhausted", "organization_spend_limit_exceeded",
                          "billing_error", "insufficient_balance"})
MODEL_WORDS = re.compile(r"model.{0,40}(not.?found|does not exist|unknown|invalid|not supported|no such)"
                         r"|(unknown|invalid|no such).{0,20}model", re.IGNORECASE)
CREDIT_WORDS = re.compile(r"credit balance|insufficient (balance|credit|quota)|billing", re.IGNORECASE)
OPENAI_REASONING = re.compile(r"^(o[1-9]|gpt-5)")


@dataclass(frozen=True)
class Provider:
    """Un fournisseur. `base_url` vide pour `custom` (celle de l'utilisateur)."""

    id: str
    label: str
    base_url: str
    fmt: str
    default_model: str
    keys_page: str
    chat_path: str = "/chat/completions"
    models_path: str = "/models"
    key_path: str = ""                  # validité par une route propre (OpenRouter : /key), sinon la liste
    thinking_off: dict = field(default_factory=dict)   # champs qui coupent la réflexion (retirés sur un 400)
    thinking_prefixes: tuple = ()       # modèles concernés par `thinking_off` (vide = tous)
    country: str = ""                   # NV pour chaque pays : à confirmer par fournisseurs.md §5


PROVIDERS = {
    DEEPSEEK: Provider(DEEPSEEK, "DeepSeek", "https://api.deepseek.com", FORMAT_OPENAI, "deepseek-flash",
                       "https://platform.deepseek.com/api_keys",   # page des clés : NV
                       thinking_off={"thinking": {"type": "disabled"}}, country="Chine"),
    "anthropic": Provider("anthropic", "Claude", "https://api.anthropic.com", FORMAT_ANTHROPIC, "claude-haiku-5-5",
                          "https://platform.claude.com/settings/keys",   # page des clés : NV
                          chat_path="/v1/messages", models_path="/v1/models", country="États-Unis"),
    "mistral": Provider("mistral", "Mistral", "https://api.mistral.ai/v1", FORMAT_OPENAI, "mistral-small-latest",
                        "https://console.mistral.ai/api-keys", country="France"),   # page des clés : NV
    "gemini": Provider("gemini", "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", FORMAT_OPENAI,
                       "gemini-flash-lite-latest", "https://aistudio.google.com/apikey",   # nom suivi par Google, essayé le 01/12
                       thinking_off={"reasoning_effort": "none"}, thinking_prefixes=("gemini-2.5",),
                       country="États-Unis"),
    "openai": Provider("openai", "OpenAI", "https://api.openai.com/v1", FORMAT_OPENAI, "gpt-5-mini",   # modèle : NV
                       "https://platform.openai.com/api-keys", country="États-Unis"),
    "groq": Provider("groq", "Groq", "https://api.groq.com/openai/v1", FORMAT_OPENAI, "openai/gpt-oss-120b",
                     "https://console.groq.com/keys", country="États-Unis"),   # page des clés : NV
    "openrouter": Provider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", FORMAT_OPENAI,
                           "deepseek/deepseek-chat",   # modèle : NV
                           "https://openrouter.ai/settings/keys", key_path="/key", country="États-Unis"),
    CUSTOM: Provider(CUSTOM, "Autre (compatible OpenAI)", "", FORMAT_OPENAI, "", ""),
}


# ---------------------------------------------------------------- lecture de la table

def get(provider_id: object) -> Provider:
    """Fournisseur connu, sinon DeepSeek (valeur de l'utilisateur)."""
    return PROVIDERS.get(provider_id if isinstance(provider_id, str) else "", PROVIDERS[DEFAULT_PROVIDER])


LOOPBACK_HOSTS = frozenset({"127.0.0.1", "localhost"})
RESERVED_LOOPBACK_PORTS = frozenset({8765, 8766})   # 1.91 : serveur Clovis et pont local, jamais cible LLM


def is_loopback_base(url: str) -> bool:
    """Vrai pour un serveur LLM local sur le téléphone (`http://127.0.0.1:<port>/…` ou `localhost`, hors 8765/8766)."""
    parts = urllib.parse.urlsplit(url)
    try:
        port = parts.port
    except ValueError:
        return False
    return (parts.scheme == "http" and (parts.hostname or "").lower() in LOOPBACK_HOSTS
            and port is not None and port not in RESERVED_LOOPBACK_PORTS)


def clean_base_url(value: object) -> str | None:
    """URL https propre (ou http loopback local pour un modèle sur le téléphone, hors 8765/8766), sans identifiants,
    requête ni fragment, sans « / » final ; "" pour vide ; None si invalide."""
    if not isinstance(value, str):
        return None
    text = value.strip()
    if not text:
        return ""
    if len(text) > BASE_URL_MAX or any(c.isspace() for c in text):
        return None
    parts = urllib.parse.urlsplit(text)
    try:
        port = parts.port
    except ValueError:
        return None
    scheme_ok = parts.scheme == "https" or is_loopback_base(text)
    if (not scheme_ok or not parts.hostname or parts.username is not None or parts.password is not None
            or parts.query or parts.fragment or "@" in parts.netloc or port == 0):
        return None
    return text.rstrip("/")


def base_of(provider: Provider, custom_base: str = "") -> str:
    """URL de base effective : celle de la table, ou pour `custom` celle liée à la clé (vide si absente)."""
    if provider.id == CUSTOM:
        return clean_base_url(custom_base) or ""
    return provider.base_url


def host_of(url: str) -> str:
    return (urllib.parse.urlsplit(url).hostname or "").lower()


def same_host(url: str, provider: Provider, custom_base: str = "") -> bool:
    """Vrai seulement si `url` est en https vers l'hôte du fournisseur (ou http vers le même hôte:port loopback)."""
    base = base_of(provider, custom_base)
    if not base:
        return False
    if is_loopback_base(base):
        return url.startswith("http://") and urllib.parse.urlsplit(url).netloc.lower() == urllib.parse.urlsplit(base).netloc.lower()
    return url.startswith("https://") and host_of(url) == host_of(base) != ""


def headers(provider: Provider, key: str) -> dict:
    """En-têtes d'un appel. `User-Agent` nommé : Groq refuse celui de Python (403, code 1010)."""
    if provider.fmt == FORMAT_ANTHROPIC:
        return {"Content-Type": "application/json", "User-Agent": USER_AGENT, "x-api-key": key,
                "anthropic-version": ANTHROPIC_VERSION}
    head = {"Content-Type": "application/json", "User-Agent": USER_AGENT}
    if key:
        head["Authorization"] = "Bearer " + key
    return head


def thinking_fields(provider: Provider, model: str) -> dict:
    """Champs qui coupent la réflexion pour ce modèle (DeepSeek : toujours ; Gemini : modèles 2.5 seulement)."""
    if not provider.thinking_off:
        return {}
    if provider.thinking_prefixes and not str(model).startswith(provider.thinking_prefixes):
        return {}
    return dict(provider.thinking_off)


def length_field(provider: Provider, model: str) -> str:
    """`max_completion_tokens` pour les modèles à raisonnement d'OpenAI (NV : liste des préfixes), sinon `max_tokens`."""
    if provider.id == "openai" and OPENAI_REASONING.match(str(model)):
        return "max_completion_tokens"
    return "max_tokens"


# ---------------------------------------------------------------- clés par fournisseur (config.json)

def key_for(config: dict, provider_id: str, llm_base_url: str = "") -> str:
    """Clé enregistrée POUR ce fournisseur. `deepseek` : `deepseek_key` (compatibilité, aucune migration). `custom` :
    seulement si la `base_url` liée à la clé est encore celle du réglage `llm_base_url` (sinon "")."""
    if not isinstance(config, dict):
        return ""
    if provider_id == DEEPSEEK:
        return str(config.get("deepseek_key") or "")
    keys = config.get("keys") if isinstance(config.get("keys"), dict) else {}
    key = keys.get(provider_id)
    if not isinstance(key, str) or not key:
        return ""
    if provider_id == CUSTOM:
        bound = config.get("custom_key_url")
        if not isinstance(bound, str) or not bound or bound != llm_base_url:
            return ""
    return key


def custom_base(config: dict) -> str:
    """URL liée à la clé `custom` (celle qui reçoit la clé), ou URL loopback locale sans clé, "" si aucune."""
    if not isinstance(config, dict):
        return ""
    bound = clean_base_url(config.get("custom_key_url")) or ""
    if bound:
        return bound
    local = clean_base_url(config.get("llm_base_url")) or ""
    return local if is_loopback_base(local) else ""


def with_key(config: dict, provider_id: str, key: str, base_url: str = "") -> dict:
    """Nouvelle configuration avec la clé de ce fournisseur (vide = effacée). `custom` : clé liée à `base_url`, qui
    devient aussi `llm_base_url`. Ne modifie jamais `config` en place."""
    if provider_id == DEEPSEEK:
        return {**config, "deepseek_key": key}
    keys = dict(config.get("keys")) if isinstance(config.get("keys"), dict) else {}
    keys = {**keys, provider_id: key} if key else {k: v for k, v in keys.items() if k != provider_id}
    updated = {**config, "keys": keys}
    if provider_id == CUSTOM:
        updated = {**updated, "custom_key_url": base_url if key else "", "llm_base_url": base_url}
    return updated


def without_custom_key(config: dict) -> dict:
    """L'URL `custom` a changé : la clé `custom` est effacée (à ressaisir), §3.1."""
    keys = config.get("keys") if isinstance(config.get("keys"), dict) else {}
    return {**config, "keys": {k: v for k, v in keys.items() if k != CUSTOM}, "custom_key_url": ""}


def keys_present(config: dict, llm_base_url: str = "") -> dict:
    """{fournisseur: bool} : seulement la présence, jamais la clé."""
    return {pid: bool(key_for(config, pid, llm_base_url)) for pid in PROVIDER_IDS}


# Aperçu d'une clé (1.62, A2) : préfixe public d'une liste fermée, quatre points fixes, quatre derniers caractères.
# Rendu par GET /api/settings seulement ; jamais journalisé.
PREVIEW_PREFIXES = ("sk-ant-", "sk-or-", "sk-proj-", "sk-", "gsk_", "AIza")
PREVIEW_MIN_CHARS = 12
PREVIEW_DOTS = "••••"


def key_preview(key: object) -> str:
    """"" pour une clé de moins de 12 caractères ; sinon [préfixe connu le plus long] + « •••• » + 4 derniers caractères."""
    if not isinstance(key, str) or len(key) < PREVIEW_MIN_CHARS:
        return ""
    prefix = max((p for p in PREVIEW_PREFIXES if key.startswith(p)), key=len, default="")
    return prefix + PREVIEW_DOTS + key[-4:]


def key_previews(config: dict, llm_base_url: str = "") -> dict:
    """{fournisseur: aperçu} pour les seuls fournisseurs dont la clé est présente (une clé courte rend « »)."""
    return {pid: key_preview(key_for(config, pid, llm_base_url))
            for pid in PROVIDER_IDS if key_for(config, pid, llm_base_url)}


# ---------------------------------------------------------------- essai de clé en deux temps (§1 écran 6)

@dataclass(frozen=True)
class Reply:
    """Réponse HTTP réduite : statut, et corps JSON lu (dict, éventuellement vide). Statut 0 = pas de réseau."""

    status: int
    body: dict


Fetch = Callable[[str, str, dict, dict | None], Reply]


def _read_json(raw: bytes) -> dict:
    try:
        data = json.loads(raw.decode("utf-8", "replace"))
    except ValueError:
        return {}
    return data if isinstance(data, dict) else {}


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    """Aucune redirection suivie : urllib renverrait `Authorization` / `x-api-key` à l'hôte de la redirection."""

    def redirect_request(self, *args, **kwargs):
        return None


# Seul passage réseau des clés (essai ici, conversation dans llm._send). Proxys du système gardés (comme avant).
OPENER = urllib.request.build_opener(_NoRedirect())


def is_redirect(status: int) -> bool:
    return 300 <= status < 400


def http_fetch(method: str, url: str, head: dict, body: dict | None) -> Reply:
    """Appel réel. Les erreurs réseau rendent le statut 0 ; une redirection (3xx, jamais suivie) aussi ; rien n'est
    journalisé."""
    data = None if body is None else json.dumps(body).encode("utf-8")
    request = urllib.request.Request(url, data=data, headers=head, method=method)
    try:
        with OPENER.open(request, timeout=PROBE_TIMEOUT_S) as response:
            if is_redirect(response.status):
                return Reply(0, {})
            return Reply(response.status, _read_json(response.read(2_000_000)))
    except urllib.error.HTTPError as error:
        if is_redirect(error.code):
            return Reply(0, {})
        return Reply(error.code, _read_json(error.read(ERROR_READ_BYTES)))
    except (urllib.error.URLError, TimeoutError, ConnectionError, OSError, ValueError):
        return Reply(0, {})


def _error_fields(body: dict) -> tuple[str, str]:
    """(code ou type d'erreur, message) lus dans le corps, pour classer seulement."""
    error = body.get("error")
    if isinstance(error, dict):
        code = error.get("code") if isinstance(error.get("code"), str) else error.get("type")
        status = error.get("status") if isinstance(error.get("status"), str) else ""
        return str(code or status or ""), str(error.get("message") or "")
    if isinstance(error, str):
        return "", error
    return str(body.get("type") or ""), str(body.get("message") or "")


def classify(reply: Reply, step: str) -> str:
    """Code de l'essai pour une réponse. `step` = "key" (validité) ou "call" (crédit)."""
    status = reply.status
    code, message = _error_fields(reply.body)
    if 200 <= status < 300:
        return OK
    if status == 0 or status >= 500:
        return NETWORK   # 5xx et 529 (surcharge) : le fournisseur ne répond pas, la clé n'est pas jugée
    if status in (401, 403):
        return BAD_KEY
    if status == 402 or code in CREDIT_CODES or CREDIT_WORDS.search(message):
        return NO_CREDIT
    if status == 429:
        return RATE
    if status == 404:
        return BAD_MODEL if step == "call" else BAD_KEY
    if status == 400 and step == "key":
        return BAD_KEY   # Gemini : clé invalide = 400 API_KEY_INVALID (NV pour la route /models)
    if MODEL_WORDS.search(message) or "model" in code.lower():
        return BAD_MODEL
    return BAD_MODEL if step == "call" else BAD_KEY


def model_ids(body: dict) -> set[str] | None:
    """Ids de la liste des modèles (format `data: [{id}]` d'OpenAI et d'Anthropic) ; None si illisible."""
    data = body.get("data")
    if not isinstance(data, list):
        return None
    ids = {str(item.get("id")) for item in data if isinstance(item, dict) and item.get("id")}
    return ids | {i.split("/", 1)[1] for i in ids if i.startswith("models/")}   # Gemini : « models/<id> » (NV)


def tiny_body(provider: Provider, model: str) -> dict:
    """Appel minuscule du second temps : un mot, longueur bornée, réflexion coupée quand c'est possible."""
    body = {"model": model, "messages": [{"role": "user", "content": "Réponds : ok"}],
            length_field(provider, model): PROBE_MAX_TOKENS}
    if provider.fmt == FORMAT_ANTHROPIC:
        return body   # réflexion absente par défaut chez Anthropic
    return {**body, **thinking_fields(provider, model)}


def check_key(provider_id: str, key: str, model: str, base: str, fetch: Fetch = http_fetch) -> str:
    """Essai en deux temps : 1) validité (liste des modèles, ou /key chez OpenRouter), sans jeton consommé, et
    existence du modèle ; 2) crédit par un appel minuscule (réponse vide = succès). Rend un code du §3.4."""
    provider = get(provider_id)
    root = base_of(provider, base)
    if not root:
        return NO_KEY
    if not key and not (provider.id == CUSTOM and is_loopback_base(root)):
        return NO_KEY
    head = headers(provider, key)
    validity = _guarded(fetch, provider, base, "GET", root + (provider.key_path or provider.models_path), head, None)
    answer = classify(validity, "key")
    if answer != OK:
        return answer
    listing = (_guarded(fetch, provider, base, "GET", root + provider.models_path, head, None)
               if provider.key_path else validity)
    known = model_ids(listing.body) if 200 <= listing.status < 300 else None
    if known and model not in known:
        return BAD_MODEL   # liste illisible ou vide : c'est l'appel minuscule qui tranche
    return _credit(fetch, provider, base, root, head, model)


def _credit(fetch: Fetch, provider: Provider, base: str, root: str, head: dict, model: str) -> str:
    body = tiny_body(provider, model)
    reply = _guarded(fetch, provider, base, "POST", root + provider.chat_path, head, body)
    if reply.status == 400 and provider.fmt == FORMAT_OPENAI and thinking_fields(provider, model):
        plain = {k: v for k, v in body.items() if k not in provider.thinking_off}   # même repli que llm.chat
        reply = _guarded(fetch, provider, base, "POST", root + provider.chat_path, head, plain)
    return classify(reply, "call")


def _guarded(fetch: Fetch, provider: Provider, base: str, method: str, url: str, head: dict,
             body: dict | None) -> Reply:
    """Seul passage vers le réseau de l'essai : refuse toute URL hors de l'hôte du fournisseur."""
    if not same_host(url, provider, base):
        raise ValueError("hôte refusé")
    return fetch(method, url, head, body)
