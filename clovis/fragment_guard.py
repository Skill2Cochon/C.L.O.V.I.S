"""Écoute de suite : un bout de phrase capté juste après une question ne relance plus le micro.

Constat du 17/11 (journal du téléphone, chiffres seulement) : 22 des 38 demandes de 3 mots ou moins arrivaient juste après
une question de Clovis ; c'était du bruit ou un fragment d'une autre conversation. Le modèle répondait « je n'ai pas
compris, tu peux répéter ? », cette réponse attendait une réponse, le micro se rouvrait et la boucle repartait jusqu'au
plafond de l'app. La règle ne touche que ce cas : demande dite à la voix, de 3 mots au plus, peu après une réponse qui
attendait une réponse, ET réponse du modèle de type « pas compris ». Une vraie réponse courte (« oui », « la deuxième »,
un nombre) n'est jamais touchée tant que le modèle ne dit pas qu'il n'a pas compris. Après relecture : la règle ne
s'applique qu'à un tour sans geste ni contenu lu (`agent_loop`), et seulement si la réponse entière est la formule.
Fonctions pures, sauf `note_said`
qui pose deux instants sur l'agent (lus ailleurs par `getattr(agent, nom, 0.0)`).
"""
import re
from typing import TYPE_CHECKING

from . import policy
from .i18n import lang_of, tr

if TYPE_CHECKING:
    from .agent import Agent

# Réponse émise, voix de synthèse, 8 s d'écoute de l'app, dictée : la demande suivante arrive dans ce délai.
FOLLOW_WINDOW_S = 45
# 1.53 : fenêtre où une phrase de routine (« je pars », « bonne nuit ») reste une réponse à une question de Clovis (contrat A4).
ROUTINE_ANSWER_WINDOW_S = 120
MAX_REQUEST_WORDS = 3
MAX_MISFIRE_WORDS = 4   # 1.66 : au plus 4 mots après un réveil accidentel = faux départ, réponse muette
MAX_REPLY_WORDS = 25
# Pas de « quand tu veux » : `agent_text.expects_answer` y verrait l'invitation « tu veux » et rouvrirait le micro.
FRAGMENT_REPLY = "Je n'ai pas compris. Redis « Hey Jarvis » pour me parler."
VOICE_SOURCE = "voix"

# Après relecture : la réponse ENTIÈRE doit être la formule (ancrée au début et à la fin), jamais un compte rendu qui la
# contient (« je n'ai pas saisi le message », « je ne comprends pas pourquoi l'appli a tardé », « je n'ai pas compris
# lequel : A ou B ? »). « pas saisi » seul n'en est pas une (saisir = taper) : seulement « pas saisi ce que tu… ».
_WHAT = r"(?: (?:ta demande|ta question|ce que tu (?:as dit|dis|veux dire|demandes|voulais dire)))"
_REPEAT = (r"(?:tu peux|peux tu|tu pourrais|pourrais tu|vous pouvez|pouvez vous|vous pourriez|pourriez vous)"
           r"(?: le| me le)? (?:repeter|redire|reformuler)(?: s il te plait| s il vous plait| stp)?")
_SAID = (r"(?:je n ai |j ai |je n )?pas (?:bien |tout a fait |tres bien )?(?:compris|entendu)" + _WHAT + "?"
         r"|(?:je n ai |j ai |je n )?pas (?:bien )?saisi ce que tu (?:as dit|dis|veux dire|demandes|voulais dire)"
         r"|(?:je ne )?comprends pas" + _WHAT + "?")
_NOT_UNDERSTOOD = re.compile(
    r"^(?:(?:desole|pardon|oups|euh) )*(?:(?:" + _SAID + r")(?: (?:pardon|desole))?(?: " + _REPEAT + r")?|"
    + _REPEAT + r")$")


def not_understood(reply: object) -> bool:
    """Vrai si la réponse (MAX_REPLY_WORDS mots au plus) dit SEULEMENT que la demande n'a pas été comprise : toute la
    réponse est la formule, avec au plus « tu peux répéter ? ». Une question qui propose un choix (« ? » et « ou ») est
    toujours gardée."""
    raw = str(reply or "")
    words = policy.normalize_words(raw)
    if not words or len(words) > MAX_REPLY_WORDS:
        return False
    if "?" in raw and "ou" in words:
        return False
    return bool(_NOT_UNDERSTOOD.match(" ".join(words)))


def breaks_loop(request: object, reply: object, source: object, asked_at: float, question_at: float) -> bool:
    """Vrai si la réponse doit partir sans rouvrir le micro : demande à la voix de 1 à 3 mots, arrivée au plus
    FOLLOW_WINDOW_S après une réponse qui attendait une réponse, et réponse du modèle de type « pas compris »."""
    if source != VOICE_SOURCE or not question_at or question_at <= 0:
        return False
    count = len(policy.normalize_words(str(request or "")))
    if not 1 <= count <= MAX_REQUEST_WORDS:
        return False
    try:
        gap = float(asked_at) - float(question_at)
    except (TypeError, ValueError):
        return False
    return 0 <= gap <= FOLLOW_WINDOW_S and not_understood(reply)


def _no_question_open(asked_at: float, question_at: float) -> bool:
    """Vrai si aucune question de Clovis n'attend de réponse (cas d'un mot d'éveil : `question_at` vaut 0, ou trop vieille)."""
    if not question_at or question_at <= 0:
        return True
    try:
        gap = float(asked_at) - float(question_at)
    except (TypeError, ValueError):
        return False
    return not 0 <= gap <= FOLLOW_WINDOW_S


def wake_misfire(request: object, reply: object, source: object, asked_at: float, question_at: float) -> bool:
    """1.66 (cahier § 5.2) : demande à la voix de 1 à MAX_MISFIRE_WORDS mots, aucune question en cours, réponse du modèle
    « pas compris » (formule entière). La réponse est alors écrite sans être dite (`quiet`) et le micro reste fermé."""
    if source != VOICE_SOURCE or not _no_question_open(asked_at, question_at):
        return False
    return 1 <= len(policy.normalize_words(str(request or ""))) <= MAX_MISFIRE_WORDS and not_understood(reply)


def wake_unclear(request: object, reply: object, source: object, asked_at: float, question_at: float) -> bool:
    """1.66 : même cas avec une demande de plus de MAX_MISFIRE_WORDS mots : la réponse est dite UNE fois, sans rouvrir
    le micro (le texte du modèle reste, jamais `FRAGMENT_REPLY` qui contient « Hey Jarvis »)."""
    if source != VOICE_SOURCE or not _no_question_open(asked_at, question_at):
        return False
    return len(policy.normalize_words(str(request or ""))) > MAX_MISFIRE_WORDS and not_understood(reply)


# 22/11 : mots d'une question de reprise (« ta phrase s'arrête, tu peux la finir ? », « tu peux reformuler ? »)
# Relecture : « entendu », « phrase », « preciser » seuls ne suffisent pas (« Entendu, tu veux que je le mette à neuf
# heures ? » est une vraie question) : une demande de répéter, la formule « pas compris », ou « phrase » + finir.
_REPEAT_WORDS = frozenset({"repeter", "redire", "reformuler", "reformule"})
_UNDERSTOOD_WORDS = frozenset({"compris", "comprends", "saisi", "entendu"})
_PHRASE_CUT = frozenset({"finir", "terminer", "arrete", "arretee", "coupee"})


def is_clarify(reply: object) -> bool:
    """Vrai si la réponse est une question qui demande de répéter ou de finir la phrase (court, avec « ? »)."""
    raw = str(reply or "")
    words = policy.normalize_words(raw)
    if "?" not in raw or not 0 < len(words) <= MAX_REPLY_WORDS:
        return False
    seen = set(words)
    return bool(_REPEAT_WORDS & seen or ("pas" in seen and _UNDERSTOOD_WORDS & seen)
                or ("phrase" in seen and _PHRASE_CUT & seen))


def repeated_clarify(agent: "Agent", request: object, reply: object, source: object) -> bool:
    """Vrai si la réponse est une SECONDE question de reprise de suite (voix, au plus FOLLOW_WINDOW_S après la
    précédente, aucun geste ni contenu lu avant) : le micro ne se rouvre pas, quelle que soit la longueur de la demande."""
    if source != VOICE_SOURCE or not getattr(agent, "_last_was_clarify", False) or not is_clarify(reply):
        return False
    question_at = float(getattr(agent, "_question_at", 0.0) or 0.0)
    if question_at <= 0 or not policy.normalize_words(str(request or "")):
        return False
    try:
        gap = float(getattr(agent, "_asked_at", 0.0)) - question_at
    except (TypeError, ValueError):
        return False
    return 0 <= gap <= FOLLOW_WINDOW_S


def fragment_reply(config: dict) -> str:
    """FRAGMENT_REPLY avec le nom et la formule de réveil choisis (identique avec « Jarvis » et « Hey »)."""
    return policy.with_name(tr("fragment_reply", lang_of(config)), policy.assistant_name(config), policy.setting(config, "wake_form"))


def note_said(agent: "Agent", expects: bool, text: object = "") -> None:
    """Après une réponse émise : instant de la dernière question (0 si la réponse n'attend rien) et de la réponse.
    `_last_was_clarify` : cette réponse était une question de reprise d'un tour sans geste ni contenu lu."""
    now = agent._clock()
    agent._question_at = now if expects else 0.0
    agent._replied_at = now
    agent._last_was_clarify = bool(expects and is_clarify(text) and not getattr(agent, "_gestures", ())
                                   and not getattr(agent, "_read_data", False))
