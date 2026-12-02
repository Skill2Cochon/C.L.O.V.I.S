"""Preuve d'un « oui » dit à la voix (lot 1.76, § 4 du cahier de sécurité des envois).

Un « oui » à la voix ne vaut que si la vérification de la voix, faite par l'APP, le confirme. L'app le prouve par un
HMAC-SHA256 (hex minuscule) de `jarvis-verdict\\n{id}\\n{nonce}\\naccepte` par la clé du pont : cette clé n'existe que dans
l'app et dans le fichier lu par `phone_bridge` (jamais dans la page, jamais chez le modèle). Le nonce est tiré par carte
(`agent_cards.confirm`) et la preuve est liée à l'identifiant : une preuve d'une autre carte ne rejoue pas.

Ce module ne lit aucune clé : il demande le calcul à `phone_bridge.app_mac` (None sans pont : jamais de « oui » vocal).
Le « non » n'a pas besoin de preuve : il est toujours pris (refuser ne sort aucune donnée).
"""
import hmac

from . import phone_bridge

ACCEPTED = "accepte"
UNAVAILABLE = ("Je ne prends pas ce oui à la voix : votre voix n'est pas apprise. "
               "Acceptez au doigt sur la carte.")
TOO_SHORT = ("Je n'ai pas pu vérifier votre voix. Dites « oui, je confirme », ou acceptez au doigt sur la carte.")
REFUSED = "Je ne reconnais pas votre voix. Acceptez au doigt sur la carte."
UNVERIFIED = "Accord à la voix non vérifié. Acceptez au doigt sur la carte."
PHRASES = {"indisponible": UNAVAILABLE, "court": TOO_SHORT, "refuse": REFUSED}
MESSAGE = "jarvis-verdict\n%s\n%s\n" + ACCEPTED


def accepts(verdict_class: object, proof: object, card_id: object, nonce: object) -> tuple[bool, str]:
    """(True, "") si le « oui » est prouvé pour CETTE carte ; sinon (False, phrase à dire, l'accord se donne au doigt).

    La classe d'abord (`indisponible`, `court`, `refuse` ont chacune leur phrase) ; « accepte » sans preuve valable,
    une classe inconnue ou absente : « non vérifié »."""
    if isinstance(verdict_class, str) and verdict_class in PHRASES:
        return False, PHRASES[verdict_class]
    if verdict_class != ACCEPTED or not isinstance(proof, str) or not isinstance(nonce, str) or not nonce:
        return False, UNVERIFIED
    expected = phone_bridge.app_mac(MESSAGE % (card_id, nonce))
    if not expected or not _same(proof, expected):
        return False, UNVERIFIED
    return True, ""


def _same(given: str, expected: str) -> bool:
    try:
        return hmac.compare_digest(given.encode("ascii"), expected.encode("ascii"))
    except UnicodeEncodeError:   # non ASCII : jamais une preuve
        return False
