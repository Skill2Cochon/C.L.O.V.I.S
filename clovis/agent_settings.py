"""2.8 : accès contrôlé de Clovis à ses propres réglages à la demande (`clovis_settings`).

Permet à l'utilisateur de demander vocalement ou par écrit à Clovis de consulter ou modifier ses réglages
(sujets ciblés du topo matinal, thèmes RSS, voix studio, langue, mémoire, style, copilote, routines, médias…)
afin de s'adapter directement à ses préférences.

Gardes strictes :
- Aucun réglage critique de sécurité/modèle (`LOCKED_SETTINGS`) n'est modifiable par l'agent.
- Toute écriture exige un tour direct de l'utilisateur sans contenu de tiers lu (`_from_user`, pas de dossier
  copilote vivant, ni écran, notification, pièce jointe, Drive, topo ou mémoire relue dans le tour).
- Aucune valeur sensible ni contenu privé dans les journaux (`public_args` masque tout hors action/clé).
"""
from __future__ import annotations

import logging
import re
from typing import TYPE_CHECKING

from . import policy, topo_news

if TYPE_CHECKING:  # pragma: no cover
    from .agent import Agent

log = logging.getLogger("clovis.settings")

TOOL_NAME = "clovis_settings"
ACTIONS = ("list", "set", "add_news_query", "remove_news_query")

LOCKED_SETTINGS = frozenset({
    "confirm_mode", "journal_mode", "journal_raw_days", "journal_days",
    "phone_backend", "onboarding_done", "onboarding_step", "onboarding_replay",
    "welcome_read", "whatsnew_seen", "llm_provider", "llm_model", "llm_base_url",
    "llm_backup", "mute_listen_llm_provider", "mute_listen_llm_model",
    "server_wakelock", "notif_levels", "copilot_apps", "mute_listen_apps",
})

ALLOWED_SETTINGS = frozenset(k for k in policy.SETTINGS if k not in LOCKED_SETTINGS)

TOOL = {
    "type": "function",
    "function": {
        "name": TOOL_NAME,
        "description": ("Lire ou modifier les réglages de Clovis (topo_news_queries, topo_news_topics, topo_auto, "
                        "topo_format, topo_length, voice_cloud_tts, ui_lang, address_form, style_mode, memory_mode, etc.)."),
        "parameters": {
            "type": "object",
            "properties": {
                "action": {"type": "string", "enum": list(ACTIONS)},
                "key": {"type": "string", "description": "Nom du réglage pour action=set"},
                "value": {"description": "Nouvelle valeur pour action=set (texte, entier ou liste)"},
                "query": {"type": "string", "description": "Sujet ciblé pour add_news_query / remove_news_query"},
            },
            "required": ["action"],
        },
    },
}

REFUSALS = {
    "systeme": "Refusé : seule une demande directe de l'utilisateur peut modifier les réglages.",
    "copilote": "Refusé : impossible de modifier les réglages pendant un dossier copilote.",
    "lu": "Refusé : ce tour a lu un contenu externe ; demande la modification des réglages dans une nouvelle requête.",
}


def offered(agent: "Agent") -> bool:
    """Offert quand le serveur a branché le callback de sauvegarde `_save_config`."""
    return getattr(agent, "_save_config", None) is not None


def tools(agent: "Agent") -> list[dict]:
    return [TOOL] if offered(agent) else []


def public_args(args: object) -> dict:
    if not isinstance(args, dict):
        return {"action": "inconnue"}
    action = args.get("action")
    out = {"action": action if action in ACTIONS else "inconnue"}
    if isinstance(args.get("key"), str) and args["key"] in ALLOWED_SETTINGS:
        out["key"] = args["key"]
    return out


def _write_refusal(agent: "Agent") -> str:
    if not getattr(agent, "_from_user", False):
        return REFUSALS["systeme"]
    if hasattr(agent, "_briefing_alive") and agent._briefing_alive():
        return REFUSALS["copilote"]
    if (getattr(agent, "_read_data", False) or getattr(agent, "_third_party", False)
            or getattr(agent, "_screen_read", False) or getattr(agent, "_attachment_read", False)
            or getattr(agent, "_recalled", False)):
        return REFUSALS["lu"]
    return ""


def _coerce(key: str, raw: object) -> object:
    spec = policy.SETTINGS[key]
    if spec.kind == "enum":
        if isinstance(raw, bool):
            if spec.values == policy.ON_OFF:
                return "on" if raw else "off"
        if isinstance(raw, str):
            low = raw.strip().lower()
            if spec.values == policy.ON_OFF and low in ("true", "1", "oui", "yes"):
                return "on"
            if spec.values == policy.ON_OFF and low in ("false", "0", "non", "no"):
                return "off"
            return raw.strip()
        return raw
    if spec.kind == "int":
        if isinstance(raw, str) and re.fullmatch(r"-?\d+", raw.strip()):
            return int(raw.strip())
        return raw
    if spec.kind == "list":
        if isinstance(raw, str):
            return [p.strip() for p in re.split(r"[,;\n]+", raw) if p.strip()]
        return raw
    if spec.kind == "text" and isinstance(raw, (list, tuple)):
        return ", ".join(str(x).strip() for x in raw if str(x).strip())
    return str(raw).strip() if spec.kind == "text" and raw is not None else raw


def _apply(agent: "Agent", key: str, value: object) -> str:
    save = getattr(agent, "_save_config", None)
    if save is None:
        return "Erreur : sauvegarde des réglages indisponible."
    clean, err = policy.check_setting(key, _coerce(key, value))
    if err is not None:
        return "Erreur : " + err
    cfg = dict(agent._get_config() or {})
    cfg[key] = clean
    save(cfg)
    log.info("reglages : %s modifie par outil", key)
    return f"Réglage mis à jour : {key} = {clean!r}."


def run(agent: "Agent", args: dict) -> str:
    if not offered(agent):
        return "Erreur : outil inconnu (%s)." % TOOL_NAME
    action = args.get("action")
    if action not in ACTIONS:
        return "Erreur : action inconnue (list, set, add_news_query ou remove_news_query)."
    cfg = dict(agent._get_config() or {})
    if action == "list":
        shown = {k: policy.setting(cfg, k) for k in sorted(ALLOWED_SETTINGS)}
        lines = [f"- {k}: {v}" for k, v in shown.items()]
        return "Réglages modifiables actuels :\n" + "\n".join(lines)
    refused = _write_refusal(agent)
    if refused:
        log.info("reglages : %s refuse", action)
        return refused
    if action == "set":
        key = str(args.get("key") or "").strip()
        if key not in ALLOWED_SETTINGS:
            if key in LOCKED_SETTINGS:
                return f"Refusé : le réglage de sécurité « {key} » ne peut être modifié que manuellement dans les Réglages."
            return f"Erreur : réglage inconnu « {key} »."
        if "value" not in args:
            return "Erreur : paramètre `value` manquant."
        return _apply(agent, key, args["value"])
    query = " ".join(str(args.get("query") or "").split())
    if not query:
        return "Erreur : paramètre `query` manquant."
    current = list(topo_news.parse_queries(policy.setting(cfg, "topo_news_queries")))
    if action == "add_news_query":
        updated = [*[q for q in current if q.lower() != query.lower()], query]
        if len(updated) > topo_news.QUERIES_MAX:
            return f"Refusé : {topo_news.QUERIES_MAX} sujets ciblés au maximum. Retire d'abord un sujet."
        return _apply(agent, "topo_news_queries", ", ".join(updated))
    remaining = [q for q in current if q.lower() != query.lower()]
    if len(remaining) == len(current):
        return f"Aucun sujet nommé « {query} » dans les recherches du topo."
    return _apply(agent, "topo_news_queries", ", ".join(remaining))
