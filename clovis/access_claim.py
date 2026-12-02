"""Garde 1.29 : une réponse finale qui affirme que l'écran est inaccessible alors que l'accessibilité est accordée et que
rien n'a été essayé dans ce tour est démentie par l'état. Module PUR : aucune entrée-sortie."""
import re
from collections.abc import Sequence

from . import access, policy

# Outils qui ne touchent ni l'écran ni le téléphone : leur présence dans le tour n'empêche pas la garde.
PASSIVE_TOOLS = frozenset({policy.ESTIMATE_TOOL, "recall", "notifications"})
# Chaque motif porte sur l'écran du téléphone ; texte = " ".join(policy.normalize_words(reply)).
# Écran ou fenêtre SANS complément (« l'écran de ton ordinateur », « la fenêtre de connexion » ne comptent pas), sauf
# « l'écran de mon téléphone ».
_SCREEN = r"(ecran|fenetre)s?\b(?! (de|du|d|des) (?!(\w+ )?(telephone|portable|pixel|smartphone)\b))"
# Objet d'un verbe de lecture : l'écran, ou « ce qui est / s'affiche ».
_SEEN = r"(%s|ce qui (est |s )?affiche)" % _SCREEN
_READ = r"(lire|voir|consulter|regarder|acceder)"
CLAIM_PATTERNS = tuple(re.compile(p) for p in (
    r"\b%s (\w+ ){0,3}(illisible|inaccessible)s?\b" % _SCREEN,
    r"\b%s (\w+ ){0,2}n est (toujours )?(pas|plus) (\w+ )?(accessible|lisible|disponible)s?\b" % _SCREEN,
    r"\b(pas|aucun|n (\w+ )?plus) (\w+ ){0,2}acces (\w+ ){0,5}%s" % _SCREEN,
    r"\bacces (\w+ ){0,5}%s (\w+ ){0,6}(manque|manquant|refuse|coupe|desactive|bloque)\b" % _SCREEN,
    r"\bmanque (\w+ ){0,4}acces (\w+ ){0,5}%s" % _SCREEN,
    r"\b(ne|n) (\w+ ){0,2}(peux|peut|arrive|parviens|pu|reussi|reussis) (\w+ ){0,3}%s (\w+ ){0,7}%s" % (_READ, _SEEN),
    r"\bimpossible (\w+ ){0,3}%s (\w+ ){0,7}%s" % (_READ, _SEEN),
    r"\b(pas|aucune?) (\w+ ){0,2}(autorisation|permission|droit)s? (\w+ ){0,7}%s" % _SEEN,
    r"\b(ne|n) vois (\w+ ){0,2}%s" % _SCREEN,
))
# Prédicat nié (« n'est pas coupé », « n'est plus illisible », « rien ne dit que… est inaccessible », « ne me manque
# plus ») ou au passé (« restait illisible ») : ce n'est pas un manque actuel ; le mot (groupe `neg`) devient « nie ».
_NEG_WORD = r"(?P<neg>(illisible|inaccessible|coupe|bloque|desactive|manque|manquant|refuse)s?)\b"
NEGATED_PATTERNS = tuple(re.compile(p) for p in (
    r"\b(n (est|etait|sont|etaient)|ne (me |m )?(semble|parait)) (toujours )?(pas|plus|jamais) (\w+ )?%s" % _NEG_WORD,
    r"\brien ne (dit|indique|prouve|montre) que (\w+ ){0,8}%s" % _NEG_WORD,
    r"\b(etait|restait|semblait|etaient|restaient|a ete|avait ete) (\w+ )?%s" % _NEG_WORD,
    r"\bne (me |m |lui )?(?P<neg>manquent|manque) (pas|plus|jamais)\b",
))
RETRY_NOTE = ("[Note du serveur, pas de l'utilisateur : l'état des accès lu maintenant dit que l'accès à l'écran est "
              "accordé ; ta réponse précédente affirme le contraire sans rien avoir essayé dans ce tour. N'affirme aucun "
              "manque d'accès ; si la demande porte sur l'écran, lis-le d'abord ; sinon réponds sans parler d'accès.]")
FALLBACK_REPLY = "L'accès à l'écran est bien accordé. Pouvez-vous redire votre demande ?"


def _plain(text: str) -> str:
    return " ".join(policy.normalize_words(text or ""))


def _negated(match: "re.Match[str]") -> str:
    start, end = match.span("neg")
    return match.string[match.start():start] + "nie" + match.string[end:match.end()]


def _unnegated(plain: str) -> str:
    """Le texte où chaque prédicat nié ou au passé est remplacé par « nie » (il ne fait plus une affirmation)."""
    for pattern in NEGATED_PATTERNS:
        plain = pattern.sub(_negated, plain)
    return plain


def claims_screen_missing(text: str) -> bool:
    """Vrai si la réponse affirme que l'écran ou la fenêtre est inaccessible ou illisible (négations écartées)."""
    plain = _unnegated(_plain(text))
    return bool(plain) and any(pattern.search(plain) for pattern in CLAIM_PATTERNS)


def names_missing_access(text: str, state: access.AccessState) -> bool:
    """Vrai si la réponse nomme (BY_ID[id].name normalisé, mots entiers) un accès VRAIMENT manquant qui agit sur
    l'écran : les ids de access.NO_SCREEN_EFFECT ne comptent pas (la batterie n'excuse pas une phrase sur l'écran)."""
    plain = " %s " % _plain(text)
    return any(" %s " % _plain(access.BY_ID[item].name) in plain
               for item in state.missing() if item not in access.NO_SCREEN_EFFECT)


def contradicted(text: str, state: access.AccessState | None, tools_this_turn: Sequence[str],
                 copilot_turn: bool) -> bool:
    """Vrai seulement si : tour hors copilote, accessibilité accordée, réponse qui dit l'écran inaccessible, aucun
    geste du tour (hors estimation et rappel), et aucun accès vraiment manquant nommé dans la réponse."""
    if copilot_turn or state is None or dict(state.granted).get("accessibility") is not True:
        return False
    if not claims_screen_missing(text):
        return False
    if not all(tool in PASSIVE_TOOLS for tool in tools_this_turn):
        return False
    return not names_missing_access(text, state)
