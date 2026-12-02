"""Fiche « Moi » côté agent : la phrase de l'utilisateur « c'est mon autre compte », lue et exécutée par le code seul.

Sur le modèle d'`agent_briefing.py` : des fonctions qui reçoivent l'agent ; l'état (`_self_ask`) reste sur l'agent.
`intercept` est appelée par `Agent.handle` avant le modèle : si elle rend vrai, le code a répondu lui-même. Le compte est
désigné par le code (règle R3) : l'expéditeur du dossier copilote vivant, ou la seule fiche dont le nom est dans la
demande, et seulement s'il a un numéro (clé forte : un nom affiché se copie). Une question fixe, qui dit le
libellé et l'appli, demande confirmation, valable SELF_ASK_S secondes ; seul un « oui » dit l'enregistre. Aucun
outil n'est donné au modèle, et rien ne passe ici si le tour a lu un écran, une notification, un message ou une pièce
jointe (règle R1).
"""
import logging
from typing import TYPE_CHECKING

from . import agent_briefing, notes, people, policy, self_accounts

if TYPE_CHECKING:
    from .agent import Agent

log = logging.getLogger("clovis.agent")   # même nom de journal que l'agent

SELF_ASK_S = 120   # durée de validité de la question « C'est bien ça ? »
NOT_FOUND = "Je n'ai pas trouvé ce compte. Ajoute-le dans Réglages, Moi."
NOT_STRONG = "Je ne peux noter dans Moi qu'un compte reconnu par son numéro. Celui-ci n'en a pas."
NOT_VERIFIED = ("Je ne peux pas vérifier ce numéro : il vient du nom affiché, qu'un autre peut copier. "
                "Ajoute ce compte dans Réglages, Moi.")
REFUSED_SPOKEN = "Rien n'est noté."
SAVED_SPOKEN = "C'est enregistré dans Moi."
FAILED_SPOKEN = {"faible": NOT_STRONG, "deja": "Ce compte est déjà dans Moi.", "plein": "Tu as déjà %d comptes dans Moi." % self_accounts.ACCOUNTS_MAX}
FAILED_DEFAULT = "Je n'ai rien enregistré : le fichier Moi n'est pas utilisable."


def _eligible(agent: "Agent") -> bool:
    """Demande dite par l'utilisateur, hors tour du copilote, sans rien lu (écran, notification, message, pièce jointe)."""
    return (agent.self_accounts is not None and agent._from_user and agent._source != "copilote"
            and not agent._read_data and not agent._third_party and bool(agent._request_text.strip()))


def _book(agent: "Agent") -> list[dict]:
    try:
        return agent.desk.book()
    except Exception as error:  # le carnet illisible ne doit pas faire échouer le tour
        log.warning("moi : carnet illisible (%s)", type(error).__name__)
        return []


def candidates(agent: "Agent", claim: self_accounts.Claim) -> list[tuple[str, str, tuple[str, ...], str]]:
    """(identifiant, étiquette, numéros, appli) des comptes que la phrase peut désigner, dédoublés : le dossier vivant si
    aucun nom n'est dit, sinon les fiches et les contacts dont tous les mots du nom sont dans le nom dit. Les numéros
    sont la clé forte : le numéro du dossier, ou ceux du carnet ; jamais un nom affiché."""
    found: dict[str, tuple[str, tuple[str, ...], str]] = {}
    if not claim.name:
        active = agent._briefing if agent_briefing.visible(agent) else None
        if active is not None:
            identity = people.resolve(active.sender, active.number, active.package, _book(agent) or None)
            safe = getattr(active, "digits_source", "") in self_accounts.SAFE_DIGITS_SOURCES
            numbers = (active.number,) if safe and self_accounts.number_key(active.number) else ()
            found[identity.id] = (identity.name, numbers, active.app_label)
        return [(pid, *rest) for pid, rest in found.items()]
    store = agent.desk.people
    for person_id, name in (store.candidates(people.MAX_PEOPLE) if store is not None else []):
        if notes.named_in(name, claim.name):
            found[person_id] = (name, store.numbers_of(person_id), "")
    book = _book(agent)
    for entry in book:
        name = str(entry.get("name") or "") if isinstance(entry, dict) else ""
        if name and notes.named_in(name, claim.name):
            identity = people.resolve(name, "", "tel", book)
            found[identity.id] = (identity.name, identity.numbers, "")
    return [(pid, *rest) for pid, rest in found.items()]


def _confirm(agent: "Agent", pending: tuple, verdict: bool) -> None:
    if not verdict:
        agent._say(REFUSED_SPOKEN, False)
        return
    outcome = agent.self_accounts.add(pending[0], pending[1], "voix", pending[3])
    if outcome == "ok":
        log.info("moi : compte ajouté par la voix")
        agent._say(SAVED_SPOKEN, False)
    else:
        agent._say(FAILED_SPOKEN.get(outcome, FAILED_DEFAULT), False)


def _unverified(agent: "Agent", claim: self_accounts.Claim) -> bool:
    """Vrai si la phrase désigne le dossier vivant et que son numéro ne vient pas d'une source sûre (appel, SMS)."""
    if claim.name:
        return False
    active = agent._briefing if agent_briefing.visible(agent) else None
    return (active is not None and bool(self_accounts.number_key(active.number))
            and getattr(active, "digits_source", "") not in self_accounts.SAFE_DIGITS_SOURCES)


def question(label: str, app: str) -> str:
    """La question fixe : le libellé retrouvé et l'appli (« Alex sur Telegram »), jamais « l'expéditeur »."""
    who = "%s sur %s" % (label, app) if app else label
    return "Je note %s comme ton autre compte. C'est bien ça ?" % who


def intercept(agent: "Agent") -> bool:
    """Vrai si le code a répondu lui-même (question posée, réponse prise, ou compte introuvable ou sans numéro)."""
    pending, agent._self_ask = agent._self_ask, None   # toute autre demande annule la question
    if not _eligible(agent):
        return False
    text = agent._request_text
    if pending is not None and agent._clock() - pending[2] <= SELF_ASK_S:
        verdict = policy.spoken_verdict(text)
        if verdict is not None:
            _confirm(agent, pending, verdict)
            return True
    claim = self_accounts.parse_claim(text)
    if claim is None:
        return False
    if _unverified(agent, claim):
        agent._say(NOT_VERIFIED, False)   # numéro déduit d'un nom affiché : jamais « Moi » par la voix
        return True
    found = candidates(agent, claim)
    if len(found) != 1:
        agent._say(NOT_FOUND, False)
        return True
    person_id, label, numbers, app = found[0]
    if not self_accounts.number_keys(numbers):
        agent._say(NOT_STRONG, False)   # un nom affiché se copie : pas de compte sans numéro
        return True
    agent._self_ask = (person_id, label, agent._clock(), numbers)
    agent._say(question(label, app), True)
    return True
