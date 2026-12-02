"""Copilote : quelles notifications sont des messages PRIVÉS d'une app surveillée.

Se tromper vers « groupe » fait perdre un message privé en silence ; se tromper vers « privé » pose une question
inutile. Les règles de groupe restent donc étroites (heuristiques non vérifiées sur une vraie notification de
groupe) et chaque exclusion est journalisée par le nom de la règle seulement.
"""
import hashlib
import re
import unicodedata
from dataclasses import dataclass

from . import notif_levels, policy

GMAIL = "com.google.android.gm"
DEFAULT_APPS = frozenset({
    "com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging",
    "org.telegram.messenger", "org.thoughtcrime.securesms", "com.facebook.orca", "com.instagram.android", GMAIL,
})
EXCLUDED_APPS = frozenset({"com.discord", "com.microsoft.office.outlook"})   # jamais un dossier analysé par le modèle
LISTENED_LEVELS = frozenset({notif_levels.INFORM, notif_levels.IMPORTANT})
APP_LABELS = {
    "com.whatsapp": "WhatsApp", "com.whatsapp.w4b": "WhatsApp Business", "com.google.android.apps.messaging": "Messages",
    "org.telegram.messenger": "Telegram", "org.thoughtcrime.securesms": "Signal", "com.facebook.orca": "Messenger",
    "com.instagram.android": "Instagram", GMAIL: "Gmail",
}
# Préfixes « Mot : texte » qui ne sont pas un nom d'expéditeur (typographie française, en-têtes de courriel).
NOT_A_SENDER = frozenset({
    "note", "rappel", "ps", "info", "objet", "re", "fw", "tr", "question", "attention", "bonjour", "salut",
    "urgent", "important", "adresse", "heure", "date", "lieu",
})
WHATSAPP_PACKAGES = frozenset({"com.whatsapp", "com.whatsapp.w4b"})
WHATSAPP_TITLES = frozenset({"whatsapp", "whatsapp business"})
INSTAGRAM = "com.instagram.android"
GOOGLE_MESSAGES = "com.google.android.apps.messaging"
CHANNEL_PACKAGES = frozenset({"org.telegram.messenger", "org.thoughtcrime.securesms", "com.facebook.orca"})
NAME_CHECKED = frozenset({GOOGLE_MESSAGES, GMAIL})   # paquets dont l'expéditeur se vérifie dans le carnet
MAX_SENDER = 120
MAX_LINE = 400
PUSH_MAX_MESSAGES = 15
PUSH_MAX_TITLE = 120
PUSH_MAX_BODY = 8000
PUSH_RECENT_MS = 10 * 60 * 1000
PUSH_EVENTS = frozenset({"posted", "removed", "call"})

_COUNTER = re.compile(r"\(\d+ (?:messages?|nouveaux messages)\)", re.IGNORECASE)
_SENDER_LINE = re.compile(r"^([^:\n]{1,40}?) ?: \S")
_COLON_IN_TITLE = re.compile(r"\S ?: \S")


def watched_apps(config: dict) -> frozenset[str]:
    """Messageries dont le copilote fait un dossier : celles de niveau `inform` ou `important` dans `notif_levels`
    (1.48 ; sans `notif_levels`, déduit de l'ancien `copilot_apps`), moins les exclues et les bloquées."""
    levels = notif_levels.levels_of(config)
    chosen = frozenset(name for name in DEFAULT_APPS if levels.get(name, notif_levels.IGNORE) in LISTENED_LEVELS)
    return frozenset(name for name in chosen if name not in EXCLUDED_APPS and not policy.is_blocked(name))


@dataclass(frozen=True)
class Incoming:
    conv_key: str            # sha256 hex (16 car.) de "package|tag" (WhatsApp) ou "package|title" (autres)
    notif_key: str           # champ Termux "key" (sert à l'annulation)
    package: str
    sender: str              # titre affiché, ≤ 120 car.
    texts: tuple[str, ...]   # lignes du message, chacune ≤ 400 car.
    when: int                # champ "when" (ms), 0 si absent
    weak: bool = False       # résumé WhatsApp à tag vide : sa clé Termux est la même pour tout WhatsApp
    context: tuple[str, ...] = ()    # poussée : lignes de contexte (« Vous : … », lignes anciennes), jamais nouvelles
    own_last: bool = False           # poussée : la ligne la plus récente est de l'utilisateur (il a répondu)
    seen: tuple[str, ...] = ()       # poussée : toutes les lignes, pour que le sondage ne les croie pas nouvelles


def plain_title(title: str) -> str:
    """Titre sans compteur « (2 messages) » (forme de la règle G2), espaces réduits."""
    cleaned = " ".join(_COUNTER.sub(" ", title).split())
    return cleaned or title.strip()


def title_key(package: str, title: str) -> str:
    """Clé de conversation par paquet + titre (compteur retiré) : celle d'un résumé seul."""
    return hashlib.sha256((package + "|" + plain_title(title)).encode("utf-8")).hexdigest()[:16]


def _sender_prefixes(lines: list[str]) -> list[str]:
    found = []
    for line in lines:
        match = _SENDER_LINE.match(line.strip())
        if match:
            found.append(policy.plain_name(match.group(1)))
    return found


def group_rule(package: str, title: str, content: str, lines: list[str]) -> str | None:
    """Nom de la règle de groupe qui s'applique ("G1".."G5"), ou None (privé)."""
    g1 = bool(_COLON_IN_TITLE.search(title)) and package != INSTAGRAM  # Instagram : « compte: Expéditeur »
    prefixes = _sender_prefixes(lines)
    g3 = len(prefixes) >= 2 and len(set(prefixes)) >= 2 and not NOT_A_SENDER.intersection(prefixes)
    if g1:
        return "G1"
    if _COUNTER.search(title) and g3:
        return "G2"
    if g3:
        return "G3"
    if package == GOOGLE_MESSAGES and ", " in title:
        return "G4"
    if package in CHANNEL_PACKAGES and title.strip().lower().endswith(("(canal)", "(channel)")):
        return "G5"
    return None


def is_group(package: str, title: str, content: str, lines: list[str]) -> bool:
    return group_rule(package, title, content, lines) is not None


def _lines_of(item: dict) -> list[str]:
    raw = item.get("lines")
    if isinstance(raw, list):
        return [str(line).strip() for line in raw if str(line).strip()]
    return []


def _when(item: dict) -> int:
    try:
        return int(item.get("when") or 0)
    except (TypeError, ValueError):
        return 0


def evaluate(item: dict, apps: frozenset[str], allow_untagged: bool = False) -> tuple[Incoming | None, str | None]:
    """(Incoming | None, règle de groupe ayant exclu | None).

    `allow_untagged` : entrée WhatsApp à `tag` vide acceptée parce qu'elle est SEULE (le relevé du téléphone montre
    deux entrées identiques pour une conversation privée : le résumé à tag vide et la conversation à tag rempli).
    Une entrée seule est plus incertaine : un contenu de la forme « Nom : texte » est alors écarté (règle G6).
    """
    package = str(item.get("packageName") or "")
    if package not in apps or policy.is_blocked(package):
        return None, None
    title = str(item.get("title") or "").strip()
    content = str(item.get("content") or "").strip()
    lines = _lines_of(item)
    tag = str(item.get("tag") or "").strip()
    if not title or (not content and not lines):
        return None, None
    if package in WHATSAPP_PACKAGES:
        lowered = title.lower()
        if lowered in WHATSAPP_TITLES or "nouveaux messages" in lowered or "new messages" in lowered:
            return None, None
        if not tag and not allow_untagged:
            return None, None
    if package == INSTAGRAM and not tag.startswith("direct|"):
        return None, None
    rule = group_rule(package, title, content, lines)
    if rule is None and package in WHATSAPP_PACKAGES and not tag and _sender_prefixes([content])[:1]:
        if not NOT_A_SENDER.intersection(_sender_prefixes([content])):
            rule = "G6"
    if rule is not None:
        return None, rule
    # WhatsApp : le tag identifie la conversation (deux contacts de même nom restent distincts) ; le titre
    # (compteur retiré) ne sert que pour un résumé seul.
    weak = package in WHATSAPP_PACKAGES and not tag
    if package in WHATSAPP_PACKAGES and tag:
        conv_key = hashlib.sha256((package + "|" + tag).encode("utf-8")).hexdigest()[:16]
    else:
        conv_key = title_key(package, title)
    title = plain_title(title)
    texts = lines or [content]
    notif_key = str(item.get("key") or "%s:%s" % (package, item.get("id")))
    return Incoming(
        conv_key=conv_key, notif_key=notif_key, package=package, sender=title[:MAX_SENDER],
        texts=tuple(text[:MAX_LINE] for text in texts), when=_when(item), weak=weak,
    ), None


def classify(item: dict, apps: frozenset[str], allow_untagged: bool = False) -> Incoming | None:
    """Incoming si c'est un message PRIVÉ d'une app surveillée, sinon None."""
    return evaluate(item, apps, allow_untagged)[0]


def norm_text(text: object) -> str:
    """Texte comparable avant toute empreinte : NFC, espaces réduits, coupé à MAX_LINE."""
    return " ".join(unicodedata.normalize("NFC", str(text or "")).split())[:MAX_LINE]


# ------------------------------------------------------------------ poussée (POST /api/copilot/notify)

def _is_int(value: object) -> bool:
    return type(value) is int


def _text_field(body: dict, key: str, limit: int, required: bool = False) -> str | None:
    value = body.get(key, "")
    if not isinstance(value, str) or len(value) > limit or (required and not value.strip()):
        return None
    return value


def _valid_message(raw: object) -> dict | None:
    if not isinstance(raw, dict):
        return None
    sender, text = _text_field(raw, "sender", PUSH_MAX_TITLE), _text_field(raw, "text", MAX_LINE)
    when, own = raw.get("time", 0), raw.get("self", False)
    if sender is None or text is None or not _is_int(when) or not isinstance(own, bool):
        return None
    return {"sender": sender, "text": text, "time": when, "self": own}


def _valid_posted(body: dict) -> dict | None:
    key, package = _text_field(body, "key", 400, True), _text_field(body, "package", 200, True)
    title, tag = _text_field(body, "title", PUSH_MAX_TITLE, True), _text_field(body, "tag", 400)
    text, conversation = _text_field(body, "text", MAX_LINE), _text_field(body, "conversation", PUSH_MAX_TITLE)
    group, posted_at, raw_messages = body.get("group", False), body.get("posted_at"), body.get("messages", [])
    if None in (key, package, title, tag, text, conversation) or not isinstance(group, bool) or not _is_int(posted_at):
        return None
    if not isinstance(raw_messages, list) or len(raw_messages) > PUSH_MAX_MESSAGES:
        return None
    messages = [_valid_message(raw) for raw in raw_messages]
    if any(message is None for message in messages) or not (messages or text.strip()):
        return None
    return {"event": "posted", "key": key, "package": package, "tag": tag, "posted_at": posted_at, "title": title,
            "text": text, "conversation": conversation, "group": group, "messages": messages}


def validate_push(body: object) -> dict | None:
    """Corps normalisé d'une poussée, ou None (400). Toute borne dépassée refuse : rien n'est tronqué ici."""
    if not isinstance(body, dict) or body.get("event") not in PUSH_EVENTS:
        return None
    event = body["event"]
    if event == "call":
        return {"event": "call"}
    if event == "removed":
        key, package = _text_field(body, "key", 400, True), _text_field(body, "package", 200, True)
        return None if key is None or package is None else {"event": "removed", "key": key, "package": package}
    return _valid_posted(body)


def _conversation_key(package: str, tag: str, title: str) -> str:
    """MÊME calcul que pour le sondage : paquet + tag pour WhatsApp, titre sans compteur sinon."""
    if package in WHATSAPP_PACKAGES and tag:
        return hashlib.sha256((package + "|" + tag).encode("utf-8")).hexdigest()[:16]
    return title_key(package, title)


def _push_messages(payload: dict) -> list[dict]:
    return payload["messages"] or [{"sender": payload["title"], "text": payload["text"],
                                    "time": payload["posted_at"], "self": False}]


def _push_lines(payload: dict, min_ms: int, now_ms: int) -> tuple[list[str], list[str], list[str], bool]:
    """(nouvelles candidates, contexte, toutes les lignes, dernière ligne à l'utilisateur).

    Une ligne de contexte qui contient un code, un secret ou une donnée bancaire n'entre jamais dans le contexte (elle
    partirait au modèle d'analyse) ; elle reste dans « toutes les lignes » pour l'anti-doublon."""
    fresh, context, seen, own_last = [], [], [], False
    for message in _push_messages(payload):
        text = norm_text(message["text"])
        if not text:
            continue
        when, own_last = message["time"], message["self"]
        seen.append(text)
        old = when > 0 and (when < min_ms or now_ms - when > PUSH_RECENT_MS)
        if not (message["self"] or old):
            fresh.append(text)
        elif not policy.looks_sensitive_message("", text):
            context.append(("Vous : " + text) if message["self"] else text)
    return fresh, context, seen, own_last


def _several_senders(payload: dict) -> bool:
    """Vrai si les messages qui ne sont pas de l'utilisateur ont au moins deux expéditeurs distincts (groupe)."""
    names = {policy.plain_name(message["sender"]) for message in payload["messages"] if not message["self"]}
    return len(names - {""} - NOT_A_SENDER) >= 2


def evaluate_push(payload: dict, apps: frozenset[str], min_ms: int, now_ms: int) -> tuple[Incoming | None, str | None]:
    """(Incoming | None, règle de groupe ayant exclu | None) pour une poussée `posted` validée.

    `min_ms` : une ligne plus ancienne (démarrage du serveur − 60 s) ou de plus de 10 min ne sert que de contexte."""
    package = payload["package"]
    if package not in apps or policy.is_blocked(package):
        return None, None
    title, tag = payload["title"].strip(), payload["tag"].strip()
    if payload["group"]:
        return None, "group"
    if package in WHATSAPP_PACKAGES:
        lowered = title.lower()
        if lowered in WHATSAPP_TITLES or "nouveaux messages" in lowered or "new messages" in lowered:
            return None, None
    if package == INSTAGRAM and not tag.startswith("direct|"):
        return None, None
    rule = group_rule(package, title, "", [])
    if rule is None and _several_senders(payload):   # appli sans drapeau de groupe (ancien SDK) : expéditeurs
        rule = "G3"
    if rule is not None:
        return None, rule
    return push_incoming(payload, min_ms, now_ms), None


def push_incoming(payload: dict, min_ms: int, now_ms: int) -> Incoming:
    """Incoming d'une poussée `posted` validée, sans aucun filtre (le tri 1.48 décide avant)."""
    package, title, tag = payload["package"], payload["title"].strip(), payload["tag"].strip()
    fresh, context, seen, own_last = _push_lines(payload, min_ms, now_ms)
    return Incoming(
        conv_key=_conversation_key(package, tag, title), notif_key=payload["key"], package=package,
        sender=plain_title(title)[:MAX_SENDER], texts=tuple(fresh), when=payload["posted_at"],
        weak=package in WHATSAPP_PACKAGES and not tag, context=tuple(context), own_last=own_last, seen=tuple(seen),
    )


def push_is_group(payload: dict, messaging: bool) -> bool:
    """Groupe : drapeau Android ; pour une messagerie, aussi les règles G1 à G5 et plusieurs expéditeurs."""
    if payload["group"]:
        return True
    if not messaging:
        return False
    return group_rule(payload["package"], payload["title"].strip(), "", []) is not None or _several_senders(payload)


def push_generic_title(payload: dict) -> bool:
    """Titre générique (WhatsApp : « WhatsApp », « 3 nouveaux messages »), ou Instagram hors messages directs."""
    package, title, tag = payload["package"], payload["title"].strip(), payload["tag"].strip()
    lowered = title.lower()
    if package in WHATSAPP_PACKAGES:
        return lowered in WHATSAPP_TITLES or "nouveaux messages" in lowered or "new messages" in lowered
    return package == INSTAGRAM and not tag.startswith("direct|")


def messaging_item(config: dict, item: dict, names: frozenset[str] | None) -> bool:
    """Champ `messaging` d'un événement `notification` : appli de messagerie surveillée, message non sensible, et pour
    Gmail un expéditeur du carnet. Indépendant de l'interrupteur du copilote. `names` : noms du carnet (plain_name)."""
    package = str(item.get("packageName") or "")
    if package not in watched_apps(config):
        return False
    title = str(item.get("title") or "")
    body = "\n".join([str(item.get("content") or ""), *_lines_of(item)])
    if policy.looks_sensitive_message(title, body, package, names):
        return False
    if package == GMAIL:
        return names is not None and policy.plain_name(plain_title(title)) in names
    return True
