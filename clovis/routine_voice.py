"""1.58 : règles PURES de la création et de la modification de routine à la voix. Aucun agent, aucun disque, aucun réseau.

Ce module dit : quels verbes autorisent quelle action, si un texte a été dit EN ENTIER dans une demande, comment construire une
routine à partir des arguments du modèle (copie neuve, jamais en place), quelles actions ont un effet sur le téléphone et
comment les résumer (carte d'accord, phrase dite, résumé écrit sur disque). Contrat : notes internes §2 à §5.
Le résumé du disque ne porte que des nombres et des types ; la carte et la phrase dite portent les mots de l'utilisateur.
"""
from __future__ import annotations

import copy

from . import notes, policy

ACTIONS = ("list", "create", "update", "enable", "disable", "delete")
WRITE_ACTIONS = ACTIONS[1:]
EFFECT_ACTIONS = ("musique", "volume", "lampe", "minuteur")   # ce qui change quelque chose sur le téléphone
RAW_MAX = {"chaine": 200, "steps": 8, "phrases": 6}           # bornes des arguments bruts, avant toute validation
FULL_WEEK = [1, 2, 3, 4, 5, 6, 7]
MARKER = "routine"

# Verbes (mots normalisés sans accents) : (racines, mots exacts). Une racine couvre toutes ses formes.
VERBS = {
    "create": ((), frozenset({"cree", "creer", "creez", "crees", "ajoute", "ajouter", "ajoutez", "programme", "programmer",
                              "programmez", "fais", "faire", "faites", "enregistre", "enregistrer", "nouvelle", "nouveau",
                              "create", "created", "add", "added", "make", "made", "set", "setup", "schedule", "save",
                              "new", "build"})),
    "update": (("modifi", "chang", "remplac", "ajout", "retir", "enlev", "corrig", "updat", "edit", "replac", "remov"),
               frozenset({"met", "mets", "mettre", "add", "set", "put"})),
    "enable": (("activ", "reactiv", "enabl"), frozenset({"allume", "allumer", "allumez", "rallume", "remets", "remet",
                                                         "start", "resume"})),
    "disable": (("desactiv", "coup", "suspend", "disabl", "deactivat", "paus"),
                frozenset({"eteins", "eteindre", "eteignez", "eteint", "arrete", "arreter", "stop", "mute"})),
    "delete": (notes._ERASE_STEMS, notes._ERASE_EXACT),
}
_SWITCH_VERBS = frozenset({"turn", "switch"})
_TARGET_BREAKS = frozenset({"de", "du", "des", "dans", "pour", "qui", "from", "in", "of", "to", "that", "which"})
_NEEDS_TARGET = ("enable", "disable", "delete")   # le mot « routine » doit suivre le verbe (sans préposition de provenance)
_STREAMS = {"music": "musique", "ring": "sonnerie", "alarm": "alarme"}
_CARD_VERB = {"create": "Créer", "update": "Modifier"}
_DONE_WORD = {"create": "créée", "update": "modifiée", "enable": "allumée", "disable": "éteinte", "delete": "supprimée"}


# ---------------------------------------------------------------- demande de l'utilisateur
def mentions_routine(text: object) -> bool:
    """Un mot de la demande COMMENCE par « routine » (porte lexicale de l'outil : 0 caractère ailleurs)."""
    return isinstance(text, str) and any(word.startswith(MARKER) for word in policy.normalize_words(text))


def asked_verb(action: str, request: object) -> bool:
    """Vrai si la demande porte un verbe de l'action, non nié, et n'annule rien (« laisse tomber », « annule »)."""
    if action not in VERBS or not isinstance(request, str) or notes.cancels(request):
        return False
    stems, exact = VERBS[action]
    asked = notes._without_dont_forget(notes.words(request))
    for index, word in enumerate(asked):
        matched = word in exact or any(word.startswith(stem) for stem in stems)
        target_from = index
        if not matched and action in ("enable", "disable") and word in _SWITCH_VERBS:
            particle = "on" if action == "enable" else "off"
            if index + 1 < len(asked) and asked[index + 1] == particle:
                matched, target_from = True, index + 1
            elif index + 2 < len(asked) and asked[index + 2] == particle and asked[index + 1] != "routine":
                matched, target_from = True, index + 2
        if matched and not policy._is_negated(asked, index):
            if action in _NEEDS_TARGET and not _targets_routine(asked, target_from):
                continue   # « retire la lampe de la routine » modifie ; « crée une routine qui allume la lampe » ne l'allume pas
            return True
    return False


def _targets_routine(asked: list, index: int) -> bool:
    """Le mot « routine… » suit le verbe dans les 2 mots suivants (« supprime la routine »), ou jusqu'à 5 mots en
    anglais (« enable the good night routine ») sans préposition d'appartenance/provenance entre les deux."""
    if any(w.startswith(MARKER) for w in asked[index + 1:index + 3]):
        return True
    for w in asked[index + 1:index + 6]:
        if w in _TARGET_BREAKS:
            return False
        if w.startswith(MARKER):
            return True
    return False


def said_in(text: object, request: object) -> bool:
    """Les mots du texte (hors mots de liaison) forment une suite CONTIGUË des mots de la demande (mêmes mots retirés), et
    la demande n'est pas privée d'une négation qu'elle portait."""
    if not isinstance(text, str) or not isinstance(request, str):
        return False
    wanted = [w for w in notes.words(text) if w not in notes.LINK_WORDS]
    asked = [w for w in notes.words(request) if w not in notes.LINK_WORDS]
    if not wanted or len(wanted) > len(asked):
        return False
    found = any(asked[i:i + len(wanted)] == wanted for i in range(len(asked) - len(wanted) + 1))
    return found and not notes.negation_dropped(text, request)


# ---------------------------------------------------------------- arguments du modèle
def _strings(value: object) -> list[str]:
    """Toutes les chaînes d'une valeur (dont celles des listes et des objets de premier niveau)."""
    if isinstance(value, str):
        return [value]
    if isinstance(value, dict):
        return [s for item in value.values() for s in _strings(item)]
    if isinstance(value, (list, tuple)):
        return [s for item in value for s in _strings(item)]
    return []


def raw_too_long(args: dict) -> bool:
    """Argument brut hors bornes : chaîne > 200, plus de 8 `steps`, plus de 6 `phrases`."""
    steps, phrases = args.get("steps"), args.get("phrases")
    if isinstance(steps, (list, tuple)) and len(steps) > RAW_MAX["steps"]:
        return True
    if isinstance(phrases, (list, tuple)) and len(phrases) > RAW_MAX["phrases"]:
        return True
    return any(len(s) > RAW_MAX["chaine"] for key, value in args.items() if key != "action" for s in _strings(value))


def build_new(args: dict) -> dict:
    """Routine neuve à valider : allumée, semaine entière, sans plage, phrases = [nom] si absentes. Copie des arguments."""
    name, phrases, steps = args.get("name"), args.get("phrases"), args.get("steps")
    return {"id": "", "nom": name, "livree": False, "actif": True,
            "declencheur": {"type": "phrase", "phrases": copy.deepcopy(phrases) if phrases is not None else [name]},
            "conditions": {"heures": None, "jours": list(FULL_WEEK), "une_fois_par_jour": False},
            "actions": copy.deepcopy(steps) if steps is not None else []}


def build_update(current: dict, args: dict) -> dict:
    """Copie de la routine avec les seuls champs donnés remplacés (phrases, steps) ; conditions, `actif`, nom gardés."""
    built = copy.deepcopy(current)
    if args.get("phrases") is not None:
        built["declencheur"] = {**built["declencheur"], "phrases": copy.deepcopy(args["phrases"])}
    if args.get("steps") is not None:
        built["actions"] = copy.deepcopy(args["steps"])
    return built


# ---------------------------------------------------------------- effets et résumés
def effects(routine: dict) -> tuple[str, ...]:
    """Types des actions à effet de la routine (un par action, dans l'ordre)."""
    actions = routine.get("actions") if isinstance(routine, dict) else None
    return tuple(a["type"] for a in actions or () if isinstance(a, dict) and a.get("type") in EFFECT_ACTIONS)


def _duration(seconds: int) -> str:
    if seconds < 60:
        return "%d s" % seconds
    rest = seconds % 60
    return "%d min" % (seconds // 60) + (" %d s" % rest if rest else "")


def describe_action(action: dict) -> str:
    """Une action en clair, forme nominale (carte d'accord, liste)."""
    kind = action.get("type")
    if kind == "saluer":
        return "salutation"
    if kind == "dire":
        return "dit « %s »" % action.get("texte", "")
    if kind == "topo":
        return "topo du jour"
    if kind == "agenda_jour":
        return "agenda du jour"
    if kind == "musique":
        return "musique en pause" if action.get("geste") == "pause" else "musique en lecture"
    if kind == "volume":
        return "volume %s à %s %%" % (_STREAMS.get(action.get("flux"), "?"), action.get("niveau"))
    if kind == "lampe":
        return "lampe allumée" if action.get("etat") == "on" else "lampe éteinte"
    if kind == "minuteur":
        label = action.get("libelle")
        return "minuteur de %s" % _duration(int(action.get("secondes") or 0)) + (" « %s »" % label if label else "")
    return "action inconnue"


def _verbal(action: dict) -> str:
    """Une action à la forme verbale (phrase dite : « allume la lampe »)."""
    kind = action.get("type")
    if kind == "saluer":
        return "te salue"
    if kind == "topo":
        return "lit le topo du jour"
    if kind == "agenda_jour":
        return "lit l'agenda du jour"
    if kind == "musique":
        return "met la musique en pause" if action.get("geste") == "pause" else "lance la musique"
    if kind == "volume":
        stream = {"music": "la musique", "ring": "la sonnerie", "alarm": "l'alarme"}.get(action.get("flux"), "le volume")
        return "met %s à %s %%" % (stream, action.get("niveau"))
    if kind == "lampe":
        return "allume la lampe" if action.get("etat") == "on" else "éteint la lampe"
    if kind == "minuteur":
        return "lance un " + describe_action(action)
    return describe_action(action)


def _joined(parts: list[str]) -> str:
    return parts[0] if len(parts) == 1 else ", ".join(parts[:-1]) + " et " + parts[-1] if parts else ""


def _first_phrase(routine: dict) -> str:
    phrases = (routine.get("declencheur") or {}).get("phrases") or []
    return str(phrases[0]) if phrases else str(routine.get("nom", ""))


def card_summary(routine: dict, action: str) -> str:
    """Phrase de la carte d'accord, dite à voix haute : ce qui va être enregistré, en clair."""
    return "%s la routine « %s », lancée par « %s » : %s" % (
        _CARD_VERB.get(action, "Créer"), routine.get("nom", ""), _first_phrase(routine),
        ", ".join(describe_action(a) for a in routine.get("actions", [])))


def disk_summary(routine: dict) -> str:
    """Résumé écrit au journal pour la carte : des nombres et des types, jamais un nom, une phrase ni un texte."""
    kinds = list(dict.fromkeys(effects(routine)))
    return "Routine à effet (%d actions : %s)" % (len(routine.get("actions", [])), ", ".join(kinds))


def spoken_summary(routine: dict, action: str) -> str:
    """Ce que Clovis répond après une écriture réussie."""
    name, word = routine.get("nom", ""), _DONE_WORD.get(action, "enregistrée")
    if action in ("enable", "disable", "delete"):
        return "Routine « %s » %s." % (name, word)
    verbs = _joined([_verbal(a) for a in routine.get("actions", [])])
    return "Routine « %s » %s : « %s » %s." % (name, word, _first_phrase(routine), verbs)
