"""Fonctions pures sur les textes de l'agent : noms dictés, réponse qui attend une suite, citations d'un tiers, arguments d'outil.

Déplacé de `agent.py` sans changement ; `agent` ré-exporte chaque nom (agent.expects_answer, agent._find_contacts…).
"""
import difflib
import json
import re
import unicodedata

from . import llm, policy


TEXT_ARG_TOOLS = frozenset({"type_text", "send_sms", "device", "reply_message"})
# Outils dont le texte n'est JAMAIS écrit (journal, note des gestes) : une réponse dictée à un tiers (lot 1.17).
UNLOGGED_TEXT_TOOLS = frozenset({"reply_message"})
UNLOGGED_TEXT = "[réponse non journalisée]"
# Un tour encore dans l'historique a cité un tiers : la réponse d'un tour suivant n'est remplacée par le marqueur que
# si ce tour a tapé, envoyé ou copié un texte, ou si elle reprend une suite de QUOTE_RUN_WORDS mots du texte cité.
QUOTE_RUN_WORDS = 3


CONTACT_RESULTS = 6
CONTACT_CUTOFF = 0.55


def _plain(text: str) -> str:
    """Minuscules sans accents, pour comparer des noms dictés et des noms écrits."""
    decomposed = unicodedata.normalize("NFD", text.lower())
    return "".join(char for char in decomposed if unicodedata.category(char) != "Mn")


def _find_contacts(wanted: str, contacts: list[dict]) -> str:
    """Contacts dont le nom contient le texte, sinon ceux dont un mot du nom lui ressemble."""
    target = _plain(wanted).strip()
    named = [c for c in contacts if c.get("name")]
    exact = [c for c in named if target and target in _plain(str(c["name"]))]
    if exact:
        return "\n".join("%s : %s" % (c["name"], c.get("number")) for c in exact[:CONTACT_RESULTS])
    scored = []
    for contact in named:
        words = _plain(str(contact["name"])).split()
        best = max((difflib.SequenceMatcher(None, target, word).ratio() for word in words), default=0.0)
        if best >= CONTACT_CUTOFF:
            scored.append((best, contact))
    scored.sort(key=lambda pair: -pair[0])
    if not scored:
        return "Aucun contact trouvé pour « %s »." % wanted
    lines = ["%s : %s" % (c["name"], c.get("number")) for _, c in scored[:CONTACT_RESULTS]]
    return ("Aucun contact nommé exactement « %s ». Noms proches (la dictée déforme souvent les prénoms) :\n" % wanted
            + "\n".join(lines))


LIST_ITEM = re.compile(r"^\s*(?:[-*•–]|\d+[.)])\s")
SENTENCE_END = re.compile(r"(?<=[.!?…])\s+")


def _strip_closers(sentence: str) -> str:
    """Retire les espaces, guillemets, parenthèses et émojis de fin (garde le « ? »)."""
    end = len(sentence)
    while end > 0:
        char = sentence[end - 1]
        if char.isspace() or char in "\"'«»“”‘’)]}" or unicodedata.category(char) in ("So", "Sk", "Cf", "Mn", "Cs"):
            end -= 1
        else:
            break
    return sentence[:end]


INVITATION_MARKERS = (
    "dis moi", "dites moi", "si tu veux", "tu veux", "veux tu", "tu preferes", "preferes tu", "tu souhaites",
    "precise", "confirme moi", "lequel", "laquelle", "lesquels", "ou non", "tu peux repeter",
)


def _is_invitation(sentence: str) -> bool:
    """Vrai si la phrase invite l'utilisateur à répondre (texte normalisé : minuscules, sans accents ni ponctuation)."""
    words = " ".join(re.sub(r"[^a-z0-9]+", " ", _plain(sentence)).split())
    return any(marker in words for marker in INVITATION_MARKERS)


def expects_answer(text: str) -> bool:
    """Vrai si l'une des deux dernières phrases (hors liste finale) finit par « ? », ou si la dernière invite à répondre."""
    lines = [line for line in text.splitlines() if line.strip()]
    while lines and LIST_ITEM.match(lines[-1]):
        lines = lines[:-1]
    sentences = [part for line in lines[-2:] for part in SENTENCE_END.split(line.strip()) if part.strip()]
    if any(_strip_closers(sentence).endswith("?") for sentence in sentences[-2:]):
        return True
    return bool(sentences) and _is_invitation(sentences[-1])


def follow_up_expected(text: str, mode: str) -> bool:
    """`expects_answer` d'une réponse finale normale selon le réglage `follow_up_mode`."""
    if mode == policy.FOLLOW_UP_NEVER:
        return False
    if mode == policy.FOLLOW_UP_ALWAYS:
        return True
    return expects_answer(text)


def _is_tool_history_error(error: llm.LLMError) -> bool:
    text = str(error).lower()
    return "répondu 400" in text and "tool" in text


def _with_markers(text: str, found: list) -> str:
    """Texte de la demande pour le journal et la mémoire : les pièces jointes ne sont que nommées."""
    return " ".join([text, *["[pièce jointe : %s]" % item.name for item in found]]).strip()


def _parsed_args(function: dict) -> dict:
    try:
        args = json.loads(function.get("arguments") or "{}")
    except ValueError:
        return {}
    return args if isinstance(args, dict) else {}


def _args_text(args: dict, name: str = "") -> str:
    kept = {k: v for k, v in args.items() if k not in policy.ORDER_ARGS}
    if name in UNLOGGED_TEXT_TOOLS and "text" in kept:
        kept = {**kept, "text": UNLOGGED_TEXT}
    return json.dumps(kept, ensure_ascii=False, sort_keys=True, default=str)[:120]


def _word_runs(text: str, size: int) -> set[tuple[str, ...]]:
    words = policy.normalize_words(text or "")
    return {tuple(words[i:i + size]) for i in range(len(words) - size + 1)}


def repeats_quote(text: str, quoted: tuple[str, ...] | list[str], size: int = QUOTE_RUN_WORDS) -> bool:
    """Vrai si `text` reprend une suite de `size` mots (normalisés) de l'un des textes `quoted`."""
    runs = _word_runs(text, size)
    return bool(runs) and any(runs & _word_runs(item, size) for item in quoted)
