"""Client minimal des modèles (format OpenAI ou Anthropic), sans dépendance externe.

Lot 4 (spec v2-lot4 §3.1) : le fournisseur vient de la table `providers.py`. Avec `llm_provider = deepseek`
(valeur de l'utilisateur), les requêtes sont EXACTEMENT celles d'avant (même URL, mêmes en-têtes, mêmes corps, mêmes replis,
mêmes messages d'erreur avec le nom « Jarvis »). Une clé ne part que vers l'hôte de son fournisseur.
"""
import http.client
import json
import re
import urllib.error
import urllib.request
from dataclasses import dataclass

from . import llm_failover, policy, privacy, providers

API_URL = "https://api.deepseek.com/chat/completions"
DEFAULT_MODEL = "deepseek-flash"
TIMEOUT_S = 90
ANTHROPIC_MAX_TOKENS = 4096
# Champs privés d'un fournisseur, jamais envoyés à un autre (DeepSeek exige qu'on lui repasse `reasoning_content`).
PRIVATE_FIELDS = frozenset({"reasoning_content"})
REDIRECT_REFUSED = "redirection refusée"
DETAIL_READ_BYTES = 4096
DETAIL_MAX = 300
_TOKENISH = re.compile(r"(?=[A-Za-z0-9_\-*.]*\d)[A-Za-z0-9_\-*.]{16,}")


class LLMError(Exception):
    """Erreur lisible par l'utilisateur lors d'un appel au modèle. `kind` (1.62, B10) : classe de la panne qui peut faire
    passer au fournisseur de secours (`network`, `rate`, `bad_key`, `no_credit`, `bad_model`), sinon "" ; il ne change
    jamais le texte."""

    def __init__(self, *args: object, kind: str = "") -> None:
        super().__init__(*args)
        self.kind = kind


@dataclass(frozen=True)
class Route:
    """Vers qui part l'appel : fournisseur, URL de base (`custom` seulement, celle liée à la clé), nom de l'assistant."""

    provider: str = providers.DEEPSEEK
    base_url: str = ""
    name: str = policy.DEFAULT_ASSISTANT_NAME

    @property
    def spec(self) -> providers.Provider:
        return providers.get(self.provider)

    @property
    def label(self) -> str:
        return self.spec.label


DEFAULT_ROUTE = Route()


# ---------------------------------------------------------------- configuration -> appel

def route_of(config: dict) -> Route:
    provider = policy.setting(config, "llm_provider")
    base = providers.custom_base(config) if provider == providers.CUSTOM else ""
    return Route(provider, base, policy.assistant_name(config))


def key_of(config: dict) -> str:
    """Clé du fournisseur choisi ("" si aucune) ; `custom` : seulement si l'URL du réglage est celle de la clé."""
    provider = policy.setting(config, "llm_provider")
    return providers.key_for(config, provider, policy.setting(config, "llm_base_url"))


def _key_optional(route: Route) -> bool:
    """Vrai pour un serveur LLM loopback local (`custom` sur `http://127.0.0.1:<port>` ou `localhost`) sans clé."""
    return route.provider == providers.CUSTOM and providers.is_loopback_base(route.base_url)


def has_key(config: dict) -> bool:
    return bool(key_of(config)) or _key_optional(route_of(config))


def model_of(config: dict) -> str:
    """`llm_model` s'il est écrit ; sinon DeepSeek : l'ancienne clé `model` (ou `deepseek-flash`) ; sinon le modèle
    par défaut du fournisseur."""
    provider = policy.setting(config, "llm_provider")
    if "llm_model" in config or provider == providers.DEEPSEEK:
        return policy.setting(config, "llm_model") or providers.get(provider).default_model
    return providers.get(provider).default_model


def _chat_once(config: dict, messages: list[dict], tools: list[dict]) -> dict:
    route = route_of(config)
    args = (key_of(config), messages, tools, model_of(config))
    return chat(*args) if route == DEFAULT_ROUTE else chat(*args, route)


def _chat_json_once(config: dict, messages: list[dict], max_tokens: int) -> str:
    route = route_of(config)
    if route == DEFAULT_ROUTE:
        return chat_json(key_of(config), messages, model_of(config), max_tokens)
    return chat_json(key_of(config), messages, model_of(config), max_tokens, route)


def chat_config(config: dict, messages: list[dict], tools: list[dict]) -> dict:
    """`chat` avec le fournisseur, la clé et le modèle de la configuration. Route par défaut (DeepSeek, « Jarvis ») :
    appel à quatre arguments, comme avant le lot 4. Chemin unique du secours (1.62, B9) : `llm_backup` vide = un seul
    appel, comme avant."""
    return llm_failover.call(config, lambda cfg: _chat_once(cfg, messages, tools))


def chat_json_config(config: dict, messages: list[dict], max_tokens: int = 600) -> str:
    return llm_failover.call(config, lambda cfg: _chat_json_once(cfg, messages, max_tokens))


# ---------------------------------------------------------------- transport

def _send(url: str, head: dict, body: dict) -> dict:
    """POST sans redirection : un 3xx n'est jamais suivi (la clé partirait vers l'hôte de la redirection) et devient
    une erreur réseau (`URLError`, jamais `HTTPError`)."""
    request = urllib.request.Request(url, data=json.dumps(body).encode("utf-8"), headers=head, method="POST")
    try:
        with providers.OPENER.open(request, timeout=TIMEOUT_S) as response:
            if providers.is_redirect(response.status):
                raise urllib.error.URLError(REDIRECT_REFUSED)
            try:
                raw = response.read()
            except (OSError, http.client.HTTPException):
                # Le fournisseur a déjà répondu 2xx : une coupure PENDANT la lecture n'est pas « injoignable ».
                # Aucun `kind` : pas de bascule vers le secours (deux factures), l'erreur est dite telle quelle.
                raise LLMError("La réponse du fournisseur a été interrompue en cours de lecture.") from None
            return json.loads(raw.decode("utf-8"))
    except urllib.error.HTTPError as error:
        if providers.is_redirect(error.code):
            error.close()
            raise urllib.error.URLError(REDIRECT_REFUSED) from None
        raise


def _raw_body(error: urllib.error.HTTPError) -> bytes:
    """Début du corps d'erreur, lu UNE fois (gardé sur l'erreur) : sert au texte de `_detail` et à la classe de la panne."""
    raw = getattr(error, "_clovis_raw", None)
    if raw is None:
        try:
            raw = error.read(DETAIL_READ_BYTES)
        except Exception:
            raw = b""
        try:
            error._clovis_raw = raw
        except Exception:
            pass
    return raw


def _kind_of(error: urllib.error.HTTPError) -> str:
    """Classe de la panne d'un statut HTTP (1.62, B2/B3) : le corps lu ne sert qu'à classer, il n'est jamais recopié.
    400 et 422 de forme, et tout autre statut non listé : "" (pas de bascule), sauf un crédit reconnu."""
    try:
        body = json.loads(_raw_body(error).decode("utf-8", "replace"))
    except ValueError:
        body = {}
    state = providers.classify(providers.Reply(error.code, body if isinstance(body, dict) else {}), "call")
    if state == providers.NO_CREDIT:
        return state
    if error.code >= 500 or error.code in (401, 403, 404, 429):
        return state
    return ""


def _detail(error: urllib.error.HTTPError, api_key: str) -> str:
    """Début du corps d'erreur, lisible dans le fil : clé retirée, puis `privacy.redact` (codes, numéros, secrets) et
    toute suite de 16 signes ou plus qui contient un chiffre (clé masquée, jeton) remplacée."""
    raw = _raw_body(error).decode("utf-8", "replace")
    if api_key:
        raw = raw.replace(api_key, privacy.MASK)
    return _TOKENISH.sub(privacy.MASK, privacy.redact(raw))[:DETAIL_MAX]


def _post(api_key: str, body: dict) -> dict:
    """DeepSeek, tel qu'avant le lot 4."""
    return _send(API_URL, {"Content-Type": "application/json", "Authorization": "Bearer " + api_key}, body)


def _post_route(route: Route, api_key: str, body: dict) -> dict:
    """Seul passage réseau des autres fournisseurs : l'URL est bâtie depuis la table et vérifiée (même hôte)."""
    if route.provider == providers.DEEPSEEK:
        return _post(api_key, body)
    spec = route.spec
    root = providers.base_of(spec, route.base_url)
    url = root + spec.chat_path
    if not root or not providers.same_host(url, spec, route.base_url):
        raise LLMError(policy.with_name("Adresse du fournisseur absente ou invalide. Ouvre les réglages de Clovis.", route.name))
    return _send(url, providers.headers(spec, api_key), body)


def _absent(route: Route) -> LLMError:
    return LLMError(policy.with_name("Clé %s absente. Ouvre les réglages de Clovis pour la saisir." % route.label, route.name))


def _http_error(route: Route, error: urllib.error.HTTPError, detail: str | None) -> LLMError:
    kind = _kind_of(error)
    if error.code == 401:
        return LLMError("Clé %s refusée (401). Vérifie-la dans les réglages." % route.label, kind=kind)
    if error.code == 402:
        return LLMError("Crédit %s épuisé (402). Recharge le compte." % route.label, kind=kind)
    if detail is None:
        return LLMError("%s a répondu %s." % (route.label, error.code), kind=kind)
    return LLMError("%s a répondu %s : %s" % (route.label, error.code, detail), kind=kind)


def _openai_messages(route: Route, messages: list[dict]) -> list[dict]:
    if route.provider == providers.DEEPSEEK:
        return messages
    return [{k: v for k, v in m.items() if k not in PRIVATE_FIELDS} for m in messages]


# ---------------------------------------------------------------- appels

def chat(api_key: str, messages: list[dict], tools: list[dict], model: str = DEFAULT_MODEL,
         route: Route = DEFAULT_ROUTE) -> dict:
    """Envoie la conversation et renvoie le message de l'assistant (dict complet, format OpenAI).

    Le dict est renvoyé tel quel (avec un éventuel `reasoning_content`) : DeepSeek exige
    qu'il soit repassé inchangé pendant une boucle d'appels d'outils.
    """
    if not api_key and not _key_optional(route):
        raise _absent(route)
    if route.spec.fmt == providers.FORMAT_ANTHROPIC:
        return _chat_anthropic(api_key, messages, tools, model, route)
    off = providers.thinking_fields(route.spec, model)
    body = {"model": model, "messages": _openai_messages(route, messages), "tools": tools, **off}
    if not tools:   # dernier appel sans outils : une liste vide est refusée par certains fournisseurs
        body.pop("tools")
    try:
        try:
            data = _post_route(route, api_key, body)
        except urllib.error.HTTPError as error:
            if error.code != 400 or not off:
                raise
            # Certains modèles refusent le champ `thinking` : on réessaie sans.
            body = {key: value for key, value in body.items() if key not in off}
            data = _post_route(route, api_key, body)
    except urllib.error.HTTPError as error:
        raise _http_error(route, error, _detail(error, api_key))
    except (urllib.error.URLError, TimeoutError) as error:
        raise LLMError("%s injoignable : %s" % (route.label, error), kind="network")
    try:
        return data["choices"][0]["message"]
    except (KeyError, IndexError, TypeError):
        raise LLMError("Réponse %s inattendue : %s" % (route.label, json.dumps(data)[:300]))


def chat_json(api_key: str, messages: list[dict], model: str = DEFAULT_MODEL, max_tokens: int = 600,
              route: Route = DEFAULT_ROUTE) -> str:
    """Un appel SANS outils en mode JSON ; renvoie le contenu du message (chaîne, éventuellement vide).

    Sur un 400, on retire d'abord `thinking`, puis `response_format`. Les messages d'erreur ne recopient jamais
    la réponse du modèle (elle peut contenir des données privées) : seulement le code HTTP.
    """
    if not api_key and not _key_optional(route):
        raise _absent(route)
    if route.spec.fmt == providers.FORMAT_ANTHROPIC:
        return _json_anthropic(api_key, messages, model, max_tokens, route)
    off = providers.thinking_fields(route.spec, model)
    body = {"model": model, "messages": _openai_messages(route, messages), "response_format": {"type": "json_object"},
            providers.length_field(route.spec, model): max_tokens, **off}
    fallbacks = [*off, "response_format"]
    while True:
        try:
            data = _post_route(route, api_key, body)
            break
        except urllib.error.HTTPError as error:
            if error.code == 400 and fallbacks:
                dropped = fallbacks.pop(0)
                body = {key: value for key, value in body.items() if key != dropped}
                continue
            raise _http_error(route, error, None)
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            raise LLMError("%s injoignable." % route.label, kind="network")
        except ValueError:
            raise LLMError("Réponse %s illisible." % route.label)
    try:
        content = data["choices"][0]["message"].get("content")
    except (KeyError, IndexError, TypeError, AttributeError):
        raise LLMError("Réponse %s inattendue." % route.label)
    return content if isinstance(content, str) else ""


# ---------------------------------------------------------------- format Anthropic (Messages API)

def _text_of(content: object) -> str:
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        return "\n".join(str(p.get("text") or "") for p in content if isinstance(p, dict) and p.get("type") == "text")
    return ""


def _image_block(part: dict) -> dict | None:
    url = str((part.get("image_url") or {}).get("url") or "")
    if url.startswith("data:") and ";base64," in url:
        head, data = url[5:].split(";base64,", 1)
        return {"type": "image", "source": {"type": "base64", "media_type": head, "data": data}}
    if url.startswith("https://"):
        return {"type": "image", "source": {"type": "url", "url": url}}   # NV : source « url »
    return None


def _user_blocks(content: object) -> list[dict]:
    if isinstance(content, str):
        return [{"type": "text", "text": content}] if content else []
    blocks = []
    for part in content if isinstance(content, list) else []:
        if not isinstance(part, dict):
            continue
        if part.get("type") == "text" and part.get("text"):
            blocks.append({"type": "text", "text": str(part["text"])})
        elif part.get("type") == "image_url":
            image = _image_block(part)
            if image is not None:
                blocks.append(image)
    return blocks


def _assistant_blocks(message: dict) -> list[dict]:
    text = _text_of(message.get("content"))
    blocks = [{"type": "text", "text": text}] if text else []
    for call in message.get("tool_calls") or []:
        function = call.get("function") or {}
        try:
            arguments = json.loads(function.get("arguments") or "{}")
        except ValueError:
            arguments = {}
        blocks.append({"type": "tool_use", "id": str(call.get("id") or ""), "name": str(function.get("name") or ""),
                       "input": arguments if isinstance(arguments, dict) else {}})
    return blocks or [{"type": "text", "text": "…"}]


def to_anthropic(messages: list[dict]) -> tuple[str, list[dict]]:
    """(système, messages) au format Anthropic. Réponses d'outils = blocs `tool_result` d'un message `user` ; deux
    messages consécutifs du même rôle sont fusionnés (alternance exigée)."""
    system, out = [], []
    for message in messages:
        role = message.get("role")
        if role == "system":
            system.append(_text_of(message.get("content")))
            continue
        if role == "assistant":
            role, blocks = "assistant", _assistant_blocks(message)
        elif role == "tool":
            role, blocks = "user", [{"type": "tool_result", "tool_use_id": str(message.get("tool_call_id") or ""),
                                     "content": _text_of(message.get("content")) or "…"}]
        else:
            role, blocks = "user", _user_blocks(message.get("content")) or [{"type": "text", "text": "…"}]
        if out and out[-1]["role"] == role:
            out[-1] = {"role": role, "content": [*out[-1]["content"], *blocks]}
        else:
            out.append({"role": role, "content": blocks})
    return "\n\n".join(s for s in system if s), out


def tools_to_anthropic(tools: list[dict]) -> list[dict]:
    converted = [{"name": t["function"]["name"], "description": t["function"].get("description", ""),
                  "input_schema": t["function"].get("parameters") or {"type": "object", "properties": {}}}
                 for t in tools if isinstance(t, dict) and isinstance(t.get("function"), dict)]
    if converted:   # cache des outils et du système (NV : forme exacte de `cache_control`)
        converted[-1] = {**converted[-1], "cache_control": {"type": "ephemeral"}}
    return converted


def from_anthropic(data: dict) -> dict:
    """Réponse Anthropic -> message assistant au format OpenAI (texte et `tool_calls`)."""
    blocks = data.get("content")
    if not isinstance(blocks, list):
        raise KeyError("content")
    text = "".join(str(b.get("text") or "") for b in blocks if isinstance(b, dict) and b.get("type") == "text")
    calls = [{"id": str(b.get("id") or ""), "type": "function",
              "function": {"name": str(b.get("name") or ""), "arguments": json.dumps(b.get("input") or {},
                                                                                      ensure_ascii=False)}}
             for b in blocks if isinstance(b, dict) and b.get("type") == "tool_use"]
    message = {"role": "assistant", "content": text or None}
    return {**message, "tool_calls": calls} if calls else message


def _anthropic_body(messages: list[dict], model: str, max_tokens: int) -> dict:
    system, converted = to_anthropic(messages)
    body = {"model": model, "max_tokens": max_tokens, "messages": converted}
    if system:
        body = {**body, "system": [{"type": "text", "text": system, "cache_control": {"type": "ephemeral"}}]}
    return body


def _chat_anthropic(api_key: str, messages: list[dict], tools: list[dict], model: str, route: Route) -> dict:
    converted = tools_to_anthropic(tools)
    body = _anthropic_body(messages, model, ANTHROPIC_MAX_TOKENS)
    body = {**body, "tools": converted} if converted else body
    try:
        data = _post_route(route, api_key, body)
    except urllib.error.HTTPError as error:
        raise _http_error(route, error, _detail(error, api_key))
    except (urllib.error.URLError, TimeoutError) as error:
        raise LLMError("%s injoignable : %s" % (route.label, error), kind="network")
    try:
        return from_anthropic(data)
    except (KeyError, TypeError, AttributeError):
        raise LLMError("Réponse %s inattendue." % route.label)


def _json_anthropic(api_key: str, messages: list[dict], model: str, max_tokens: int, route: Route) -> str:
    """Pas de mode JSON chez Anthropic : le prompt l'exige déjà ; le texte est validé par l'appelant."""
    try:
        data = _post_route(route, api_key, _anthropic_body(messages, model, max_tokens))
    except urllib.error.HTTPError as error:
        raise _http_error(route, error, None)
    except (urllib.error.URLError, TimeoutError, ConnectionError):
        raise LLMError("%s injoignable." % route.label, kind="network")
    except ValueError:
        raise LLMError("Réponse %s illisible." % route.label)
    try:
        return from_anthropic(data).get("content") or ""
    except (KeyError, TypeError, AttributeError):
        raise LLMError("Réponse %s inattendue." % route.label)
