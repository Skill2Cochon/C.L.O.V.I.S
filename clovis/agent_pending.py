"""Dossiers du copilote prêts et pas encore présentés : la ligne bornée que le modèle voit, et la phrase « parle ».

Sans cette ligne, le modèle ignorait qu'un dossier attendait et le laissait se perdre. La ligne ne porte que des nombres
(combien, depuis quand), jamais un nom ni un contenu. La livraison elle-même reste faite par le code (`server`) sur la
phrase « parle », jamais par le modèle. Module sans état : `agent._pending_info()` rend (nombre, âge du plus ancien en
secondes) ou None.

17/11 (correctif 1.31) : le modèle sait aussi que le copilote vient d'appeler (« Monsieur ? ») : `agent._pending_info()`
peut rendre (nombre, âge du plus ancien, âge du plus récent), rappels prêts compris (`call_summary`) ; dans les
CALL_RECENT_S qui suivent l'appel, la ligne devient la ligne d'appel (heure et nombre, jamais un contenu). `answers_call`
reconnaît « vas-y », « qu'est-ce qu'il y a », « pourquoi tu m'as appelé » : le serveur livre alors le message par le même
chemin que « parle », sans le modèle. Après relecture : la ligne n'affirme plus l'appel (le serveur ne sait pas si l'app
a posé la question) ; serveur et prompt partagent `call_is_fresh` (rien dit par Clovis depuis) ; pas de ligne d'appel
pendant un dossier vivant ; formules ambiguës retirées.
"""
import time
from typing import TYPE_CHECKING

from . import agent_reminders, pc_call, policy

if TYPE_CHECKING:
    from .agent import Agent

LINE_MAX = 200
LINE_START = "Dossiers du copilote prêts, pas encore présentés : "
# Phrases entières qui valent « parle » (mots normalisés), après « hey » ou le nom de l'assistant en tête.
PARLE_PHRASES = frozenset({("parle",), ("parle", "moi"), ("vas", "y", "parle"), ("oui", "parle"), ("je", "t", "ecoute"),
                           ("speak",), ("talk", "to", "me"), ("go", "ahead", "speak"), ("yes", "speak"),
                           ("i", "m", "listening"), ("im", "listening")})
_LEAD = frozenset({"hey", "jarvis"})

CALL_RECENT_S = 600   # l'appel du copilote compte comme « récent » pendant 10 min
# Le serveur ne sait pas si l'app a vraiment posé « Monsieur ? » (silencieux, vibreur, Ne pas déranger, appel en cours,
# plafonds de l'app) : la ligne dit seulement depuis quand le message attend, jamais « le copilote a appelé ».
CALL_START = "Un message du copilote attend depuis "
CALL_LINE_MAX = 420
CALL_REPLY = "J'ai un message pour toi. Dis « parle » pour l'entendre."
# Réponses à l'appel du copilote (phrase ENTIÈRE, mots normalisés), en plus de PARLE_PHRASES.
# Après relecture : formules explicites seulement. Retirées car trop courantes ou ambiguës (une écoute de suite peut
# capter un fragment, et la livraison lit à voix haute le résumé d'un message de tiers) : « quoi », « présent »,
# « parles », « parlez », « je suis là », « dis-moi ». « bah » et « ben » ne valent qu'en tête de ces formules.
CALL_PHRASES = PARLE_PHRASES | frozenset({
    ("vas", "y"), ("vas", "y", "je", "t", "ecoute"), ("je", "t", "ecoute"), ("je", "vous", "ecoute"),
    ("qu", "est", "ce", "qu", "il", "y", "a"), ("qu", "est", "ce", "qui", "se", "passe"), ("qu", "y", "a", "t", "il"),
    ("pourquoi", "tu", "m", "as", "appele"), ("pourquoi", "tu", "m", "as", "appelee"), ("tu", "m", "as", "appele"),
    ("tu", "m", "as", "appelee"), ("pourquoi", "tu", "m", "appelles"), ("tu", "m", "appelles"),
    ("go", "ahead"), ("what", "is", "it"), ("whats", "up"), ("what", "s", "up"), ("what", "happened"),
    ("why", "did", "you", "call", "me"), ("did", "you", "call", "me")})
_CALL_LEAD = frozenset({"hey", "jarvis", "oui", "ben", "bah", "alors", "euh", "eh", "yes", "yeah", "well"})
# Formes passées seulement (« m'as appelé », « m'appelais ») : « tu m'appelles quand… » est une vraie demande.
_CALLED = (("m", "as", "appele"), ("m", "as", "appelee"), ("m", "appelais"))
CALLED_MAX_WORDS = 12


def is_parle(text: object) -> bool:
    """Vrai si la phrase ENTIÈRE est l'une des formules de PARLE_PHRASES (« parle plus fort » n'en est pas une)."""
    ws = policy.normalize_words(str(text or ""))
    while ws and ws[0] in _LEAD:
        ws = ws[1:]
    return tuple(ws) in PARLE_PHRASES


# 18/11 (1.32) : variantes proches de « parle », acceptées par le serveur pour livrer un dossier prêt ou dire « rien en
# attente ». `PARLE_PHRASES` (is_parle) reste fermée : elle sert au journal et à la livraison côté app.
_PARLE_VERBS = frozenset({"parle", "parles", "parlez", "parler", "speak"})
_PARLE_TAILS = frozenset({(), ("moi",), ("vite",), ("maintenant",), ("s", "il", "te", "plait"), ("s", "il", "vous", "plait"),
                          ("please",), ("now",), ("to", "me")})
NOTHING_PENDING = "Rien en attente"


def is_parle_like(text: object) -> bool:
    """Vrai pour les formules de PARLE_PHRASES et leurs variantes proches (« parles », « parlez », « parler », « parle
    moi », « parle s'il te plaît », « parle vite », « parle maintenant »), phrase ENTIÈRE après les mots de tête.
    Sert au serveur (livraison, ou réponse fixe quand rien n'attend) : « parle plus fort » ou « parle de la météo » n'en sont pas."""
    ws = policy.normalize_words(str(text or ""))
    while ws and ws[0] in _LEAD:
        ws = ws[1:]
    return tuple(ws) in PARLE_PHRASES or (bool(ws) and ws[0] in _PARLE_VERBS and tuple(ws[1:]) in _PARLE_TAILS)


def nothing_pending_reply(address_word: object) -> str:
    """« Rien en attente, monsieur. » (ou « madame ») ; « Rien en attente. » avec la forme d'adresse « aucune »."""
    form = policy.read_setting("address_form", address_word)
    return NOTHING_PENDING + ("." if form == policy.ADDRESS_NONE else ", %s." % form)


def say_nothing(agent: "Agent", copilot_obj: object, reminder_store: object, text: str,
                pc_store: object = None) -> bool:
    """Réponse fixe sans le modèle (événements `user`, `reply` sans attente de réponse, `idle`). Faux, rien d'émis, si
    l'agent est occupé ou attend un accord, ou si un dossier ou rappel est prêt (revérifié sous le verrou : le copilote
    prépare en parallèle), ou si un dossier livré est encore vivant (le « parle » répond à Clovis : le modèle décide). Ni historique ni journal : le texte ne contient aucun contenu."""
    with agent._state_lock:
        if agent._starting or agent._awaiting_confirmation or not agent._busy.acquire(blocking=False):
            return False
        try:
            if call_summary(copilot_obj, reminder_store, pc_store)[0] > 0 or agent._briefing_alive():
                return False
            agent._emit("user", {"text": text, "attachments": []})
            agent._emit("reply", {"text": nothing_pending_reply(agent._get_config().get("address_form")),
                                  "expects_answer": False})
        finally:
            agent._busy.release()
        agent._emit("idle", {})
    return True


def say_answer_on_pc(agent: "Agent", text: str) -> bool:
    """1.41 b : « oui » ou « non » nu après un message du PC : « Répondez sur le PC. » par le code, sans modèle ni carte,
    sans historique ni journal. Faux, rien d'émis, si l'agent est occupé, attend un accord ou tient un dossier vivant (le
    « oui » répond alors à ce dossier)."""
    with agent._state_lock:
        if agent._starting or agent._awaiting_confirmation or not agent._busy.acquire(blocking=False):
            return False
        try:
            if agent._briefing_alive():
                return False
            agent._emit("user", {"text": text, "attachments": []})
            agent._emit("reply", {"text": pc_call.ANSWER_ON_PC, "expects_answer": False, "pc_call": True})
        finally:
            agent._busy.release()
        agent._emit("idle", {})
    return True


def line(count: int, oldest_s: int) -> str:
    minutes = max(1, int(oldest_s) // 60)
    text = (LINE_START + "%d (le plus ancien il y a %d min). Pour les entendre : « parle »." % (count, minutes))
    return text[:LINE_MAX]


def system_extra(agent: "Agent") -> str:
    """"\\n\\n" + ligne s'il y a au moins un dossier prêt, sinon "" ; jamais d'exception."""
    source = agent._pending_info
    if source is None:
        return ""
    try:
        info = source()
    except Exception:  # la ligne est une aide : jamais de tour manqué pour elle
        return ""
    if not info or info[0] < 1:
        return ""
    try:
        called = _recent_call(agent, tuple(info))
    except Exception:  # horloge absente ou valeur absurde : l'ancienne ligne suffit
        called = ""
    return "\n\n" + (called or line(info[0], info[1]))


def call_line(count: int, at_struct: time.struct_time) -> str:
    """Ligne d'appel : heure et nombre seulement, jamais un nom, un titre ni un contenu ; coupée à CALL_LINE_MAX.
    N'affirme pas que l'app a appelé (le serveur ne le sait pas)."""
    count = max(1, int(count))
    what = ("%d dossier en attente, pas encore présenté" if count == 1
            else "%d dossiers en attente, pas encore présentés") % count
    text = (CALL_START + "%02d h %02d (%s ; l'app a pu demander « Monsieur ? »). S'il répond « parle », « vas-y », "
            "« qu'est-ce qu'il y a » ou demande pourquoi tu l'as appelé : ne dis ni que tu ne l'as pas appelé ni que tu "
            "n'as pas compris ; dis seulement « %s »") % (at_struct.tm_hour, at_struct.tm_min, what, CALL_REPLY)
    return text[:CALL_LINE_MAX]


def call_is_fresh(newest_age: object, replied_at: object, now: object) -> bool:
    """Règle unique du serveur et du prompt : le plus récent dossier (ou rappel) prêt date de moins de CALL_RECENT_S ET
    Clovis n'a rien dit depuis (`replied_at` avant l'instant où il est devenu prêt). Valeur illisible : faux."""
    try:
        age = int(newest_age)
        called_at = float(now) - age
        return 0 <= age < CALL_RECENT_S and float(replied_at or 0.0) < called_at
    except (TypeError, ValueError, OverflowError):
        return False


def _recent_call(agent: "Agent", info: tuple) -> str:
    """Ligne d'appel si `call_is_fresh` et pas de dossier vivant (`_briefing_alive`), sinon "" (ancienne ligne) : après
    une réponse de Clovis, un « vas-y » répond à SA question, le modèle ne doit pas le détourner."""
    if len(info) < 3:
        return ""
    now = agent._clock()
    if not call_is_fresh(info[2], getattr(agent, "_replied_at", 0.0), now):
        return ""
    alive = getattr(agent, "_briefing_alive", None)
    if callable(alive) and alive():
        return ""
    return call_line(int(info[0]), time.localtime(now - int(info[2])))


def answers_call(text: object, name: object = "") -> bool:
    """Vrai si la phrase ENTIÈRE répond à l'appel du copilote (« vas-y », « qu'est-ce qu'il y a », « pourquoi tu m'as
    appelé »…), après les mots de tête (« hey », le nom de l'assistant, « oui », « bah »…). Règle bornée en plus :
    12 mots au plus qui contiennent « m'as appelé » ou « m'appelais » (formes passées ; « m'appelles » seulement en
    phrase entière). « vas-y envoie le message », « parle plus fort », « quoi » ou « dis-moi » n'en sont pas."""
    ws = policy.normalize_words(str(text or ""))
    lead = _CALL_LEAD | frozenset(policy.normalize_words(str(name or "")))
    while ws and ws[0] in lead:
        ws = ws[1:]
    if not ws:
        return False
    if tuple(ws) in CALL_PHRASES:
        return True
    if len(ws) > CALLED_MAX_WORDS:
        return False
    return any(tuple(ws[i:i + len(seq)]) == seq for seq in _CALLED for i in range(len(ws) - len(seq) + 1))


def call_summary(copilot_obj: object, reminder_store: object = None, pc_store: object = None) -> tuple[int, int, int]:
    """(dossiers et rappels prêts, âge du plus ancien en s, âge du plus récent en s), comme /api/copilot/pending : rien
    (0, 0, 0) si le copilote est coupé. Nombres seulement."""
    body = copilot_obj.pending(-1, 0.0)
    if not body.get("enabled"):
        return 0, 0, 0
    ready = [*agent_reminders.pending_rows(reminder_store), *(body.get("ready") or []),
             *(pc_store.rows() if pc_store is not None else [])]
    ages = [int(r.get("age_s") or 0) for r in ready]
    return (len(ages), max(ages), min(ages)) if ages else (0, 0, 0)


def summary(copilot_obj: object) -> tuple[int, int]:
    """(dossiers prêts, âge du plus ancien en secondes) lus sur le copilote ; (0, 0) s'il est coupé."""
    ready = copilot_obj.pending(-1, 0.0).get("ready") or []
    return len(ready), max((int(r.get("age_s") or 0) for r in ready), default=0)
