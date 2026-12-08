"""Langues de l'interface : liste, résolution de la langue, phrases fixes du serveur.

Règle UNIQUE de résolution (contrat de traduction, 02/12/2026), appliquée ici seulement :
  - réglage `ui_lang` = un code de LANGS : c'est la langue ;
  - réglage `auto` : la langue du système (`navigator.language` dans la page, `Locale` côté Android) :
      `fr*` -> `fr` ; `pt*` -> `pt-BR` ; `zh*` -> `zh-CN` ; un code de LANGS (sans tenir compte de la casse
      ni de la région : `es-MX` -> `es`) -> ce code ; tout le reste -> `en`.
La page ne résout rien : elle demande `GET /api/lang?sys=<navigator.language>` et reçoit la langue résolue.
"""
from __future__ import annotations

import re
from urllib.parse import parse_qs

AUTO = "auto"
DEFAULT_LANG = "en"
# Anglais d'abord (défaut), puis français, puis la phase 2.
LANGS = ("en", "fr", "es", "pt-BR", "hi", "id", "zh-CN", "ru", "de", "ja")

_BY_LOWER = {code.lower(): code for code in LANGS}
_ALIASES = {"fr": "fr", "pt": "pt-BR", "zh": "zh-CN", "in": "id"}   # `in` : ancien code Java d'Android pour l'indonésien


def system_lang(system_tag: str | None) -> str:
    """Langue prise en charge la plus proche d'une étiquette système (`fr-BE`, `pt_PT`, `zh-TW`…), sinon `en`."""
    tag = str(system_tag or "").strip().replace("_", "-").lower()
    if not tag:
        return DEFAULT_LANG
    if tag in _BY_LOWER:
        return _BY_LOWER[tag]
    return _ALIASES.get(tag.split("-", 1)[0]) or _BY_LOWER.get(tag.split("-", 1)[0], DEFAULT_LANG)


def resolve_lang(ui_lang: str | None, system_tag: str | None) -> str:
    """Langue effective : le réglage `ui_lang` s'il est un code connu, sinon celle du système (voir l'en-tête)."""
    if ui_lang in LANGS:
        return ui_lang
    return system_lang(system_tag)


# Phrases fixes du serveur (parlées ou affichées) : clé -> texte, avec {variables} de str.format.
# Clés Python ajoutées par la couche parlée.
T: dict[str, dict[str, str]] = {"en": {}, "fr": {}}


def tr(key: str, lang: str | None = None, **variables) -> str:
    """Texte de `key` dans `lang`, repli : langue -> `en` -> la clé elle-même ; `{variables}` remplacées."""
    text = (T.get(lang or DEFAULT_LANG) or {}).get(key)
    if text is None:
        text = T[DEFAULT_LANG].get(key, key)
    if variables:
        try:
            return text.format(**variables)
        except (KeyError, IndexError, ValueError):
            return text
    return text


# --- Phrases dites par le serveur (couche parlée) ---
T["en"].update({
    "queue_no_answer": "No answer, I'm dropping it.",
    "queue_full": "I already have five requests waiting: I'm not taking this one.",
    "queue_cancel_all": "Everything is cancelled.",
    "queue_card_prompt": "Answer yes or no to the card.",
    "queue_stopped": "Stopped.",
    "queue_voice_unverified": "Voice approval not verified. Tap the card to accept.",
    "reply_sent": "Message sent to {name}.",
    "reply_uncertain": "I can't confirm the message to {name} went out. Check in {app}.",
    "reply_expired": "Your reply to {name} was not sent.",
    "reply_erased": "Okay, your reply to {name} is erased.",
    "fragment_reply": "I didn't understand. Say \"Hey Jarvis\" again to talk to me.",
    "loop_max_steps": "I reached the limit of {steps} steps. I'm stopping here.",
    "card_beep": "{summary}? After the beep, say yes or no.",
    "ack_noted": "Noted.",
    "reminders_off": "Reminders are turned off in settings.",
    "screen_a11y_off": "Clovis accessibility is not enabled. Open Settings → What I can do → Accessibility, then turn on Clovis in Android Accessibility.",
    "screen_bridge_down": "The Clovis app is not responding. Open Clovis on your phone and try again.",
    "screen_permission_off": "This Android permission is not granted yet. Open Settings → What I can do to enable it.",
    "screen_listener_off": "Notification access is not enabled for Clovis. Turn it on in Settings → What I can do.",
    "screen_mic_off": "Microphone access is not granted for Clovis. Turn it on in Android app permissions.",
    "screen_notif_off": "Android notifications are turned off for Clovis. Enable them in Android app settings.",
})
T["fr"].update({
    "queue_no_answer": "Sans réponse, j'abandonne.",
    "queue_full": "J'ai déjà cinq demandes en attente : je ne prends pas celle-ci.",
    "queue_cancel_all": "Tout est annulé.",
    "queue_card_prompt": "Répondez oui ou non à la carte.",
    "queue_stopped": "Arrêté.",
    "queue_voice_unverified": "Accord à la voix non vérifié. Acceptez au doigt sur la carte.",
    "reply_sent": "Message envoyé à {name}.",
    "reply_uncertain": "Je n'ai pas la confirmation de l'envoi à {name}. Vérifiez dans {app}.",
    "reply_expired": "Votre réponse à {name} n'a pas été envoyée.",
    "reply_erased": "D'accord, votre réponse à {name} est effacée.",
    "fragment_reply": "Je n'ai pas compris. Redis « Hey Jarvis » pour me parler.",
    "loop_max_steps": "J'ai atteint la limite de {steps} étapes. Je m'arrête ici.",
    "card_beep": "{summary} ? Après le bip, réponds oui ou non.",
    "ack_noted": "Noté.",
    "reminders_off": "Les rappels sont coupés dans les réglages.",
    "screen_a11y_off": "L'accessibilité de Clovis n'est pas activée. Ouvrez Clovis, Réglages, Ce que je sais faire, ligne Accessibilité, puis activez Clovis dans l'écran Accessibilité d'Android.",
    "screen_bridge_down": "L'application Clovis ne répond pas. Rouvrez Clovis sur votre téléphone puis réessayez.",
    "screen_permission_off": "Cette autorisation Android n'est pas encore accordée. Ouvrez Réglages → Ce que je sais faire.",
    "screen_listener_off": "L'accès aux notifications n'est pas activé pour Clovis. Activez-le dans Réglages → Ce que je sais faire.",
    "screen_mic_off": "L'accès au micro n'est pas accordé à Clovis. Activez-le dans les autorisations Android.",
    "screen_notif_off": "Les notifications Android sont coupées pour Clovis. Réactivez-les dans les réglages Android.",
})

# Nom de chaque langue DANS sa langue : c'est ce que le modèle lit dans la consigne « réponds en ... ».
LANG_NAMES = {"en": "English", "fr": "français", "es": "español", "pt-BR": "português do Brasil", "hi": "हिन्दी",
              "id": "Bahasa Indonesia", "zh-CN": "简体中文", "ru": "русский", "de": "Deutsch", "ja": "日本語"}
# Étiquette de la langue du système, quand le serveur la connaît (réglage `ui_lang` = `auto`) ; vide : anglais.
SYSTEM_TAG_KEY = "system_lang"
FALLBACK_SYSTEM_TAG = ""


def lang_of(config: object) -> str:
    """Langue résolue de l'utilisateur (contrat i18n) : réglage `ui_lang`, sinon langue du système, sinon `en`."""
    data = config if isinstance(config, dict) else {}
    tag = data.get(SYSTEM_TAG_KEY) or FALLBACK_SYSTEM_TAG
    return resolve_lang(str(data.get("ui_lang", AUTO)), tag if isinstance(tag, str) else "")


def output_language_rule(lang: str) -> str:
    """Consigne courte pour les prompts d'analyse (dossier copilote, portrait de style) : le texte produit pour
    l'utilisateur est dans sa langue, le reste du prompt reste en français. Vide en français."""
    if lang == "fr":
        return ""
    return ("\n\nLangue : le texte que tu rédiges pour l'utilisateur (résumé, lignes) est en %s, même si ces consignes "
            "sont en français ; les valeurs fixes du JSON (catégories, urgence, clés) ne changent pas."
            % LANG_NAMES.get(lang, LANG_NAMES[DEFAULT_LANG]))


_TAG_OK = re.compile(r"[A-Za-z]{2,3}(?:[-_][A-Za-z0-9]{2,8}){0,2}")


def lang_route(query: str, load_config, save_config) -> dict:
    """`GET /api/lang?sys=<navigator.language>` (sans clé : ni secret ni effet autre que `system_lang`) -> `{"lang": résolue}`.
    Enregistre l'étiquette système sous `system_lang` (lue par le prompt de l'agent, agent_prompt.SYSTEM_TAG_KEY)."""
    tag = (parse_qs(query).get("sys") or [""])[0][:35]
    config = load_config()
    if _TAG_OK.fullmatch(tag) and config.get("system_lang") != tag:
        config = save_config({**config, "system_lang": tag})
    return {"lang": resolve_lang(config.get("ui_lang", AUTO), tag)}
