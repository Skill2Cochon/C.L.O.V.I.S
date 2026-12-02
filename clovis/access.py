"""Accès du téléphone : table, codes d'échec, phrases, limite des propositions (spec v2-lot4 §2, sous-lot S2).

Module PUR : aucune entrée-sortie, aucun état global. Le pont de l'app tient l'état réel (`GET /v1/access`) ; ce
fichier dit seulement ce qu'un état ou un échec veut dire, et quoi dire à voix haute. Clovis n'accorde jamais rien :
il explique, propose d'ouvrir la page, et l'utilisateur accorde lui-même.
"""
from dataclasses import dataclass, replace

from . import policy


@dataclass(frozen=True)
class Access:
    """Un accès du §2.1 : `name` court (ligne de contexte), `label` avec article (phrase dite), `role` (affiché)."""

    id: str
    name: str
    label: str
    role: str
    gain: str
    required: bool


# Ordre et rôles : tableau §2.1 de notes internes (le même ordre que l'écran Autorisations).
ACCESSES = (
    Access("mic", "micro", "le micro", "Pour vous entendre.", "vous entendre", True),
    Access("post_notifications", "notifications de Clovis", "les notifications de Clovis",
           "Pour rester actif et vous prévenir.", "rester actif et vous prévenir", True),
    Access("notifications", "notifications", "l'accès aux notifications", "Pour lire et répondre à vos messages.",
           "lire et répondre à vos messages", False),
    Access("accessibility", "accessibilité", "l'accessibilité", "Pour lire l'écran et agir dans les applis.",
           "lire l'écran et agir dans les applis", False),
    Access("restricted", "paramètres restreints", "l'autorisation des paramètres restreints",
           "Android bloque cet accès pour les applis installées à la main ; il faut l'autoriser une fois.",
           "débloquer l'accessibilité et l'accès aux notifications", False),
    Access("contacts", "contacts", "l'accès aux contacts", "Pour trouver qui appeler ou écrire.",
           "trouver qui appeler ou écrire", False),
    Access("assistant_role", "rôle d'assistant", "le rôle d'assistant",
           "Pour m'ouvrir par un appui long, et pour qu'Android me confie appels et SMS.",
           "m'ouvrir par un appui long et recevoir d'Android les appels et les SMS", False),
    Access("call_log", "journal d'appels", "le journal d'appels", "Pour savoir qui a appelé.", "savoir qui a appelé",
           False),
    Access("sms_read", "lecture des SMS", "la lecture des SMS", "Pour lire vos SMS.", "lire vos SMS", False),
    Access("sms_send", "envoi de SMS", "l'envoi de SMS", "Pour envoyer un SMS après votre accord.",
           "envoyer un SMS après votre accord", False),
    Access("call", "appels", "les appels", "Pour passer un appel.", "passer un appel", False),
    Access("battery", "batterie", "l'exception de batterie", "Pour qu'Android ne coupe pas l'écoute.",
           "garder l'écoute active", False),
)
BY_ID = {item.id: item for item in ACCESSES}
ACCESS_IDS = tuple(item.id for item in ACCESSES)

# Codes d'échec du pont -> accès manquant (§2.2). `permission` : l'id vient du champ `need`, sinon de la route.
CODE_NEED = {
    "a11y_off": "accessibility",
    "listener_off": "notifications",
    "mic_off": "mic",
    "post_notifications_off": "post_notifications",
}
ACCESS_CODES = frozenset({"permission", *CODE_NEED})
ROUTE_NEED = {"contacts": "contacts", "call_log": "call_log", "sms_list": "sms_read", "send_sms": "sms_send",
              "call": "call"}
# Repli : nom lisible rendu par l'app 1.23 dans `error` pour un refus `permission` (AndroidPhoneActions).
TEXT_NEED = {"contacts": "contacts", "journal d appels": "call_log", "sms": "sms_read", "envoi de sms": "sms_send",
             "appels": "call", "telephone": "call"}
# Permissions de manifeste annoncées par le hello (repli tant que /v1/access n'existe pas, app 1.23).
HELLO_PERMISSION_NEED = {"READ_CONTACTS": "contacts", "READ_CALL_LOG": "call_log", "READ_SMS": "sms_read",
                         "SEND_SMS": "sms_send", "CALL_PHONE": "call", "RECORD_AUDIO": "mic",
                         "POST_NOTIFICATIONS": "post_notifications"}

# Ce que l'outil en échec voulait faire, pour la phrase « … pour <action> ».
TOOL_ACTION = {
    "read_screen": "lire l'écran", "tap": "agir dans les applis", "type_text": "écrire dans les applis",
    "swipe": "faire défiler l'écran", "press": "agir sur l'écran", "open_app": "ouvrir une appli",
    "open_link": "ouvrir ce lien", "list_notifications": "lire vos notifications", "find_contact": "chercher ce contact",
    "call": "passer cet appel", "send_sms": "envoyer ce SMS", "reply_message": "répondre",
    "screenshot_share": "faire la capture",
}
DEFAULT_ACTION = "faire cela"

NAG_DAILY = "daily"
NAG_SESSION = "session"
NAG_OFF = "off"
NAG_MODES = (NAG_DAILY, NAG_SESSION, NAG_OFF)
DEFAULT_NAG = NAG_DAILY

CACHE_S = 30           # l'état lu par GET /v1/access sert 30 s, puis il est relu (et à chaque échec d'outil)
RESUME_S = 120         # après « C'est bon, j'ai accès… », la reprise proposée reste dans le contexte 2 minutes
OPEN_PENDING_S = 600   # une page ouverte par Clovis attend le retour de l'utilisateur 10 minutes
ACCESS_WORDS = ("acces", "autoris", "permission")
ALL_GRANTED = "Tout est accordé."


def need_of(code: str, need: str = "", route: str = "", text: str = "") -> str | None:
    """Accès manquant derrière un code d'échec du pont ; None si l'échec n'est pas un manque d'accès."""
    if need in BY_ID:
        return need
    if need in CODE_NEED:
        return CODE_NEED[need]
    if code in CODE_NEED:
        return CODE_NEED[code]
    if code != "permission":
        return None
    return ROUTE_NEED.get(route) or TEXT_NEED.get(" ".join(policy.normalize_words(text or "")))


def _elided(word: str) -> str:
    return "d'" + word if word[:1].lower() in "aeiouyéèêàâîôûh" else "de " + word


def offer_phrase(access_id: str, tool: str) -> str:
    """Phrase dite en une fois (§2.2), SANS le point d'interrogation final : la carte d'accord l'ajoute."""
    item = BY_ID[access_id]
    action = TOOL_ACTION.get(tool, DEFAULT_ACTION)
    return "Il me manque %s pour %s. Ça me permettrait %s. Je vous ouvre la page" % (
        item.label, action, _elided(item.gain))


def neutral_phrase(access_id: str) -> str:
    """Phrase de la carte d'accès dans un tour qui a lu un contenu de tiers (F-D6) : ne cite pas l'action de l'outil.
    Sans le point d'interrogation final (la carte d'accord l'ajoute)."""
    return "Il me manque %s. Je vous ouvre la page" % BY_ID[access_id].label


def short_failure(access_id: str, tool: str) -> str:
    """Échec sans proposition (limite `access_nag` atteinte) : consigne au modèle, une phrase courte."""
    item = BY_ID[access_id]
    return ("Erreur : il manque %s pour %s. Dis-le en une phrase courte, sans proposer d'ouvrir la page." % (
        item.label, TOOL_ACTION.get(tool, DEFAULT_ACTION)))


def granted_phrase(access_id: str, action: str) -> str:
    """Phrase du retour (§2.2) : l'accès est là ; l'action d'origine est proposée, jamais relancée seule."""
    item = BY_ID[access_id]
    if action:
        return "C'est bon, j'ai %s. Je reprends : %s ?" % (item.label, action)
    return "C'est bon, j'ai %s." % item.label


def user_asked_access(request_text: str) -> bool:
    """Vrai si la demande du tour parle elle-même d'accès, d'autorisation ou de permission."""
    return any(word.startswith(ACCESS_WORDS) for word in policy.normalize_words(request_text or ""))


# ---------------------------------------------------------------- état des accès

@dataclass(frozen=True)
class AccessState:
    """État lu au pont. `granted` : id -> accordé ; un id absent est inconnu (jamais compté comme manquant)."""

    granted: tuple[tuple[str, bool], ...]
    version: int | None
    source: str        # "access" (GET /v1/access) ou "hello" (repli app 1.23)

    def missing(self) -> tuple[str, ...]:
        known = dict(self.granted)
        return tuple(item for item in ACCESS_IDS if known.get(item) is False)


def _version(value: object) -> int | None:
    return value if type(value) is int and value >= 0 else None


def state_from_access(result: object) -> AccessState | None:
    """État lu dans le résultat de `GET /v1/access` ; None s'il est illisible. Ids inconnus ignorés."""
    if not isinstance(result, dict) or not isinstance(result.get("items"), list):
        return None
    pairs = {}
    for row in result["items"]:
        if isinstance(row, dict) and row.get("id") in BY_ID and isinstance(row.get("granted"), bool):
            pairs = {**pairs, row["id"]: row["granted"]}
    return AccessState(tuple((key, pairs[key]) for key in ACCESS_IDS if key in pairs),
                       _version(result.get("access_version")), "access")


def state_from_hello(a11y: bool, listener: bool, permissions: dict, version: int | None = None) -> AccessState:
    """Repli tant que l'app ne sert pas /v1/access : accessibilité, écouteur et permissions annoncées par le hello."""
    pairs = {"accessibility": a11y is True, "notifications": listener is True}
    for name, granted in (permissions or {}).items():
        if name in HELLO_PERMISSION_NEED:
            pairs = {**pairs, HELLO_PERMISSION_NEED[name]: granted is True}
    return AccessState(tuple((key, pairs[key]) for key in ACCESS_IDS if key in pairs), _version(version), "hello")


def context_line(state: AccessState | None) -> str:
    """Une ligne pour le modèle, seulement s'il manque quelque chose (§2.2) ; "" sinon (économie de jetons)."""
    missing = state.missing() if state is not None else ()
    return "Accès manquants : %s." % ", ".join(BY_ID[item].name for item in missing) if missing else ""


# 1.29 : accès sans effet sur la lecture de l'écran ni sur les gestes (la batterie garde seulement l'écoute active).
NO_SCREEN_EFFECT = frozenset({"battery", "post_notifications"})
NO_SCREEN_EFFECT_TEXT = "sans effet sur l'écran, les gestes, les messages ni les appels"


def state_line(state: AccessState | None, now_text: str) -> str:
    """Ligne d'état pour le modèle, à CHAQUE appel en moteur app (1.29). Pure : l'heure est passée en argument."""
    if state is None:
        return "État des accès illisible à %s : n'affirme aucun manque d'accès, essaie l'outil." % now_text
    known = dict(state.granted)
    granted = ", ".join(BY_ID[item].name for item in ACCESS_IDS if known.get(item) is True) or "aucun"
    line = "État des accès lu à %s (vaut pour maintenant) : accordés : %s." % (now_text, granted)
    missing = state.missing()
    if missing:
        line += " Manquants : %s." % ", ".join(
            BY_ID[item].name + (" (" + NO_SCREEN_EFFECT_TEXT + ")" if item in NO_SCREEN_EFFECT else "")
            for item in missing)
    return line


def status_lines(state: AccessState | None) -> str:
    """Réponse de `phone_access(status)` : une ligne par manque, ou « Tout est accordé. »."""
    if state is None:
        return "État des accès illisible : le pont de Clovis ne répond pas."
    missing = state.missing()
    if not missing:
        return ALL_GRANTED
    return "\n".join("- %s (%s) : %s" % (BY_ID[item].name, item, BY_ID[item].role) for item in missing)


def newly_granted(before: AccessState | None, after: AccessState | None) -> tuple[str, ...]:
    """Ids manquants avant et accordés après (dans l'ordre de la table)."""
    if before is None or after is None:
        return ()
    now = dict(after.granted)
    return tuple(item for item in before.missing() if now.get(item) is True)


# ---------------------------------------------------------------- limite des propositions (access_nag)

@dataclass(frozen=True)
class NagLedger:
    """Mémoire des propositions : `day` (AAAA-MM-JJ) porte `proposed` et `refused` ; `never` dure toujours."""

    day: str = ""
    proposed: frozenset = frozenset()
    refused: frozenset = frozenset()
    never: frozenset = frozenset()


def rolled(ledger: NagLedger, today: str) -> NagLedger:
    """Nouveau jour : propositions et refus oubliés, « ne me le redemande plus » gardé."""
    return ledger if ledger.day == today else NagLedger(today, frozenset(), frozenset(), ledger.never)


def may_propose(ledger: NagLedger, access_id: str, mode: str, today: str,
                session: frozenset = frozenset()) -> bool:
    """Vrai si Clovis peut proposer d'ouvrir la page de cet accès maintenant.

    `daily` (défaut) : une fois par manque et par jour, un « non » vaut pour la journée ; `session` : une fois par
    manque tant que le serveur tourne ; `off` : jamais. « Ne me le redemande plus » (`never`) : jamais, quel que soit le
    mode."""
    if mode == NAG_OFF or access_id in ledger.never:
        return False
    if mode == NAG_SESSION:
        return access_id not in session
    current = rolled(ledger, today)
    return access_id not in current.proposed and access_id not in current.refused


def noted_proposal(ledger: NagLedger, access_id: str, today: str, accepted: bool) -> NagLedger:
    current = rolled(ledger, today)
    refused = current.refused if accepted else current.refused | {access_id}
    return replace(current, proposed=current.proposed | {access_id}, refused=refused)


def noted_never(ledger: NagLedger, access_id: str) -> NagLedger:
    return replace(ledger, never=ledger.never | {access_id})


def forgot_never(ledger: NagLedger, access_id: str) -> NagLedger:
    """1.61 : « Rallumer » une ligne d'accès lève le « ne plus proposer »."""
    return replace(ledger, never=ledger.never - {access_id})


def ledger_to_json(ledger: NagLedger) -> dict:
    """Forme écrite sur disque : des ids et une date, jamais de contenu ; `never_ask:<id>` pour chaque refus définitif."""
    return {"day": ledger.day, "proposed": sorted(ledger.proposed), "refused": sorted(ledger.refused),
            "never_ask": ["never_ask:%s" % item for item in sorted(ledger.never)]}


def ledger_from_json(payload: object) -> NagLedger:
    """Lecture tolérante : valeur illisible -> mémoire vide ; ids inconnus ignorés."""
    if not isinstance(payload, dict):
        return NagLedger()

    def ids(key: str, prefix: str = "") -> frozenset:
        values = payload.get(key)
        if not isinstance(values, list):
            return frozenset()
        return frozenset(v[len(prefix):] for v in values
                         if isinstance(v, str) and v.startswith(prefix) and v[len(prefix):] in BY_ID)

    day = payload.get("day")
    return NagLedger(day if isinstance(day, str) and len(day) == 10 else "", ids("proposed"), ids("refused"),
                     ids("never_ask", "never_ask:"))
