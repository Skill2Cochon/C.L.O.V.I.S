"""Garde du faux « c'est noté » : le résultat de l'outil des notes fait foi, jamais ce que le modèle raconte.

Deux résultats par tour, lus par le code : celui des notes (`agent._note_outcome`) et celui des rappels
(`agent_reminders.outcome`). Un refus ou un échec de l'un d'eux remplace TOUJOURS la réponse par une phrase fixe, quels
que soient ses mots. Sinon, une réponse qui dit qu'une note ou un rappel est enregistré sans écriture réussie de ce type
dans le tour est remplacée (après une seule relance quand aucun outil n'a été appelé). Module PUR : aucune
entrée-sortie.
"""
import re
from typing import TYPE_CHECKING

from . import policy

if TYPE_CHECKING:
    from . import note_tally

# Phrases qui affirment qu'une chose est enregistrée (texte en minuscules, accents gardés : « noté » et pas « note »).
_PAST = r"(?:é|ée|és|ées)"   # participe passé accentué : « noté », jamais « note » (nom ou présent)
_OBJ = r"(?:te |vous )(?:le |la |l')?"
_NOTE_CLAIMS = tuple(re.compile(p) for p in (
    r"\bnot%s\b" % _PAST,
    r"\bajout%s\b.{0,40}\b(liste|note)\b" % _PAST,
    # 1.44 (R8) : première personne seulement. « tu es inscrit au cours de 10 h » est un compte rendu, pas une promesse.
    r"\bc['’]est (?:bien )?retenu\b",
    r"\bje l['’]ai (?:bien )?(?:retenu|inscrit|mémoris%s)\b" % _PAST,
    r"\bje m['’]en (?:souviendrai|rappellerai)\b",
))
# 1.44 (reprise D3) : annonces de note à la première personne, seules à adoucir sans demande. « Léo a noté ton adresse »,
# « ta réservation est notée » sont des comptes rendus de tiers : jamais touchés.
_OWN_NOTE_CLAIMS = (
    re.compile(r"^\W*(?:ok\W+|bien\W+)?not%s\b" % _PAST),
    re.compile(r"\b(?:j['’]ai|je l['’]ai|je te l['’]ai|c['’]est)(?: bien)? not%s\b" % _PAST),
    *_NOTE_CLAIMS[1:],
)
# Promesse sûre dans un tour qui a lu ou agi : « je te le rappellerai », pas « c'est programmé » ni « je te rappelle X ».
_PROMISE = re.compile(r"\bje (?:te |vous )?(?:le |la |l')?rappellerai\b")
_REMIND_CLAIMS = tuple(re.compile(p) for p in (
    r"\bje (?:te |vous )?(?:le |la |l')?rappellerai\b",
    r"\bje %srappelle\b(?! qu)" % _OBJ,                       # « je te le rappelle à 16 h », pas « je te rappelle que »
    r"\bje %spréviendrai\b" % _OBJ,
    r"\brappel (?:est )?(?:cr(?:éé|éée|éés|éées)|programm%s|enregistr%s|not%s|ajout%s)\b" % (_PAST, _PAST, _PAST, _PAST),
    r"\bc'est programm%s\b" % _PAST,
    r"\b(?:mis|ajout%s|cr(?:éé|ée)|programm%s) (?:un|ton|votre|le) rappel\b" % (_PAST, _PAST),
))
_SAVED = re.compile(r"\benregistr%s\b" % _PAST)
_SAVED_CONTEXT = re.compile(r"\b(note|notes|liste|rappel|mémo|memo)\b")
_SHORT_SENTENCE = 4          # « C'est enregistré. » seul compte ; « Capture enregistrée dans la galerie » non
_CLAUSE_END = re.compile(r"[.!?;,\n]+")
_NEGATION = frozenset({"ne", "n", "pas", "jamais", "rien", "aucun", "aucune", "impossible", "sans", "non", "plus"})
_NE = frozenset({"ne", "n"})
_NEG_AFTER = frozenset({"pas", "jamais", "rien", "plus", "aucun", "aucune"})
NEG_WINDOW = 2               # une négation ne compte que dans les 2 mots qui précèdent l'affirmation

RETRY = "relance"
RETRY_NOTE = ("[Note du serveur, pas de l'utilisateur : ta réponse dit que c'est noté, mais l'outil notes n'a rien "
              "écrit dans ce tour. Appelle l'outil notes avec les mots de l'utilisateur, ou dis que rien n'est noté.]")
DEFAULT_REPLY = "Je n'ai rien noté. Redis-moi « note … » avec ce qu'il faut noter."
REMIND_DEFAULT = "Je n'ai rien programmé. Redis-moi le rappel avec son heure."
PARTIAL_NOTE = "La note est enregistrée, mais pas le rappel"
PARTIAL_REMIND = "Le rappel est enregistré, mais pas la note"
PARTIAL_NO_REMIND = PARTIAL_NOTE + " : je n'ai rien programmé. Redis-moi le rappel avec son heure."
PARTIAL_SOME_NOTE = "J'ai noté une partie, pas tout"          # 1.44 : le bilan du tour garde un échec que rien n'a réparé
PARTIAL_SOME_REMIND = "J'ai programmé une partie, pas tout"
SOFT_NOTE = "Compris. Je ne l'ai pas noté : dis « note » si tu veux le garder."
FULL, SKIP = "full", "skip"   # `scope` : garde entière, ou réponse gardée telle quelle
NOT_SAVED = {
    "hors_demande": "Je n'ai rien noté : redis-moi « note … » avec ce que je dois noter.",
    "nom_hors_demande": "Je n'ai rien noté : redis-moi « note … » avec le nom de la note ou de la liste.",
    "secret": "Je n'ai rien noté : pas de code, de mot de passe ni de lien dans une note.",
    "systeme": "Je n'ai rien noté : seule une demande de ta part peut écrire une note.",
    "copilote": "Je n'ai rien noté : un message du copilote est en cours. Redis-le après.",
    "tiers": "Je n'ai rien noté : j'ai lu des messages dans cette demande. Redis-le seul.",
    "fichier": "Je n'ai rien noté : le fichier des notes est illisible.",
    "ecriture": "Je n'ai rien noté : l'écriture des notes a échoué.",
    "plein": "Je n'ai rien noté : les notes sont pleines.",
    "trop_long": "Je n'ai rien noté : le texte est trop long.",
    "vide": "Je n'ai rien noté : il manque le nom ou le texte.",
    "deja": "Je n'ai rien ajouté : c'est déjà dans la liste.",
    "lu": "Je n'ai rien changé : j'ai lu un contenu dans cette demande. Redis ton ordre seul.",
    "verbe": "Je n'ai rien changé : redis-moi clairement ce qu'il faut effacer, retirer ou cocher.",
    "designation": "Je n'ai rien changé : redis-moi le nom de la liste et l'élément.",
    "introuvable": "Je n'ai rien changé : je ne trouve rien de ce nom.",
    "ambigu": "Je n'ai rien changé : plusieurs éléments correspondent, dis-moi lequel.",
    "type": "Je n'ai rien changé : ce nom désigne une note et non une liste, ou l'inverse.",
    "heure": "Je n'ai rien programmé : je n'ai pas compris l'heure. Redis-moi à quelle heure ou dans combien de temps.",
    "coupe": "Je n'ai rien programmé : les rappels sont coupés dans les réglages.",
    "pas_demande": "Je ne l'ai pas noté : dis « note » si tu veux le garder.",
    "relecture": "Je ne suis pas sûr que ce soit fait : je n'ai pas pu le relire. Redis-le-moi.",
}
REMIND_NOT_SAVED = {
    "hors_demande": "Je n'ai rien programmé : redis-moi « rappelle-moi … » avec ce que je dois te rappeler et quand.",
    "plein": "Je n'ai rien programmé : il y a déjà trop de rappels en attente.",
    "fichier": "Je n'ai rien programmé : le fichier des rappels est illisible.",
    "ecriture": "Je n'ai rien programmé : l'écriture du rappel a échoué.",
    "trop_long": "Je n'ai rien programmé : le texte du rappel est trop long.",
    "vide": "Je n'ai rien programmé : il manque le texte du rappel.",
    "pas_demande": "Je n'ai rien programmé : dis « rappelle-moi » si tu veux un rappel.",
    "relecture": "Je ne suis pas sûr que le rappel soit programmé : je n'ai pas pu le relire. Redis-le-moi.",
}


_SAVING_WORDS = frozenset({"note", "notes", "noter", "notez", "noté", "retiens", "retenir", "retenez", "souviens",
                           "souvenir", "souvenez", "ajoute", "ajouter", "ajoutez", "enregistre", "enregistrer",
                           "garde", "garder", "gardez", "mets", "mettre", "programme", "programmer", "previens",
                           "prevenir", "oublie", "oublier", "agenda", "courses", "memo", "memos", "pense", "bete",
                           "remind", "reminder", "reminders", "remember", "save", "add", "keep", "write",
                           "schedule", "shopping", "todo", "calendar"})
_SAVING_PREFIXES = ("list", "rappel", "rappell", "memo", "remind")
# Mots de correction (« non, plutôt à 16 h ») : même ensemble que `notes._CORRECTIONS` (un test vérifie l'égalité).
CORRECTION_WORDS = frozenset({"non", "plutot", "no", "actually", "instead", "rather"})


def request_is_about_saving(request: object) -> bool:
    """Vrai si la demande parle de noter, de liste, de rappel, de retenir ou de garder. Demande vide ou inconnue :
    vrai (la garde reste entière dans le doute)."""
    words = policy.normalize_words(str(request or ""))
    if not words:
        return True
    return any(word in _SAVING_WORDS or word.startswith(_SAVING_PREFIXES) for word in words)


def asks_to_save(request: object) -> bool:
    """1.44 (R3) : vrai si la demande du tour parle de noter (`request_is_about_saving`) ou corrige (« non », « plutôt »).
    Un « oui » nu ou une simple remarque : faux, rien ne s'écrit."""
    if request_is_about_saving(request):
        return True
    return bool(CORRECTION_WORDS & set(policy.normalize_words(str(request or ""))))


def _negated(clause: str, start: int, end: int) -> bool:
    """Vrai si la négation porte sur l'affirmation : dans les 2 mots qui la précèdent, ou « ne … pas » qui l'entoure."""
    before = policy.normalize_words(clause[:start])
    after = policy.normalize_words(clause[end:])[:NEG_WINDOW]
    if _NEGATION & set(before[-NEG_WINDOW:]):
        return True
    return bool(_NE & set(before[-4:]) and _NEG_AFTER & set(after))


def _claimed(text: str, patterns: tuple) -> bool:
    for clause in _CLAUSE_END.split(str(text or "").lower()):
        for pattern in patterns:
            found = pattern.search(clause)
            if found and not _negated(clause, found.start(), found.end()):
                return True
    return False


def claims_reminder(text: str) -> bool:
    """Vrai si la réponse promet un rappel (« je te le rappellerai », « c'est programmé », « je te préviendrai »…)."""
    return _claimed(text, _REMIND_CLAIMS)


def claims_saved(text: str) -> bool:
    """Vrai si une partie de la réponse affirme qu'une note ou un rappel est enregistré (négation qui porte dessus
    écartée)."""
    if claims_reminder(text) or _claimed(text, _NOTE_CLAIMS):
        return True
    for clause in _CLAUSE_END.split(str(text or "").lower()):
        found = _SAVED.search(clause)
        if found and not _negated(clause, found.start(), found.end()) and (
                _SAVED_CONTEXT.search(clause) or len(policy.normalize_words(clause)) <= _SHORT_SENTENCE):
            return True
    return False


def claims_note(text: str) -> bool:
    """Vrai si la réponse annonce une note enregistrée par une formule de note (sans « enregistré » ni promesse de rappel)."""
    return _claimed(text, _NOTE_CLAIMS)


def claims_own_note(text: str) -> bool:
    """Vrai si la réponse annonce, à la première personne, une note écrite (pas un compte rendu d'un tiers)."""
    return _claimed(text, _OWN_NOTE_CLAIMS)


def promises_reminder(text: str) -> bool:
    """Vrai si la réponse promet, à la première personne et au futur, de rappeler (« je te le rappellerai »)."""
    return _claimed(text, (_PROMISE,))


def scope(text: str, note: str, remind: str, about_saving: bool, bare_yes: bool, read_data: bool) -> str:
    """1.44 (R2, trou C3) : `FULL` (garde d'aujourd'hui), `SKIP` (réponse gardée) ou une phrase fixe à dire à la place.
    Un résultat d'outil, une demande d'écriture ou un « oui » nu : garde entière. Sinon, dans un tour qui a lu ou agi
    (compte rendu, 1.37), seule une promesse « je te rappellerai » est remplacée ; sans lecture, toute promesse de rappel
    l'est et une annonce de note à la première personne devient `SOFT_NOTE`."""
    if note or remind or about_saving or bare_yes:
        return FULL
    if read_data:   # reprise 1.44 (D1, M1) : un geste ou une lecture ont eu lieu ; seule une vraie promesse est remplacée
        return REMIND_DEFAULT if promises_reminder(text) else SKIP
    if claims_reminder(text):
        return REMIND_DEFAULT
    return SOFT_NOTE if claims_own_note(text) else SKIP


def not_saved_reply(reason: str) -> str:
    """Phrase fixe dite à la place de la réponse : la raison du refus ou de l'échec de l'outil, sinon la phrase de base."""
    return NOT_SAVED.get(reason, DEFAULT_REPLY)


def remind_not_saved(reason: str, detail: str = "") -> str:
    """Phrase fixe d'un rappel refusé ; `detail` : la raison exacte de l'heure refusée, quand le code la connaît."""
    if reason == "heure" and detail:
        return "Je n'ai rien programmé. " + detail
    if reason in REMIND_NOT_SAVED:
        return REMIND_NOT_SAVED[reason]
    if reason in ("heure", "coupe"):
        return NOT_SAVED[reason]
    sentence = NOT_SAVED.get(reason)
    return sentence.replace("Je n'ai rien noté", "Je n'ai rien programmé", 1) if sentence else REMIND_DEFAULT


def _tail(sentence: str) -> str:
    return sentence.split(" : ", 1)[1] if " : " in sentence else sentence


def _failed(outcome: str) -> bool:
    return outcome not in ("", "ok")


def _tally_verdict(tally: "note_tally.Tally", remind_detail: str) -> str | None:
    """Phrase d'un bilan de tour qui garde un échec ouvert ; None quand tout ce qui a été tenté est écrit."""
    if not tally.open_fail:
        return None
    sentence = (remind_not_saved(tally.open_fail, remind_detail) if tally.open_remind
                else not_saved_reply(tally.open_fail))
    if tally.ok == 0:
        return sentence
    same_family = tally.ok_remind if tally.open_remind else tally.ok - tally.ok_remind
    if same_family > 0:   # une réussite de la MÊME famille existe : « une partie »
        return "%s : %s" % (PARTIAL_SOME_REMIND if tally.open_remind else PARTIAL_SOME_NOTE, _tail(sentence))
    return "%s : %s" % (PARTIAL_NOTE if tally.open_remind else PARTIAL_REMIND, _tail(sentence))   # réussite de l'autre


def judge(text: str, note: str, remind: str, remind_detail: str = "",
          tally: "note_tally.Tally | None" = None) -> str | None:
    """None : garder la réponse ; RETRY : aucun outil appelé, relancer une fois ; sinon la phrase à dire à la place.
    `note` et `remind` : "" (pas d'appel), "ok" ou la raison du refus ou de l'échec, pour les notes et les rappels.
    `tally` (1.44, facultatif, en dernier) : bilan de tous les essais du tour ; s'il en compte, il remplace `note` et
    `remind`. Sans bilan, ou bilan vide : règle d'avant."""
    if tally is not None and (tally.ok or tally.open_fail):
        verdict = _tally_verdict(tally, remind_detail)
        if verdict:
            return verdict
        note = "ok" if tally.ok - tally.ok_remind > 0 else ""
        remind = "ok" if tally.ok_remind > 0 else ""
    if _failed(remind):
        sentence = remind_not_saved(remind, remind_detail)
        return "%s : %s" % (PARTIAL_NOTE, _tail(sentence)) if note == "ok" else sentence
    if _failed(note):
        sentence = not_saved_reply(note)
        return "%s : %s" % (PARTIAL_REMIND, _tail(sentence)) if remind == "ok" else sentence
    if claims_reminder(text) and remind != "ok":
        return PARTIAL_NO_REMIND if note == "ok" else RETRY
    if claims_saved(text) and "ok" not in (note, remind):
        return RETRY
    return None


def fallback(text: str, notes_on: bool, reminders_on: bool) -> str:
    """Phrase dite quand la relance n'est pas permise ou a déjà eu lieu (aucune écriture réussie)."""
    if claims_reminder(text):
        return REMIND_DEFAULT if reminders_on else NOT_SAVED["coupe"]
    return DEFAULT_REPLY
