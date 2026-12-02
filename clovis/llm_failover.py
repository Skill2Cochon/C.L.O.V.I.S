"""Fournisseur de secours (1.62, partie B) : chemin unique de tout appel au modèle fait par `llm.chat_config` et
`llm.chat_json_config`.

`llm_backup` vide (défaut) = comportement d'avant À L'OCTET PRÈS : un seul appel au principal, aucune écriture du
disjoncteur. Sinon : le principal, puis les secours dans l'ordre, UN essai chacun ; seules les pannes du fournisseur
(délai, réseau, 5xx, 429, clé refusée, crédit, modèle inconnu) font passer au suivant, jamais une erreur de forme (400,
422) ni une réponse 2xx inattendue. Tous en échec : l'erreur du PRINCIPAL remonte.

Vie privée : la bascule envoie la conversation à une autre société ; elle n'a lieu que vers un fournisseur que
l'utilisateur a lui-même mis dans `llm_backup`. Le journal ne dit jamais un contenu, une clé ni un corps d'erreur.
"""
import contextlib
import logging
import threading
import time
from typing import Callable

from . import key_health, policy, providers

log = logging.getLogger("clovis.llm")

BREAKER_FAILS = 3          # échecs de suite du principal avant que le secours passe en tête
BREAKER_OPEN_S = 600       # 10 minutes
FAILOVER_KINDS = frozenset({"network", "rate", "bad_key", "no_credit", "bad_model"})
PHRASE = "Mon cerveau principal ne répond pas, je passe sur le secours."
CLOCK: Callable[[], float] = time.monotonic
NOTIFIER: Callable[[str, dict], None] | None = None   # posé par le serveur : bus.emit


class Breaker:
    """Disjoncteur pur : `failure(now)` après un échec du principal, `success()` après un succès."""

    def __init__(self) -> None:
        self.fails = 0
        self.opened_at: float | None = None

    def failure(self, now: float) -> None:
        self.fails += 1
        if self.fails >= BREAKER_FAILS:
            self.opened_at = now

    def success(self) -> None:
        self.fails, self.opened_at = 0, None

    def is_open(self, now: float) -> bool:
        return self.opened_at is not None and now - self.opened_at < BREAKER_OPEN_S


BREAKER = Breaker()
_state = {"switched": False, "announced": False}
_local = threading.local()


def reset() -> None:
    """Remet disjoncteur et mémoire de la phrase à zéro (démarrage, tests)."""
    BREAKER.success()
    _state.update(switched=False, announced=False)


@contextlib.contextmanager
def speaking(flag: bool):
    """Dans ce bloc (fil courant), la phrase de bascule peut être dite. Hors bloc : jamais (écoute, copilote, style...)."""
    before = getattr(_local, "speak", False)
    _local.speak = bool(flag)
    try:
        yield
    finally:
        _local.speak = before


def chosen_config(config: dict, provider: str, model: str) -> dict:
    """Configuration d'un appelant qui choisit son propre fournisseur (écoute muette). Il hérite du secours SEULEMENT si ce
    fournisseur est le principal ; sinon aucun secours (vie privée, B12)."""
    inherits = provider == policy.setting(config, "llm_provider")
    return {**config, "llm_provider": provider, "llm_model": model,
            "llm_backup": list(policy.setting(config, "llm_backup")) if inherits else []}


def _notify(kind: str, data: dict) -> None:
    if NOTIFIER is None:
        return
    try:
        NOTIFIER(kind, data)
    except Exception as error:   # un événement raté ne doit jamais faire échouer l'appel au modèle
        log.warning("modèle : événement %s non émis (%s)", kind, type(error).__name__)


def _attempt(provider: str, run: Callable[[dict], object], cfg: dict) -> object:
    """Un essai : écrit l'état de la clé (A7b) puis rend le résultat ou relève l'erreur telle quelle."""
    try:
        result = run(cfg)
    except Exception as error:
        kind = getattr(error, "kind", None)
        if isinstance(kind, str) and kind in FAILOVER_KINDS:
            key_health.note(provider, kind)
        raise
    key_health.note(provider, "ok")
    return result


def _backup_config(config: dict, provider: str) -> dict:
    return {**config, "llm_provider": provider, "llm_model": providers.get(provider).default_model}


def _usable_backups(config: dict, principal: str) -> list[str]:
    usable = []
    for backup in policy.setting(config, "llm_backup"):
        if backup == principal or backup == providers.CUSTOM or backup in usable:
            continue
        if not providers.key_for(config, backup, policy.setting(config, "llm_base_url")):
            log.info("modèle : secours %s sans clé, sauté", backup)
            continue
        usable.append(backup)
    return usable


def _is_failover(error: Exception) -> bool:
    return getattr(error, "kind", None) in FAILOVER_KINDS


def call(config: dict, run: Callable[[dict], object]) -> object:
    """Exécute `run(cfg)` pour le principal puis, au besoin, pour les secours. `cfg` est la configuration à utiliser."""
    principal = policy.setting(config, "llm_provider")
    if not policy.setting(config, "llm_backup"):
        return _attempt(principal, run, config)   # comportement d'avant : un appel, aucune écriture du disjoncteur
    backups = _usable_backups(config, principal)
    if not backups:
        return _attempt(principal, run, config)
    now = CLOCK()
    order = [*backups, principal] if BREAKER.is_open(now) else [principal, *backups]
    principal_error: Exception | None = None
    for provider in order:
        is_principal = provider == principal
        try:
            result = _attempt(provider, run, config if is_principal else _backup_config(config, provider))
        except Exception as error:
            if is_principal:
                principal_error = error
                if not _is_failover(error):
                    raise   # erreur de forme, réponse inattendue, clé absente : on ne bascule pas
                BREAKER.failure(CLOCK())
                _switched_from(principal, order, error)
            continue
        if is_principal:
            _principal_ok(principal)
        return result
    if principal_error is not None:
        raise principal_error
    raise RuntimeError("aucun fournisseur essayé")


def _principal_ok(principal: str) -> None:
    if _state["switched"]:
        log.info("modèle : retour sur %s", principal)
    BREAKER.success()
    _state.update(switched=False, announced=False)


def _switched_from(principal: str, order: list[str], error: Exception) -> None:
    """Le principal vient d'échouer pour une panne : journal, événement, et phrase une fois par panne."""
    target = next((p for p in order if p != principal), "")
    reason = str(getattr(error, "kind", ""))
    _state["switched"] = True
    log.info("modèle : bascule %s → %s (%s)", principal, target, reason)
    _notify("llm_failover", {"from": principal, "to": target, "reason": reason})
    if getattr(_local, "speak", False) and not _state["announced"]:
        _state["announced"] = True
        _notify("reply", {"text": PHRASE, "expects_answer": False})
