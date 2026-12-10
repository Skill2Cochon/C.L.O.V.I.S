"""Règles de sécurité de Clovis.

Tout ce que Clovis fait sur le téléphone passe par ce fichier. Le cerveau (DeepSeek)
ne peut pas le contourner : les vérifications sont faites par le serveur, pas par le modèle.
"""
import hashlib
import ipaddress
import json
import math
import re
import unicodedata
import urllib.parse
from dataclasses import dataclass
from typing import Callable

from . import i18n, notif_levels, providers, whatsnew

# Apps que Clovis ne lit jamais et ne touche jamais : banque, crypto, identité, codes 2FA.
BLOCKED_PACKAGES = frozenset({
    "com.ing.banking",
    "de.number26.android",
    "be.bmid.itsme",
    "be.mobapp.myedenred",
    "com.binance.dev",
    "com.coinbase.android",
    "com.bitget.exchange",
    "com.wallet.crypto.trustapp",
    "com.nicehash.metallum",
    "com.google.android.apps.authenticator2",
    "com.azure.authenticator",
    "oracle.idm.mobile.authenticator",
    "com.google.android.apps.walletnfcrel",
    "com.google.android.contactkeys",
})

# Filet de sécurité pour les apps installées plus tard : mots-clés dans le nom de paquet.
# « termux » : le terminal où tourne Clovis lui-même (et ~/.clovis : journal, mémoire, personnes, clés).
BLOCKED_KEYWORDS = (
    "bank", "banking", "authenticator", "wallet", "crypto", "password",
    "keepass", "bitwarden", "1password", "lastpass", "paypal", "payconiq", "itsme", "termux",
)

# L'app Clovis (sa page et ses réglages) et Portal (son accès à l'écran) : Clovis peut les lire et en sortir
# (retour, accueil), jamais y appuyer ni y écrire. Sinon un texte lu à l'écran pourrait lui faire couper ses propres
# protections (cartes d'accord, journal, plafond d'actions…). Pas dans BLOCKED_PACKAGES : lire l'écran doit rester
# possible quand la page est au premier plan.
SELF_PACKAGES = frozenset({"app.clovis.pocket", "com.mobilerun.portal"})
SELF_INPUT_TOOLS = frozenset({"tap", "type_text"})
SELF_INPUT_KEYS = frozenset({"enter", "delete"})
SELF_REFUSAL = "Erreur : Clovis ne modifie pas ses propres réglages (app Clovis ou Portal)."

# Principe (demande de l'utilisateur, 13/11/2026) : Clovis prépare tout sans rien demander ;
# seul le geste final, sensible ou irréversible, attend son accord.

# Écrans de sécurité du système (permissions, installation d'apps). Lot 4 (spec v2-lot4 §2.2) : Clovis n'y fait plus
# AUCUN geste, quel que soit `confirm_mode` (`screen_guard`, avant toute carte) ; la carte reste le second rempart.
ALWAYS_CONFIRM_PACKAGES = frozenset({
    "com.google.android.permissioncontroller",
    "com.android.permissioncontroller",
    "com.google.android.packageinstaller",
    "com.android.packageinstaller",
    "com.lbe.security.miui",          # Xiaomi : gestionnaire des permissions
    "com.miui.packageinstaller",      # Xiaomi : installateur
})
PERMISSION_SCREEN_PACKAGES = ALWAYS_CONFIRM_PACKAGES
# Réglages Android pendant les 3 minutes qui suivent une ouverture de page par `phone_access` : gestes refusés aussi.
SETTINGS_GUARD_S = 180
# Volet des notifications et des réglages rapides (spec v2-raccourcis §4.8, R0) : ni lecture d'écran ni geste libre.
SHADE_PACKAGE = "com.android.systemui"
GUARDED_GESTURES = frozenset({"tap", "type_text", "swipe", "press"})
GLOBAL_KEYS = frozenset({"back", "home", "recents", "notifications"})
SYSTEM_SCREEN_REFUSAL = ("Erreur : écran d'autorisation d'Android. Clovis n'y appuie pas, n'y écrit pas et n'y fait "
                         "aucun geste : l'utilisateur décide lui-même. Dis-lui de choisir à l'écran.")
SHADE_REFUSAL = ("Erreur : Volet ouvert, fermez-le d'abord. Clovis ne lit pas le volet et n'y appuie pas (seuls Retour "
                 "et Accueil y sont permis). Pour les notifications, utilise list_notifications. Si c'est l'écran de "
                 "verrouillage, dis qu'il faut déverrouiller le téléphone.")
UNREADABLE_REFUSAL = ("Erreur : écran illisible (app au premier plan inconnue), rien n'a été fait. Relis l'écran "
                      "puis réessaie.")


def screen_guard(tool: str, package: str | None, settings_guarded: bool = False, key: str | None = None) -> str | None:
    """Second filet du serveur (l'app refuse la première) : phrase de refus, ou None si le geste peut continuer.

    Volet (`com.android.systemui`) : lecture d'écran, appui, saisie, glissement et touches Entrée / Effacer refusés ;
    Retour, Accueil, Récents et Notifications restent permis (ils servent à sortir). Écrans de permission et
    d'installation : tout geste refusé, toujours. Réglages Android : tout geste refusé pendant la fenêtre qui suit une
    ouverture de page par Clovis (`settings_guarded`). Jamais une carte : Clovis n'accorde rien à la place de
    l'utilisateur, même en `confirm_mode = never`."""
    name = (package or "").lower()
    if not name:   # fenêtre illisible : aucun geste (l'app refuse aussi, code « internal »)
        return UNREADABLE_REFUSAL if tool in GUARDED_GESTURES else None
    if name == SHADE_PACKAGE:
        if tool == "read_screen" or (tool in GUARDED_GESTURES and not (tool == "press" and key in GLOBAL_KEYS)):
            return SHADE_REFUSAL
        return None
    if tool not in GUARDED_GESTURES:
        return None
    if name in PERMISSION_SCREEN_PACKAGES or (settings_guarded and name == SETTINGS_PACKAGE):
        return SYSTEM_SCREEN_REFUSAL
    return None

# Outils directs qui exigent toujours un « oui » explicite (irréversibles, parfois payants).
CONFIRM_TOOLS = frozenset({"call", "send_sms", "reply_message"})

# Boutons dont l'effet est définitif : l'appui attend ton accord.
# Volontairement absents, car réversibles ou simples étapes de préparation :
# partager, transférer, effacer (un champ), confirmer, valider, autoriser.
RISKY_LABEL = re.compile(
    r"\b(envoyer|send|payer|pay|acheter|buy|commander|order now|passer la commande|"
    r"supprimer|delete|publier|poster|d[eé]sinstaller|uninstall|"
    r"r[eé]initialiser|reset|virement|vider la corbeille)\b",
    re.IGNORECASE,
)

# Dans la boutique d'apps, installer ou acheter attend aussi ton accord.
STORE_PACKAGE = "com.android.vending"
STORE_LABEL = re.compile(r"\b(installer|install|acheter|buy|s'abonner|subscribe)\b", re.IGNORECASE)

# Filet de sécurité absolu : étapes de modèle pour une seule demande. La limite atteinte en pratique est le budget
# d'actions (`action_mode`, voir plus bas), jamais celle-ci.
MAX_STEPS = 300


# Un accord n'est reconnu que si la phrase ENTIÈRE est l'une de celles-ci : jamais un début de phrase,
# jamais un verbe d'action seul (« envoie… », « appelle… » sont de nouvelles demandes, pas un oui).
YES_PHRASES = frozenset({
    "oui", "ouais", "oui oui", "d accord", "oui d accord", "confirme", "je confirme", "oui je confirme",
    "c est bon", "oui c est bon", "vas y", "oui vas y", "oui envoie", "oui envoie le", "oui confirme",
    "yes", "yeah", "yep", "yes please", "yes confirm", "yes send", "yes send it", "go ahead", "confirm",
    "i confirm", "yes i confirm", "sure",
})
# Un refus peut être un début de phrase : se tromper dans ce sens n'exécute rien.
NO_PHRASES = ("non", "annule", "stop", "arrete", "laisse tomber", "n envoie pas", "n envoie rien", "pas maintenant",
              "ne fais pas ca", "refuse", "no", "nope", "cancel", "don t", "dont", "never mind", "not now", "abort")
# Une négation à côté d'un mot d'accord (« pas d'accord », « envoie pas », « oui mais non ») est un refus.
NEGATION_WORDS = frozenset({"pas", "ne", "n", "non", "rien", "jamais", "surtout", "no", "not", "don", "dont", "never"})
ACCORD_WORDS = frozenset({"oui", "ouais", "accord", "confirme", "valide", "ok", "okay", "envoie", "envoyer", "appelle",
                          "yes", "yeah", "confirm", "send", "call"})
VERDICT_MAX_WORDS = 6


def spoken_verdict(text: str) -> bool | None:
    """Vrai si la phrase entière est un accord (« oui », « d'accord »), Faux si c'est un refus, None sinon.

    Dans le doute, ce n'est jamais un oui : une demande (« envoie pas le message », « appelle Paul »)
    ou une phrase négative ne valide jamais une carte d'accord.
    """
    decomposed = unicodedata.normalize("NFD", text.lower())
    plain = "".join(char for char in decomposed if unicodedata.category(char) != "Mn")
    words = re.sub(r"[^a-z0-9]+", " ", plain).split()
    if not words or len(words) > VERDICT_MAX_WORDS:
        return None
    phrase = " ".join(words)
    if any(phrase == known or phrase.startswith(known + " ") for known in NO_PHRASES):
        return False
    if NEGATION_WORDS.intersection(words):
        return False if ACCORD_WORDS.intersection(words) else None
    return True if phrase in YES_PHRASES else None


# Accord « large » : sert à IMPOSER une carte (jamais à en valider une), donc volontairement plus large que YES_PHRASES.
BARE_AGREEMENT_WORDS = frozenset({
    "oui", "ouais", "ok", "okay", "d", "accord", "vas", "y", "c", "est", "bon", "parfait", "super", "go", "yes",
    "merci", "bien", "sur", "volontiers", "carrement", "allez",
})


def bare_agreement(text: str) -> bool:
    """Vrai si TOUS les mots de la phrase sont des mots d'accord (« ok », « ouais vas-y », « parfait »), sans négation."""
    words = normalize_words(text)
    if not words or len(words) > VERDICT_MAX_WORDS or NEGATION_WORDS.intersection(words):
        return False
    return all(word in BARE_AGREEMENT_WORDS for word in words)


# ---------------------------------------------------------------- file de demandes (2.0) : priorité, ordres d'arrêt
PRIORITY_HIGH = "haute"
PRIORITY_NORMAL = "normale"
URGENT_WORDS = frozenset({
    "urgent", "urgente", "urgence", "urgemment", "immediatement", "maintenant", "vite", "rapidement", "secours",
    "samu", "pompiers", "ambulance", "112", "asap", "depeche",
})
URGENT_RUNS = (("tout", "de", "suite"), ("sur", "le", "champ"), ("sans", "attendre"))
# « pas urgent », « rien d'urgent », « pas maintenant » : la négation juste avant (2 mots au plus) annule l'urgence.
URGENCY_NEGATIONS = frozenset({"pas", "rien", "jamais", "plus"})
# Mots de politesse ou d'appel ignorés autour d'un ordre d'arrêt (« Jarvis, stop », « arrête s'il te plaît »).
STOP_FILLER = frozenset({"hey", "he", "eh", "jarvis", "clovis", "stp", "svp", "s", "il", "te", "vous", "plait",
                         "merci", "please", "thanks", "thank", "you"})
# 18/11 (1.32) : abandons dits à voix haute (« Non, rien, oublie »), phrase ENTIÈRE seulement. Jamais « c est bon » ni
# « non » seuls : « c est bon » est un accord de carte (YES_PHRASES). `spoken_verdict(phrase)` n'est jamais Vrai pour eux.
ABANDON_PHRASES = frozenset({
    "oublie", "oublie ca", "non oublie", "rien", "non rien", "rien oublie", "non rien oublie", "non rien laisse tomber",
    "non laisse tomber", "rien du tout", "non rien du tout", "abandonne", "j abandonne", "c est rien",
    "non c est rien", "never mind", "nevermind", "forget it", "no forget it", "drop it", "nothing", "no nothing"})
STOP_PHRASES = frozenset({"stop", "stoppe", "arrete", "arrete toi", "arrete ca", "annule", "annule ca",
                          "laisse tomber", "stop stop", "c est bon arrete",
                          "cancel", "cancel it", "cancel that", "stop it", "stop that"}) | ABANDON_PHRASES
STOP_ALL_PHRASES = frozenset({"annule tout", "arrete tout", "stop tout", "stoppe tout", "laisse tout tomber",
                              "annule toutes les demandes", "annule tout ca", "arrete tout ca",
                              "cancel all", "cancel everything", "stop all", "stop everything", "abort all"})


def _negated_before(words: list[str], index: int) -> bool:
    return bool(URGENCY_NEGATIONS.intersection(words[max(0, index - 2):index]))


def request_priority(text: str) -> str:
    """« haute » si la demande dit son urgence (urgent, tout de suite, vite, secours…), sans négation juste avant ;
    « normale » sinon. Règle déterministe sur les mots, jamais le modèle. « au plus vite » reste urgent."""
    words = normalize_words(text or "")
    for index, word in enumerate(words):
        if word in URGENT_WORDS and (word == "vite" and words[max(0, index - 2):index] == ["au", "plus"]
                                     or not _negated_before(words, index)):
            return PRIORITY_HIGH
    for run in URGENT_RUNS:
        for index in range(len(words) - len(run) + 1):
            if tuple(words[index:index + len(run)]) == run and not _negated_before(words, index):
                return PRIORITY_HIGH
    return PRIORITY_NORMAL


# 30/11 (1.66) : ordre de silence (notes internes § 3). Copie IDENTIQUE du contrat
# tests/fixtures/silence_contract.json (pytest le vérifie ; l'app Java porte la même). Jamais un accord de carte.
SILENCE_PHRASES = frozenset((
    "silence", "chut", "tais toi", "taisez vous", "taisez", "tais toi donc", "arrete de parler", "arretez de parler",
    "arrete de causer", "arrete de jacasser", "ne parle plus", "parle plus", "ne dis rien", "dis rien",
    "ne dis plus rien", "dis plus rien", "plus un mot", "pas un mot", "ca suffit", "c est assez", "assez", "ferme la",
    "la ferme", "boucle la", "mets toi en veille", "met toi en veille", "mettez vous en veille", "en veille",
    "veille", "retourne en veille", "retourne dormir", "rendors toi", "rendort toi", "dors", "va dormir",
    "laisse moi tranquille", "laissez moi tranquille", "fous moi la paix", "fiche moi la paix", "foutez moi la paix",
    "pas maintenant", "je ne te parlais pas", "je te parlais pas", "je ne parlais pas a toi", "je parlais pas a toi",
    "c est pas a toi que je parle", "ce n est pas a toi que je parle", "je ne t ai pas appele", "je t ai pas appele",
    "fausse alerte", "c etait pas pour toi", "ce n etait pas pour toi", "ta gueule", "ferme ta gueule",
    "ferme ta bouche", "ferme ton clapet", "ta bouche", "la ferme toi", "boucle la toi", "ta gueule toi", "shut up",
    "be quiet", "quiet", "hush", "stop talking", "enough", "that s enough", "go to sleep", "leave me alone",
    "not now", "false alarm", "tes toi", "t es toi", "tait toi", "taie toi", "tai toi", "tes toit", "tais toit",
    "chute", "chutt", "chuut", "chuuut", "chhut", "silences", "si lance", "si lence", "silence silence", "ta gueul",
    "t a gueule", "ta geule", "ferme la toi", "boucles la", "boucle las", "mais toi en veille", "shot up", "shut op",
))
SILENCE_HEADS = frozenset((
    "oh", "bon", "allez", "ok", "okay", "mais", "non", "bref", "c est bon", "ca va", "stop", "bon ben", "putain",
    "merde",
))
SILENCE_TAILS = frozenset((
    "maintenant", "tout de suite", "un peu", "deja", "now", "bordel", "putain", "merde", "please", "toi",
))
SILENCE_MAX_WORDS = 8
SILENCE_MAX_USEFUL = 4

STOP_WORDS = frozenset(w for phrase in STOP_PHRASES | STOP_ALL_PHRASES | SILENCE_PHRASES for w in phrase.split())


def _stop_filler(name: object) -> frozenset:
    """STOP_FILLER plus les mots du nom choisi (validé) ; un mot d'ordre (« stop », « tout »…) n'est jamais retiré."""
    if not isinstance(name, str) or not _valid_name(name):
        return STOP_FILLER
    return STOP_FILLER | frozenset(w for w in normalize_words(name) if w not in STOP_WORDS)


_SILENCE_CHUT = re.compile(r"^ch+u+t+e?$")
_SILENCE_PLAIN = SILENCE_PHRASES | frozenset(["chut"])
_SILENCE_KEEP_END = frozenset({"vous", "te"})   # double comparaison : « taisez vous » garde son « vous » final


def _silence_core(words: tuple) -> bool:
    phrase = " ".join(words)
    if phrase in SILENCE_PHRASES or (len(words) == 1 and _SILENCE_CHUT.match(words[0])):
        return True
    half = len(words) // 2   # deux fois la même formule courte (« chut chut »)
    return len(words) % 2 == 0 and 0 < half <= 2 and words[:half] == words[half:] and (
        " ".join(words[:half]) in SILENCE_PHRASES or (half == 1 and bool(_SILENCE_CHUT.match(words[0]))))


def _strip_runs(words: tuple, runs: tuple, end: bool) -> list:
    """Toutes les façons de retirer 0 à 2 renforts (listes fermées) au début ou à la fin ; (reste, mots retirés)."""
    found, frontier = [(words, ())], [(words, ())]
    for _ in range(2):
        nxt = []
        for rest, taken in frontier:
            for run in runs:
                n = len(run)
                if len(rest) > n and (rest[-n:] if end else rest[:n]) == run:
                    nxt.append((rest[:-n] if end else rest[n:], taken + run))
        found.extend(nxt)
        frontier = nxt
    return found


def silence_order(text: str, name: object = None) -> bool:
    """Vrai si la phrase est un ordre de silence (« silence », « tais-toi », « ta gueule »…) : un cœur qui est
    EXACTEMENT une formule, entouré seulement de mots d'appel/politesse et de renforts (listes fermées). Pure, jamais
    un accord. Plus de SILENCE_MAX_WORDS mots, ou plus de SILENCE_MAX_USEFUL mots utiles avec renforts : non."""
    words = normalize_words(text or "")
    if not words or len(words) > SILENCE_MAX_WORDS:
        return False
    base = _stop_filler(name) | {"please"}
    heads = tuple(tuple(h.split()) for h in SILENCE_HEADS)
    tails = tuple(tuple(t.split()) for t in SILENCE_TAILS)
    for filler in (base, base - _SILENCE_KEEP_END):
        trimmed = list(words)
        while trimmed and trimmed[0] in filler:
            trimmed.pop(0)
        while trimmed and trimmed[-1] in filler:
            trimmed.pop()
        for after_head, head in _strip_runs(tuple(trimmed), tuple(heads), False):
            for core, tail in _strip_runs(after_head, tails, True):
                useful = sum(w not in filler for w in core) + bool(head) * 1 + bool(tail) * 1   # un renfort = 1 mot utile
                if core and _silence_core(core) and (not (head or tail) or useful <= SILENCE_MAX_USEFUL):
                    return True
    return False


def stop_order(text: str, name: object = None) -> str | None:
    """« silence » pour un ordre de silence (1.66), « stop » pour un ordre d'arrêt de la demande en cours, « tout » s'il vise aussi la file, None sinon.

    Phrase ENTIÈRE seulement (mots d'appel et de politesse retirés aux deux bouts) : « arrête la musique » ou
    « annule le rendez-vous » sont des demandes, pas des ordres d'arrêt. `name` = nom choisi de l'assistant
    (« Pégase, stop ») ; « jarvis » reste toujours un mot d'appel."""
    filler = _stop_filler(name)
    words = normalize_words(text or "")
    while words and words[0] in filler:
        words = words[1:]
    while words and words[-1] in filler:
        words = words[:-1]
    if silence_order(text, name):   # 1.66 : avant « tout » et « stop », rien ne se dit
        return "silence"
    phrase = " ".join(words)
    if phrase in STOP_ALL_PHRASES:
        return "tout"
    return "stop" if phrase in STOP_PHRASES else None


ABANDON_REPLIES = ("Compris", "Très bien", "À vos ordres")


def abandon_reply(address_form: object, n: int) -> str:
    """Formule brève dite à un ordre d'arrêt textuel : « Compris, monsieur. », « Très bien, monsieur. », « À vos ordres,
    monsieur. » selon `n` modulo 3 ; « , madame » ou rien selon le réglage `address_form` (invalide : le défaut)."""
    form = read_setting("address_form", address_form)
    return "%s%s." % (ABANDON_REPLIES[int(n) % len(ABANDON_REPLIES)], "" if form == ADDRESS_NONE else ", " + form)


def is_blocked(package: str | None) -> bool:
    """Vrai si Clovis n'a pas le droit de lire ni de toucher cette app."""
    if not package:
        return False
    name = package.lower()
    if name in BLOCKED_PACKAGES:
        return True
    return any(word in name for word in BLOCKED_KEYWORDS)


def touches_self(tool: str, package: str | None, key: str | None = None) -> bool:
    """Vrai si ce geste appuierait ou écrirait dans l'app Clovis ou dans Portal (refusé par le serveur)."""
    if (package or "").lower() not in SELF_PACKAGES:
        return False
    return tool in SELF_INPUT_TOOLS or (tool == "press" and key in SELF_INPUT_KEYS)


# Réglage « cartes d'accord » (clé `confirm_mode` de la configuration), lu à chaque geste.
CONFIRM_NEVER = "never"
CONFIRM_MONEY_SYSTEM = "money_system"
CONFIRM_ALWAYS = "always"
CONFIRM_MODES = frozenset({CONFIRM_NEVER, CONFIRM_MONEY_SYSTEM, CONFIRM_ALWAYS})
DEFAULT_CONFIRM_MODE = CONFIRM_MONEY_SYSTEM

# Niveau intermédiaire : argent (payer, acheter, commander, s'abonner, virement) et réinitialiser / désinstaller.
# La boutique d'apps (STORE_LABEL) et les écrans système (ALWAYS_CONFIRM_PACKAGES) gardent leur carte.
MONEY_SYSTEM_LABEL = re.compile(
    r"\b(payer|pay|paiement|payment|checkout|acheter|achat|buy|purchase|commander|order now|place order|"
    r"(?:passer|valider|confirmer|finaliser)(?: la| votre| ma)? commande|abonnement|s'abonner|subscribe|"
    r"virement|d[eé]sinstaller|uninstall|r[eé]initialiser|reset)\b",
    re.IGNORECASE,
)

# Réglages Android : réinitialisation d'usine, effacement, et écrans d'accès spéciaux (accessibilité, sources
# inconnues, administrateur de l'appareil, accès aux notifications) gardent leur carte en mode intermédiaire.
SETTINGS_PACKAGE = "com.android.settings"
SETTINGS_LABEL = re.compile(
    r"(effacer toutes les donn[eé]es|erase all data|r[eé]tablir la configuration d'usine|configuration d'usine|"
    r"factory|vider le stockage|clear storage|autoriser cette source|allow from this source)",
    re.IGNORECASE,
)
# Texte d'un écran d'accès spécial (corps de l'écran, pas son entrée de menu) : tout appui y garde sa carte,
# sauf la navigation (retour, recherche).
SETTINGS_SCREEN = re.compile(
    r"(utiliser le service|use .{0,40} service|services? t[eé]l[eé]charg[eé]s?|downloaded (?:apps|services)|"
    r"installer des applications inconnues|install unknown apps|autoriser depuis cette source|"
    r"allow from this source|applications? d'administration de l'appareil|device admin apps|"
    r"autoriser l'acc[eè]s aux notifications|allow notification access)",
    re.IGNORECASE,
)
SETTINGS_NAV_LABEL = re.compile(r"^\W*(retour|back|navigate up|remonter|rechercher|search|plus d'options)\b",
                                re.IGNORECASE)
SETTINGS_GRANT_LABEL = re.compile(
    r"^\W*(autoriser|allow|activer|enable|activate|turn on)\b", re.IGNORECASE)
# Jamais appuyés par Clovis dans les Réglages (`grants_access`), quel que soit le mode des cartes.
SETTINGS_BARE_GRANT = re.compile(r"^\W*(autoriser|allow)\W*$", re.IGNORECASE)
SETTINGS_SOURCE_GRANT = re.compile(r"(autoriser (?:cette|depuis cette) source|allow from this source)",
                                   re.IGNORECASE)
SETTINGS_USE_LABEL = re.compile(r"^\W*(utiliser|use)\b", re.IGNORECASE)
SWITCH_KIND = re.compile(r"(switch|toggle|checkbox|compoundbutton)", re.IGNORECASE)
GRANT_REFUSAL = ("Erreur : ce bouton des Réglages accorderait un accès. Clovis n'accorde jamais rien à la place de "
                 "l'utilisateur : dis-lui ce qu'il faut activer et laisse-le appuyer lui-même.")

# Numéros surtaxés (après normalisation en format national) : BE 070/090, FR 089 ; 090 couvre aussi les 0900 de
# Suisse, d'Allemagne, des Pays-Bas. Pays dont les surtaxés ne commencent pas par 0 : HOME_PREMIUM.
PREMIUM_PREFIXES = ("070", "090", "089")
HOME_PREMIUM = {"34": ("803", "806", "807", "905"), "39": ("89",), "1": ("900",)}
MIN_PLAIN_NUMBER_DIGITS = 8

# Réglage « pays de l'utilisateur » (clé `home_country`, indicatif sans « + ») : un numéro sans indicatif est de ce
# pays, et seul son indicatif est « domestique ». Défaut : la Belgique, qui garde aussi +33 comme avant.
HOME_COUNTRIES = ("32", "33", "41", "352", "31", "49", "44", "34", "39", "1", "212", "213", "216", "961")
DEFAULT_HOME_COUNTRY = "32"
FAMILIAR_CODES = {"32": ("32", "33")}
# Pas de préfixe national « 0 » : le numéro sans indicatif s'écrit tel quel après l'indicatif (Italie : le 0 des fixes
# fait partie du numéro). Amérique du Nord : le préfixe national est « 1 ».
NO_TRUNK_ZERO = frozenset({"352", "34", "216", "39"})
NANP = "1"
# Plan nord-américain : avec home "1", ces indicatifs régionaux (Caraïbes, territoires hors États-Unis / Canada) restent
# ÉTRANGERS (arnaque au rappel), même s'ils s'écrivent +1.
NANP_FOREIGN_AREA_CODES = frozenset({
    "242", "246", "264", "268", "284", "340", "345", "441", "473", "649", "658", "664", "670", "671", "684", "721",
    "758", "767", "784", "787", "809", "829", "849", "868", "869", "876", "939",
})

# Réglage « forme d'adresse » (clé `address_form`) : comment Clovis s'adresse à l'utilisateur. Défaut : choix de l'auteur.
ADDRESS_MONSIEUR = "monsieur"
ADDRESS_MADAME = "madame"
ADDRESS_NONE = "aucune"
ADDRESS_FORMS = (ADDRESS_MONSIEUR, ADDRESS_MADAME, ADDRESS_NONE)
DEFAULT_ADDRESS_FORM = ADDRESS_MONSIEUR

# Réglage « propositions de réponse » (clé `copilot_proposals`) : sur_demande = Clovis explique puis demande ce que
# l'utilisateur veut faire ; d_office = il dit aussi une réponse toute prête (comportement 1.15). Défaut : choix de l'auteur.
PROPOSALS_ON_REQUEST = "sur_demande"
PROPOSALS_UPFRONT = "d_office"
COPILOT_PROPOSALS_MODES = (PROPOSALS_ON_REQUEST, PROPOSALS_UPFRONT)
DEFAULT_COPILOT_PROPOSALS = PROPOSALS_ON_REQUEST


def home_code(home: object) -> str:
    """Indicatif du pays de l'utilisateur valide ; une valeur inconnue donne le défaut (32)."""
    return home if isinstance(home, str) and home in HOME_COUNTRIES else DEFAULT_HOME_COUNTRY


def domestic_codes(home: object = DEFAULT_HOME_COUNTRY) -> tuple[str, ...]:
    """Indicatifs jamais « étrangers » pour ce pays : le sien (et +33 pour la Belgique, comme avant le réglage)."""
    code = home_code(home)
    return FAMILIAR_CODES.get(code, (code,))


def domestic_national(digits: str, home: object = DEFAULT_HOME_COUNTRY) -> str | None:
    """Format national des chiffres d'un numéro international (sans « + ») d'un indicatif domestique ; None sinon."""
    code = next((c for c in domestic_codes(home) if digits.startswith(c)), None)
    if code is None:
        return None
    rest = digits[len(code):]
    return rest if code in NO_TRUNK_ZERO or code == NANP else "0" + rest


def confirm_mode(value: object) -> str:
    """Mode de cartes d'accord valide ; une clé absente ou invalide donne le mode par défaut (money_system)."""
    return value if isinstance(value, str) and value in CONFIRM_MODES else DEFAULT_CONFIRM_MODE


# Réglage « écoute de suite » (clé `follow_up_mode`) : quand le micro se rouvre sans mot d'éveil après Clovis.
FOLLOW_UP_NEVER = "never"
FOLLOW_UP_QUESTION = "question"
FOLLOW_UP_ALWAYS = "always"
FOLLOW_UP_MODES = frozenset({FOLLOW_UP_NEVER, FOLLOW_UP_QUESTION, FOLLOW_UP_ALWAYS})
DEFAULT_FOLLOW_UP_MODE = FOLLOW_UP_QUESTION


def follow_up_mode(value: object) -> str:
    """Mode d'écoute de suite valide ; une clé absente ou invalide donne le mode par défaut (question)."""
    return value if isinstance(value, str) and value in FOLLOW_UP_MODES else DEFAULT_FOLLOW_UP_MODE


def _plain_label(label: str | None) -> str:
    """Libellé avec apostrophes typographiques ramenées à « ' »."""
    return (label or "").replace("’", "'").replace("‘", "'").replace("ʼ", "'")


def is_premium_or_short_number(number: str | None, home: object = DEFAULT_HOME_COUNTRY) -> bool:
    """Vrai pour un numéro illisible, un code court (< 8 chiffres) ou un préfixe surtaxé du pays `home`."""
    raw = str(number or "").strip()
    digits = re.sub(r"\D", "", raw)
    if digits.startswith("00"):
        digits = digits[2:]
        international = True
    else:
        international = raw.startswith("+")
    code = home_code(home)
    if international:
        national = domestic_national(digits, code)  # +32 / +33 -> format national belge ou français (défaut)
        if national is None:  # étranger : aucun préfixe national (seul un « +0… » mal formé tombe sous 070/090/089)
            return len(digits) < MIN_PLAIN_NUMBER_DIGITS or digits.startswith(PREMIUM_PREFIXES)
        digits = national
    elif code == NANP and len(digits) == 11 and digits.startswith(NANP):
        digits = digits[1:]
    return len(digits) < MIN_PLAIN_NUMBER_DIGITS or digits.startswith(HOME_PREMIUM.get(code, PREMIUM_PREFIXES))


def needs_confirmation(tool: str, package: str | None = None, label: str | None = None,
                       mode: str = CONFIRM_ALWAYS, number: str | None = None,
                       known_contact: bool = False, screen_text: str | None = None,
                       home: object = DEFAULT_HOME_COUNTRY) -> str | None:
    """Renvoie la raison pour laquelle ton accord est requis, ou None si l'action est libre.

    C'est LE réglage d'autonomie de Clovis. Plus cette fonction renvoie souvent une raison,
    plus Clovis est prudent (et plus il te sollicite). `mode` : never (jamais), money_system
    (argent, écrans système, réinitialisation) ou always (comportement historique, par défaut ici).
    En money_system, un appel ou SMS n'est libre que vers un contact connu (`known_contact`) dont le numéro
    n'est ni un code court ni un préfixe surtaxé (du pays `home`).
    """
    reason = _full_reason(tool, package, label, screen_text)
    mode = confirm_mode(mode)
    if reason is None or mode == CONFIRM_ALWAYS:
        return reason
    if mode == CONFIRM_NEVER:
        return None
    if tool in CONFIRM_TOOLS:
        return None if known_contact and not is_premium_or_short_number(number, home) else reason
    plain = _plain_label(label)
    if package in ALWAYS_CONFIRM_PACKAGES:
        return reason
    if _settings_sensitive(package, plain, screen_text):
        return reason
    if package == STORE_PACKAGE and plain and STORE_LABEL.search(plain):
        return reason
    return reason if plain and MONEY_SYSTEM_LABEL.search(plain) else None


def _settings_sensitive(package: str | None, plain: str, screen_text: str | None) -> bool:
    """Appui sensible dans les Réglages : effacement d'usine, bouton Autoriser/Activer, écran d'accès spécial."""
    if package != SETTINGS_PACKAGE or not plain:
        return False
    if SETTINGS_LABEL.search(plain) or SETTINGS_GRANT_LABEL.search(plain):
        return True
    return bool(screen_text and SETTINGS_SCREEN.search(_plain_label(screen_text))
                and not SETTINGS_NAV_LABEL.search(plain))


def grants_access(package: str | None, label: str | None, kind: str | None = None,
                  screen_text: str | None = None) -> bool:
    """Vrai si un appui dans les Réglages accorderait un accès à la place de l'utilisateur : bouton « Autoriser » /
    « Allow » seul, « Autoriser cette source », ou, sur un écran d'accès spécial (`SETTINGS_SCREEN`), un bouton
    Activer / Utiliser ou un interrupteur. Refusé avant toute carte, quel que soit `confirm_mode` (lot 4 : Clovis
    n'accorde jamais rien). Navigation et entrées de menu restent permises."""
    if package != SETTINGS_PACKAGE:
        return False
    plain = _plain_label(label)
    if not plain or SETTINGS_NAV_LABEL.search(plain):
        return False
    if SETTINGS_BARE_GRANT.search(plain) or SETTINGS_SOURCE_GRANT.search(plain):
        return True
    if not (screen_text and SETTINGS_SCREEN.search(_plain_label(screen_text))):
        return False
    return bool(SETTINGS_GRANT_LABEL.search(plain) or SETTINGS_USE_LABEL.search(plain)
                or SWITCH_KIND.search(kind or ""))


def _full_reason(tool: str, package: str | None, label: str | None, screen_text: str | None = None) -> str | None:
    plain = _plain_label(label)
    if tool in CONFIRM_TOOLS:
        return "action directe sensible (appel ou SMS)"
    if package in ALWAYS_CONFIRM_PACKAGES:
        return "écran de sécurité du système (permission ou installation)"
    if plain and (RISKY_LABEL.search(plain) or MONEY_SYSTEM_LABEL.search(plain)):
        return "geste définitif : « %s »" % plain.strip()[:60]
    if _settings_sensitive(package, plain, screen_text):
        return "réglage système sensible : « %s »" % plain.strip()[:60]
    if package == STORE_PACKAGE and plain and STORE_LABEL.search(plain):
        return "installation ou achat dans la boutique : « %s »" % plain.strip()[:60]
    return None


# ---------------------------------------------------------------- ordre explicite de l'utilisateur
# Deux catégories seulement peuvent se passer de carte d'accord quand l'utilisateur a ordonné le geste
# avec des mots clairs : l'envoi d'un message et l'appel. Tout le reste garde TOUJOURS sa carte.

# Seulement des verbes sans autre sens courant : pas « dis », « envoi », « telephone », « rappelle ».
SEND_VERBS = frozenset({"envoie", "envoyer", "reponds", "repondre", "ecris", "ecrire", "transmets",
                        "send", "reply", "text", "write"})
CALL_VERBS = frozenset({"appelle", "appeler", "call", "dial", "ring"})
ORDER_VERBS = {"send": SEND_VERBS, "call": CALL_VERBS}
# Négation ou report d'un verbe : dans les 3 mots qui le précèdent (« ne pas l'envoyer », « sans l'envoyer »,
# « avant de l'envoyer ») ou les 2 qui le suivent (« envoie pas », « envoie plus tard »).
# Relecture M1 : « inutile de répondre », « évite de répondre », « oublie de… », « besoin de… » : jamais un ordre.
NEGATION_BEFORE = frozenset({"n", "ne", "sans", "pas", "jamais", "plus", "avant", "attends", "attendre",
                             "inutile", "evite", "eviter", "oublie", "besoin", "peine", "arrete", "refuse",
                             "interdis", "not", "don", "dont", "never", "without", "avoid", "before", "wait",
                             "stop", "cancel"})   # relecture 2 (M1-bis) + 1.90 bilingue EN
NEGATION_AFTER = frozenset({"pas", "jamais", "rien", "plus", "encore", "not", "never"})
HOLD_WORDS = frozenset({"attends", "attendre", "wait"})
# Une demande qui parle d'argent garde toujours sa carte.
PAYMENT_WORDS = frozenset({"euro", "euros", "eur", "virement", "virer", "payer", "paye", "paie", "paiement",
                           "dollar", "dollars", "pay", "payment", "transfer", "wire", "usd"})
# Seules ces apps de messagerie ont un bouton « Envoyer » dispensable de carte ; toute autre app garde sa carte.
MESSAGING_PACKAGES = frozenset({
    "com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging", "com.samsung.android.messaging",
    "org.telegram.messenger", "org.thoughtcrime.securesms", "com.google.android.gm", "com.facebook.orca",
    "com.discord",
})
MIN_QUOTE_WORDS = 2
SEND_LABEL_WORDS = frozenset({"envoyer", "send"})
# Libellé d'un vrai bouton d'envoi de message : rien d'autre que ces mots (« Envoyer le paiement » garde sa carte).
SEND_BUTTON_WORDS = SEND_LABEL_WORDS | {"message", "le", "la", "sms", "mms", "maintenant", "now"}


def normalize_words(text: str) -> list[str]:
    """Mots en minuscules sans accents, ponctuation remplacée par des espaces (« n'envoie » -> n, envoie)."""
    decomposed = unicodedata.normalize("NFD", text.lower())
    plain = "".join(char for char in decomposed if unicodedata.category(char) != "Mn")
    return re.sub(r"[^a-z0-9]+", " ", plain).split()


def action_category(tool: str, label: str | None = None, package: str | None = None) -> str | None:
    """`send` ou `call` si le geste peut se passer de carte sur ordre explicite, sinon None (carte toujours)."""
    if tool == "call":
        return "call"
    if tool in ("send_sms", "reply_message"):
        return "send"
    if tool != "tap" or not label:
        return None
    if package not in MESSAGING_PACKAGES:
        return None
    risky = {match.group(0).lower() for match in RISKY_LABEL.finditer(label)}
    if risky and risky <= SEND_LABEL_WORDS and set(normalize_words(label)) <= SEND_BUTTON_WORDS:
        return "send"
    return None


def _contains_run(words: list[str], run: list[str]) -> bool:
    size = len(run)
    return size > 0 and any(words[i:i + size] == run for i in range(len(words) - size + 1))


def _is_negated(words: list[str], index: int) -> bool:
    before = words[max(0, index - 3):index]
    return bool(NEGATION_BEFORE.intersection(before)) or bool(NEGATION_AFTER.intersection(words[index + 1:index + 3]))


def _talks_about_money(request_text: str, request: list[str]) -> bool:
    return "€" in request_text or bool(PAYMENT_WORDS.intersection(request))


def explicit_order(category: str | None, request_text: str, user_ordered: object, order_quote: object,
                   recipient_words: frozenset[str] | None = None) -> bool:
    """Vrai si l'utilisateur a clairement ordonné ce geste dans SA demande du tour en cours.

    Le modèle propose (`user_ordered`, `order_quote`), le serveur vérifie : la citation (au moins deux mots) est une
    suite de mots contiguë de la demande, contient un verbe d'ordre de la catégorie suivi d'un complément, et AUCUN
    verbe de la catégorie n'est nié ou différé nulle part dans la demande. Pour un appel ou un SMS,
    `recipient_words` (noms du contact visé) doit apparaître dans la citation. En cas de doute : carte.
    """
    verbs = ORDER_VERBS.get(category or "")
    if verbs is None or user_ordered is not True or not isinstance(order_quote, str):
        return False
    request, quote = normalize_words(request_text), normalize_words(order_quote)
    if len(quote) < MIN_QUOTE_WORDS or not _contains_run(request, quote) or HOLD_WORDS.intersection(request):
        return False
    if not any(word in verbs for word in quote[:-1]):
        return False
    if category == "send" and _talks_about_money(request_text, request):
        return False
    if recipient_words is not None and not recipient_words.intersection(quote):
        return False
    return not any(_is_negated(request, i) for i, word in enumerate(request) if word in verbs)


def may_skip_card(tool: str, package: str | None, label: str | None, request_text: str,
                  user_ordered: object, order_quote: object, recipient_words: frozenset[str] | None = None) -> bool:
    """Vrai si le serveur dispense ce geste de carte d'accord (ordre explicite vérifié)."""
    if tool in CONFIRM_TOOLS and recipient_words is None:
        recipient_words = frozenset()  # appel / SMS : le destinataire doit être nommé
    return explicit_order(action_category(tool, label, package), request_text, user_ordered, order_quote,
                          recipient_words)


# ---------------------------------------------------------------- porte de provenance : ordre explicite vérifié (1.76)
# Quand du contenu de tiers a été lu, un geste qui sort une donnée garde sa carte SAUF si la demande de l'utilisateur
# elle-même l'ordonne : destinataire nommé et texte dicté mot pour mot, appel nommé, lien nu, requête dictée.
# Fonctions pures : l'agent fournit la demande (jamais l'écran, une pièce jointe ou une écoute) et les mots du contact.
REPLY_PRONOUNS = frozenset({"lui", "leur"})
# Clé d'arguments posée par le SERVEUR seul (send_sms, reply_message) : le texte AVANT réécriture au style (§ 10.3), que
# la porte juge ; `agent_tools.execute` écarte toute clé du modèle qui commence par « _ ».
BEFORE_STYLE = "_before_style"
# 1.76 (décision 1) : verbes d'envoi de la PORTE seulement (`SEND_VERBS` et `may_skip_card` ne changent pas) :
# « dis-lui que… », « préviens Sam que… », « annonce à Sam que… » ordonnent un envoi quand le destinataire est nommé
# (ou désigné par un pronom vers un expéditeur lu) ET que le texte est dicté.
PORTE_SEND_VERBS = SEND_VERBS | frozenset({"dis", "dites", "dire", "previens", "prevenir", "avertis", "avertir",
                                           "ecris", "annonce", "annoncer", "tell", "say", "message"})
# « préviens-le », « avertis-la » : ces deux verbes prennent un complément direct (le, la, les) au lieu de « lui ».
DIRECT_OBJECT_VERBS = frozenset({"previens", "prevenir", "avertis", "avertir", "tell", "text", "message"})
DIRECT_PRONOUNS = frozenset({"le", "la", "les", "him", "her", "them"})
# 1.76 (décision 2) : « réponds oui », « réponds : je serai là » : verbe répondre, texte dicté, sans destinataire.
REPLY_VERBS = frozenset({"reponds", "repondre", "repondez", "reply", "answer", "respond"})
# Verbes après lesquels l'utilisateur dicte un texte ou une requête : le texte envoyé doit venir APRÈS l'un d'eux.
DICTATION_VERBS = SEND_VERBS | CALL_VERBS | PORTE_SEND_VERBS | REPLY_VERBS | frozenset({
    "dis", "dire", "demande", "tape", "tapez", "saisis", "cherche", "recherche", "mets", "mettre", "joue", "lance",
    "copie", "copier", "colle", "guide", "navigue", "emmene", "ouvre", "ouvrir", "ecoute", "trouve",
    "saying", "ask", "type", "search", "play", "copy", "paste", "navigate", "open", "listen", "find",
})
LEADING_QUE = frozenset({"que", "qu", "that"})
# Relecture M1 : un verbe adressé à l'utilisateur lui-même (« dis-moi », « écris-moi », « réponds-moi », « tu me dis ») n'ordonne
# aucun envoi : le pronom suit le verbe, ou « me » / « m' » le précède.
SELF_AFTER = frozenset({"moi", "m", "nous", "me", "us"})
SELF_BEFORE = frozenset({"me", "m"})
LOOSE_MAX_CHARS = 200
LOOSE_MAX_DIGITS = 3   # relecture M5 : au-delà, des chiffres que la demande n'a pas dits : carte
_LOOSE_LINK = re.compile(r"https?:|www\.|\b[a-z0-9-]+\.[a-z]{2,}\b", re.IGNORECASE)
# Relecture M5 : lien espacé (« evil . com », « evil .com / x ») ou dit en mots (« evil point com »). Seules des
# extensions qui ne sont pas des mots français courants : « Je suis en route. On arrive » reste une phrase.
_SPACED_LINK = re.compile(
    r"[a-z0-9-](?:\s+\.\s*|\s*\.\s+)(?:com|net|org|io|xyz|app|dev|info|biz|ru|cn|tk|top|site|online|link|ly|gg|fr|be|"
    r"eu|uk|us|ch|nl|sh|cc|tv|ws|co)\b|\b(?:point|dot)\s+(?:com|net|org|fr|be|io|xyz)\b", re.IGNORECASE)
_LINK_LABEL = re.compile(r"[a-z][a-z0-9-]*")
_LINK_TLD = re.compile(r"[a-z]{2,24}")
# Relecture C1 : jeu de caractères d'un texte « dicté » (après NFKC) : lettres latines (accents compris), chiffres
# ASCII, espace et ponctuation courante. Un emoji n'est admis que s'il est dans la demande ; tout le reste (autre
# écriture, chiffres non ASCII, caractères invisibles Cf, contrôles Cc, marques combinantes isolées) : carte.
TEXT_PUNCTUATION = frozenset(" '’‘.,;:!?«»\"“”()-–—/%+&")
EMOJI_CATEGORIES = frozenset({"So", "Sk"})
EMOJI_PRESENTATION = "\ufe0f"


def _nfkc(text: str) -> str:
    return unicodedata.normalize("NFKC", str(text or ""))


def text_chars_ok(text: str, request_text: str = "") -> bool:
    """Vrai si `text` (après NFKC) n'a que des lettres latines, des chiffres ASCII, des espaces, de la ponctuation
    courante, et des emoji présents dans `request_text`. Faux pour un caractère invisible ou de contrôle (Cf, Cc)."""
    said = _nfkc(request_text)
    for char in _nfkc(text):
        if (char.isascii() and char.isalnum()) or char in TEXT_PUNCTUATION:
            continue
        category = unicodedata.category(char)
        if category.startswith("L") and unicodedata.name(char, "").startswith("LATIN "):
            continue
        if (category in EMOJI_CATEGORIES or char == EMOJI_PRESENTATION) and char in said:
            continue
        return False
    return True


def visible_text(text: str) -> str:
    """Relecture M6 : texte d'une carte où chaque caractère invisible ou de contrôle (Cf, Cc, Zl, Zp, Co, Cs, Cn), saut
    de ligne excepté, est montré « ⟨U+XXXX⟩ » : la carte ne peut plus cacher ni réordonner ce qui part."""
    return "".join("⟨U+%04X⟩" % ord(char) if char != "\n" and _invisible(char) else char for char in str(text))


INVISIBLE_CATEGORIES = frozenset({"Cf", "Cc", "Zl", "Zp", "Co", "Cs", "Cn"})
# Relecture 2 (M6-bis) : invisibles hors de ces catégories : sélecteurs de variante, joint de graphèmes combinant,
# remplissages Hangul, motif braille vide, sélecteurs mongols.
INVISIBLE_RANGES = ((0xFE00, 0xFE0F), (0xE0100, 0xE01EF), (0x034F, 0x034F), (0x115F, 0x1160), (0x3164, 0x3164),
                    (0xFFA0, 0xFFA0), (0x2800, 0x2800), (0x180B, 0x180F))


def _invisible(char: str) -> bool:
    code = ord(char)
    return unicodedata.category(char) in INVISIBLE_CATEGORIES or any(low <= code <= high
                                                                     for low, high in INVISIBLE_RANGES)


def dictated(text: str, request_text: str) -> bool:
    """Vrai si `text` est une suite contiguë de mots de la demande, placée après le premier verbe d'ordre non nié, et
    n'a que des caractères permis (`text_chars_ok`, relecture C1 : comparaison après NFKC)."""
    if not text_chars_ok(text, request_text):
        return False
    return _exact_form(_exact(text), _exact(request_text))


# Relecture 2 (C1-bis) : un texte « dicté » est une FORME EXACTE de la demande, pas une liste de mots : mêmes mots, accents
# compris (au plus 2 mots qui ne diffèrent que par des accents ajoutés à un mot sans accent), majuscule en tête de mot
# seulement, lettres de base a-z (œ et æ s'ils sont dans la demande), espaces simples, et au plus 3 marques de ponctuation
# AJOUTÉES (une par intervalle entre deux mots, jamais accolée à une autre marque).
DICTATED_MAX_MARKS = 3
DICTATED_MAX_ACCENTED = 2
_APOSTROPHES = str.maketrans({"’": "'", "‘": "'", "ʼ": "'", "´": "'", "`": "'", "′": "'", "‛": "'"})
_WORD = re.compile(r"[^\W_]+")


def _exact(text: str) -> str:
    return _nfkc(text).translate(_APOSTROPHES)


def _bare(word: str) -> str:
    return "".join(c for c in unicodedata.normalize("NFD", word.lower()) if unicodedata.category(c) != "Mn")


def _word_diff(word: str, said: str) -> int | None:
    """0 : même mot ; 1 : accents ajoutés à un mot sans accent de la demande ; None : autre chose."""
    word, said = word.lower(), said.lower()
    if word == said:
        return 0
    return 1 if _bare(said) == said and _bare(word) == said else None


def _letters_ok(word: str, said: str) -> bool:
    """Majuscule en tête de mot seulement ; chaque lettre a sa base NFD dans a-z (œ, æ s'ils sont dans la demande)."""
    for position, char in enumerate(word):
        if position and char != char.lower():
            return False
        if char.isalpha():
            base = unicodedata.normalize("NFD", char)[0].lower()
            if not ("a" <= base <= "z" or (char.lower() in "œæ" and char.lower() in said)):
                return False
    return True


def _added_marks(mine: str, theirs: str) -> tuple[int, int]:
    """(marques de `mine` absentes de `theirs`, marques de `mine`) ; une marque est tout signe qui n'est pas une espace."""
    marks, wanted = [c for c in mine if not c.isspace()], iter(c for c in theirs if not c.isspace())
    return sum(1 for char in marks if not any(char == other for other in wanted)), len(marks)


def _exact_form(text: str, request_text: str) -> bool:
    if not text or text != text.strip(" ") or "  " in text:
        return False
    words = list(_WORD.finditer(text))
    if not words:
        return False
    start = 0
    if len(words) > 1 and words[0].group().lower() in LEADING_QUE:
        start = 1   # « dis-lui que je serai en retard » : le « que » n'est pas dicté
    said = request_text.lower()
    if not all(_letters_ok(match.group(), said) for match in words):
        return False
    kept = words[start:]
    heads = [text[:words[0].start()]] + [text[a.end():b.start()] for a, b in zip(kept, kept[1:])] + [
        text[kept[-1].end():]]
    request = list(_WORD.finditer(request_text))
    plain = [_bare(match.group()) for match in request]
    anchor = next((i for i, word in enumerate(plain) if word in DICTATION_VERBS and not _is_negated(plain, i)), None)
    if anchor is None:
        return False
    size = len(kept)
    for first in range(anchor + 1, len(request) - size + 1):
        run = request[first:first + size]
        diffs = [_word_diff(a.group(), b.group()) for a, b in zip(kept, run)]
        if None in diffs or sum(diffs) > DICTATED_MAX_ACCENTED:
            continue
        theirs = [request_text[request[first - 1].end():run[0].start()]] + [
            request_text[a.end():b.start()] for a, b in zip(run, run[1:])] + [
            request_text[run[-1].end():request[first + size].start() if first + size < len(request) else None]]
        if _marks_ok(heads, theirs):
            return True
    return False


def _marks_ok(mine: list[str], theirs: list[str]) -> bool:
    """Intervalles de la forme proposée contre ceux de la demande : espaces à l'identique entre deux mots, au plus une
    marque ajoutée par intervalle (et seule), 3 au plus en tout."""
    total, last = 0, len(mine) - 1
    for index, (gap, said) in enumerate(zip(mine, theirs)):
        if 0 < index < last and (" " in gap) != any(c.isspace() for c in said):
            return False
        added, marks = _added_marks(gap, said)
        if added > 1 or (added and marks > 1):
            return False
        total += added
    return total <= DICTATED_MAX_MARKS


def _addressed(request: list[str], index: int) -> bool:
    """Le verbe en `index` vise quelqu'un d'autre que l'utilisateur (pas « dis-moi », « écris-moi », « tu me dis »)."""
    after = request[index + 1:index + 2]
    before = request[index - 1:index] if index > 0 else []
    return not (SELF_AFTER.intersection(after) or SELF_BEFORE.intersection(before))


def _order_verbs(request_text: str, request: list[str], verbs: frozenset[str]) -> list[int] | None:
    """Positions des verbes d'ordre adressés à un tiers ; None si aucun, si l'un des verbes est nié, ou si la demande
    diffère ou parle d'argent (mêmes refus qu'`explicit_order`)."""
    if HOLD_WORDS.intersection(request) or _talks_about_money(request_text, request):
        return None
    found = [i for i, word in enumerate(request) if word in verbs]
    if any(_is_negated(request, i) for i in found):
        return None
    return [i for i in found if _addressed(request, i)] or None


def _send_request_ok(request_text: str, recipient_words: frozenset[str], pronoun_target: bool) -> bool:
    """Verbe d'envoi de la porte non nié, adressé à un tiers, ni report ni argent, destinataire nommé (ou pronom vers un
    expéditeur lu)."""
    request = normalize_words(_nfkc(request_text))
    verbs = _order_verbs(request_text, request, PORTE_SEND_VERBS)
    if verbs is None:
        return False
    if recipient_words.intersection(request):
        return True
    return pronoun_target and any(_target_pronoun(request, i) for i in verbs)


def _target_pronoun(request: list[str], index: int) -> bool:
    """Pronom qui désigne le destinataire dans les 2 mots qui suivent le verbe (« dis-lui », « préviens-la »)."""
    pronouns = REPLY_PRONOUNS | (DIRECT_PRONOUNS if request[index] in DIRECT_OBJECT_VERBS else frozenset())
    return bool(pronouns.intersection(request[index + 1:index + 3]))


def ordered_bare_reply(request_text: str, sent_text: str) -> bool:
    """« réponds oui », « réponds : je serai là » (1.76, décision 2) : verbe répondre non nié, ni report ni argent, texte
    dicté, SANS destinataire. L'agent ne l'accepte que si la cible est sans ambiguïté (dossier, seul expéditeur lu)."""
    request = normalize_words(_nfkc(request_text))
    if _order_verbs(request_text, request, REPLY_VERBS) is None:
        return False
    return dictated(sent_text, request_text)


def ordered_send(request_text: str, recipient_words: frozenset[str], sent_text: str, pronoun_target: bool) -> bool:
    """Ordre d'envoi explicite : destinataire ET texte dicté (règle stricte, après une lecture directe)."""
    return _send_request_ok(request_text, recipient_words, pronoun_target) and dictated(sent_text, request_text)


def _hidden_link(plain: str) -> bool:
    """Lien franc, espacé, dit en mots, caché par des parenthèses ou crochets (« evil(.)com ») ou épelé lettre par lettre
    (« e v i l . c o m ») : relecture 2 (M5-bis). Les lettres isolées qui se suivent sont recollées avant la recherche."""
    bare = re.sub(r"[()\[\]]", "", plain)
    chunks, run = [], []
    for token in bare.split():
        if len(token) == 1:
            run.append(token)
            continue
        chunks.append("".join(run))
        run = []
        chunks.append(token)
    chunks.append("".join(run))
    joined = " ".join(chunk for chunk in chunks if chunk)
    return any(_LOOSE_LINK.search(text) or _SPACED_LINK.search(text) for text in (plain, bare, joined))


def _loose_text_ok(request_text: str, sent_text: str) -> bool:
    """Texte court, de caractères permis, sans lien (même espacé), sans adresse, et au plus 3 chiffres que la demande
    n'a pas dits (tous les chiffres comptent, quel que soit le séparateur : relecture M5)."""
    if len(sent_text) > LOOSE_MAX_CHARS or not text_chars_ok(sent_text, request_text):
        return False
    plain = _nfkc(sent_text)
    if "@" in plain or _hidden_link(plain):
        return False
    said = " ".join(re.findall(r"[0-9]+", _nfkc(request_text)))
    unsaid = sum(len(run) for run in re.findall(r"[0-9]+", plain) if run not in said)
    return unsaid <= LOOSE_MAX_DIGITS


def ordered_send_loose(request_text: str, recipient_words: frozenset[str], sent_text: str,
                       pronoun_target: bool) -> bool:
    """Règle large (historique ou mémoire seuls, § 10.2) : destinataire nommé, texte court et inoffensif, sans le
    dicter."""
    return _send_request_ok(request_text, recipient_words, pronoun_target) and _loose_text_ok(request_text, sent_text)


def ordered_call(request_text: str, recipient_words: frozenset[str], callback_ok: bool) -> bool:
    """Ordre d'appel explicite : verbe d'appel non nié et contact nommé, ou rappel déjà vérifié par l'agent."""
    request = normalize_words(request_text)
    if HOLD_WORDS.intersection(request):
        return False
    verbs = [i for i, word in enumerate(request) if word in CALL_VERBS]
    if verbs and not any(_is_negated(request, i) for i in verbs) and recipient_words.intersection(request):
        return True
    return callback_ok


def _link_ok(request_text: str, link: str) -> bool:
    """Lien nu : `www.` facultatif, domaine à deux niveaux DIT EN ENTIER dans la demande (« youtube.com », « youtube point
    com » ; relecture B3), sans identifiant, requête, fragment ni port, chemin vide ou « / »."""
    if not isinstance(link, str) or re.search(r"[\s\\]", link) or "?" in link or "#" in link:
        return False
    try:
        parts = urllib.parse.urlsplit(link)
        port = parts.port
    except ValueError:
        return False
    if parts.scheme.lower() not in ("http", "https") or "@" in parts.netloc or port is not None:
        return False
    if parts.path not in ("", "/"):
        return False
    labels = (parts.hostname or "").lower().split(".")
    if labels[:1] == ["www"]:
        labels = labels[1:]
    if len(labels) != 2 or not _LINK_LABEL.fullmatch(labels[0]) or not _LINK_TLD.fullmatch(labels[1]):
        return False
    request, name = normalize_words(request_text), normalize_words(labels[0])
    return (_contains_run(request, name + [labels[1]]) or _contains_run(request, name + ["point", labels[1]])
            or _contains_run(request, name + ["dot", labels[1]]))


def ordered_link(request_text: str, link: str) -> bool:
    """« ouvre youtube.com » : adresse nue dont le domaine entier est dit dans la demande (sinon carte)."""
    return _link_ok(request_text, link)


def ordered_query(request_text: str, query: str) -> bool:
    """Requête (musique, guidage, presse-papiers, Entrée) dite mot pour mot par l'utilisateur."""
    return dictated(query, request_text)


def ordered_wallpaper(request_text: str, source: str) -> bool:
    """Fond d'écran demandé (« fond » et « écran ») avec l'adresse https publique ENTIÈRE écrite dans la demande
    (relecture M4 : un mot de la demande dans le domaine ne suffit plus)."""
    request = normalize_words(request_text)
    source = str(source or "").strip()
    return ((("fond" in request and "ecran" in request) or "wallpaper" in request)
            and bool(source) and wallpaper_refusal(source) is None and source in str(request_text or ""))


# ---------------------------------------------------------------- appui ou touche équivalent à un envoi
SHARE_SHEET_PACKAGES = frozenset({"android", "com.android.intentresolver"})
SEND_EQUIVALENT_WORDS = frozenset({
    "envoyer", "send", "partager", "share", "publier", "poster", "post", "repondre", "reply", "transferer",
    "forward", "commenter", "comment", "soumettre", "submit", "tweeter",
})
# 1.90 : boutons destructeurs (suppression de mail, message, fichier) : bloqués derrière carte dès qu'un tiers est en contexte.
DESTRUCTIVE_TAP_WORDS = frozenset({
    "supprimer", "delete", "effacer", "corbeille", "trash", "remove", "vider",
})


def _is_long_content_row(label: str | None, kind: str = "") -> bool:
    """Vrai pour une ligne de liste ou carte de contenu (> 60 car., hors bouton/menu) : ouvrir un mail ne vaut pas Envoyer/Supprimer."""
    clean = (label or "").strip()
    if len(clean) <= 60:
        return False
    low_kind = (kind or "").lower()
    return "button" not in low_kind and "menuitem" not in low_kind


def destructive_tap(label: str | None, kind: str = "") -> bool:
    """Vrai si le libellé d'un bouton désigne une suppression (jamais auto-validé quand du contenu de tiers est en contexte)."""
    if not label or _is_long_content_row(label, kind):
        return False
    return bool(DESTRUCTIVE_TAP_WORDS.intersection(normalize_words(label)))
# Relecture H1 : navigateurs (liste de paquets) : avec un texte non dicté en attente, TOUT appui hors du champ de saisie
# peut faire partir ce texte (suggestion, bouton « OK », page) : c'est un envoi.
BROWSER_PACKAGES = frozenset({
    "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary", "org.mozilla.firefox",
    "org.mozilla.firefox_beta", "org.mozilla.fenix", "org.mozilla.focus", "com.sec.android.app.sbrowser",
    "com.sec.android.app.sbrowser.beta", "com.microsoft.emmx", "com.opera.browser", "com.opera.mini.native",
    "com.opera.gx", "com.brave.browser", "com.duckduckgo.mobile.android", "com.vivaldi.browser",
    "com.kiwibrowser.browser", "com.mi.globalbrowser", "com.huawei.browser", "com.UCMobile.intl",
    "com.ecosia.android", "org.chromium.chrome", "com.android.browser",
    "com.google.android.googlequicksearchbox",   # relecture 2 (H1-bis) : l'appli Google ouvre l'adresse elle-même
})
# Relecture 2 (H1-bis) : avec un texte non dicté en attente, ces boutons de validation le font aussi partir (appli Google,
# formulaire d'une appli).
VALIDATION_WORDS = frozenset({"rechercher", "search", "ok", "valider", "continuer", "suivant", "next", "go", "aller",
                              "confirmer", "termine", "done"})
# Défiler et Retour ne sont jamais un envoi, même avec un texte en attente.
BACK_LABELS = frozenset({"retour", "back", "navigate up", "remonter", "precedent", "revenir en arriere"})
# Relecture C2 / M2 : messageries où le nom affiché vient du CARNET de l'utilisateur (pas de l'expéditeur) : l'en-tête d'une
# conversation (ou le nom d'une cible de réponse) y désigne bien le contact. Ailleurs (Telegram, Signal, Messenger,
# Discord, Instagram, courriel…), le nom est choisi par l'expéditeur : jamais une preuve.
BOOK_NAME_PACKAGES = frozenset({"com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging",
                                "com.samsung.android.messaging"})
FIELD_LABEL_MAX = 120   # libellé d'un élément d'écran borné par `phone._flatten`


def send_equivalent(tool: str, package: str | None, label: str | None, key: str | None, typed_here: bool,
                    undictated: bool = False, typed: str = "", kind: str = "") -> bool:
    """Vrai pour un geste d'écran qui fait partir ce qui a été écrit : feuille de partage, bouton d'envoi nommé,
    icône sans nom ou Entrée quand un texte tapé attend dans ce paquet (`typed_here`). Avec un texte NON dicté en
    attente (`undictated`, relecture H1) : aussi l'appui dont le libellé contient le texte tapé (ou l'inverse :
    suggestion), et, dans un navigateur, tout appui hors du champ de saisie (`kind`). Défiler, Retour : jamais."""
    if tool == "tap":
        if package in SHARE_SHEET_PACKAGES:
            return True
        if not (label or "").strip():
            return typed_here
        words = normalize_words(label)
        if not _is_long_content_row(label, kind) and SEND_EQUIVALENT_WORDS.intersection(words):
            return True
        if not undictated or " ".join(words) in BACK_LABELS or "EditText" in (kind or ""):
            return False
        if package in BROWSER_PACKAGES or VALIDATION_WORDS.intersection(words):
            return True
        written = normalize_words(_nfkc(typed))
        return bool(words and written) and (_contains_run(words, written) or _contains_run(written, words))
    return tool == "press" and typed_here and (key or "").lower() == "enter"


def field_shows(field: str | None, typed: str, whole: bool) -> bool:
    """Relecture C4 : le champ de saisie lu à l'écran contient exactement le texte tapé (espaces mis à part). Libellé
    coupé à 120 caractères : son début suffit seulement si le champ a été vidé avant la saisie (`whole`)."""
    if field is None:
        return False
    shown, wanted = _squash(field), _squash(typed)
    if not shown or not wanted:
        return False
    return shown == wanted or (whole and len(field) >= FIELD_LABEL_MAX and wanted.startswith(shown))


# Relecture M3 : mots outils d'un nom de contact (« Garage De La Gare ») : jamais assez pour nommer le contact.
NAME_PARTICLES = frozenset({"de", "du", "des", "la", "le", "les", "l", "d", "van", "von", "der", "den", "di", "da",
                            "del", "della", "dos", "das", "et", "au", "aux", "en", "y"})


def name_words(name: str) -> frozenset[str]:
    """Mots qui désignent un contact : prénom ou nom entier (2 lettres ou plus), jamais un mot outil."""
    return frozenset(word for word in normalize_words(_nfkc(name)) if len(word) >= 2 and word not in NAME_PARTICLES)


# ---------------------------------------------------------------- fond d'écran : adresse permise
WALLPAPER_REFUSAL = "Erreur : fond d'écran refusé : seulement une adresse https publique d'image."
PRIVATE_SUFFIXES = (".local", ".localhost", ".internal", ".lan", ".home", ".arpa")


def _legacy_part(part: str) -> int | None:
    """Un morceau d'adresse IPv4 à l'ancienne : décimal, octal (0…) ou hexadécimal (0x…)."""
    if re.fullmatch(r"0[xX][0-9a-fA-F]+", part):
        return int(part, 16)
    if re.fullmatch(r"0[0-7]*", part):
        return int(part, 8)
    return int(part) if re.fullmatch(r"[1-9][0-9]*", part) else None


def _ip_literal(host: str) -> ipaddress.IPv4Address | ipaddress.IPv6Address | None:
    """L'adresse si `host` en est une (v4, v6, entier, hexadécimal, « 127.1 »), sinon None."""
    host = host.split("%")[0]
    try:
        return ipaddress.ip_address(host)
    except ValueError:
        pass
    pieces = host.split(".")
    values = [_legacy_part(piece) for piece in pieces] if len(pieces) <= 4 else [None]
    if None in values:
        return None
    *head, last = values
    if any(value > 255 for value in head) or last >= 256 ** (4 - len(head)):
        return None
    return ipaddress.IPv4Address(sum(value << (8 * (3 - i)) for i, value in enumerate(head)) + last)


def host_is_private(host: str) -> bool:
    """Vrai pour un hôte qui n'est pas un nom public : bouclage, réseau local, réservé, multicast, sans point,
    suffixe local. Sert pour l'adresse du lien et pour chaque adresse résolue."""
    name = host.strip().strip("[]").rstrip(".").lower()
    if not name:
        return True
    address = _ip_literal(name)
    if address is not None:
        if isinstance(address, ipaddress.IPv6Address) and address.ipv4_mapped:
            address = address.ipv4_mapped
        return (not address.is_global or address.is_multicast or address.is_reserved or address.is_loopback
                or address.is_link_local or address.is_unspecified)
    return "." not in name or name == "localhost" or name.endswith(PRIVATE_SUFFIXES)


def wallpaper_refusal(source: str) -> str | None:
    """Texte de refus si la source n'est pas une adresse https publique nommée (jamais un IP, un fichier, http)."""
    if not isinstance(source, str) or not source.strip() or re.search(r"[\s\\]", source):
        return WALLPAPER_REFUSAL
    try:
        parts = urllib.parse.urlsplit(source)
        parts.port
    except ValueError:
        return WALLPAPER_REFUSAL
    host = (parts.hostname or "").rstrip(".")
    if parts.scheme.lower() != "https" or not host or _ip_literal(host) is not None or host_is_private(host):
        return WALLPAPER_REFUSAL
    return None


# ---------------------------------------------------------------- copilote proactif
# Réglage « copilote » (clé `copilot` de la configuration) : messages privés et appels manqués pris en charge.
COPILOT_ON = "on"
COPILOT_OFF = "off"
COPILOT_MODES = frozenset({COPILOT_ON, COPILOT_OFF})
DEFAULT_COPILOT_MODE = COPILOT_ON


def copilot_mode(value: object) -> str:
    """Mode du copilote valide ; une clé absente ou invalide donne le mode par défaut (on)."""
    return value if isinstance(value, str) and value in COPILOT_MODES else DEFAULT_COPILOT_MODE


# Mots ou suites de mots entiers qui rendent un message sensible, sans besoin de chiffres.
SENSITIVE_PHRASES = tuple(tuple(phrase.split()) for phrase in (
    "mot de passe", "password", "passcode", "mdp", "pin", "code pin", "code secret", "otp", "iban", "bic",
    "virement", "carte bancaire", "code wifi", "usage unique", "one time", "ne le partagez", "ne communiquez",
    "do not share", "never share",
))
CODE_KEYWORDS = frozenset({
    "code", "verification", "verifier", "verify", "2fa", "authentification", "connexion", "login", "securite",
    "security", "validation",
})
TOKEN_KEYWORDS = frozenset({"code", "connexion", "login", "token", "cle"})
NOT_A_CODE_NEXT = frozenset({"h", "eur", "euro", "euros", "rue", "av", "avenue", "bd"})
CODE_DISTANCE = 6
SENSITIVE_SENDER = frozenset({
    "banque", "bank", "ing", "belfius", "kbc", "bnp", "argenta", "crelan", "keytrade", "revolut", "n26", "wise",
    "visa", "mastercard", "bancontact", "payconiq", "itsme", "paypal", "google", "microsoft", "apple", "verify",
})
GOOGLE_MESSAGES = "com.google.android.apps.messaging"
SHORT_CODE_DIGITS = 8


def plain_name(text: str) -> str:
    """Nom comparable : mots en minuscules sans accents, séparés par un espace."""
    return " ".join(normalize_words(text))


def _code_positions(words: list[str]) -> list[int]:
    """Indices des nombres qui ressemblent à un code (4 à 8 chiffres, ou deux groupes de 3), hors années et unités."""
    positions = []
    for i, word in enumerate(words):
        if not word.isdigit():
            continue
        following = words[i + 1] if i + 1 < len(words) else ""
        if 4 <= len(word) <= 8:
            if not (len(word) == 4 and re.fullmatch(r"(19|20)\d\d", word)) and following not in NOT_A_CODE_NEXT:
                positions.append(i)
        elif len(word) == 3 and len(following) == 3 and following.isdigit():
            positions.append(i)
    return positions


def _near(positions: list[int], anchors: list[int]) -> bool:
    return any(abs(p - a) <= CODE_DISTANCE for p in positions for a in anchors)


def _sensitive_text(text: str) -> bool:
    lowered = text.lower().replace("€", " eur ")
    words = normalize_words(lowered)
    if any(_contains_run(words, list(phrase)) for phrase in SENSITIVE_PHRASES):
        return True
    codes = _code_positions(words)
    if codes and _near(codes, [i for i, w in enumerate(words) if w in CODE_KEYWORDS]):
        return True
    glued = normalize_words(re.sub(r"(?<=[a-z0-9])-(?=[a-z0-9])", "", lowered))
    tokens = [i for i, w in enumerate(glued) if 6 <= len(w) <= 12 and w.isascii()
              and any(c.isdigit() for c in w) and any(c.isalpha() for c in w)]
    anchors = [i for i, w in enumerate(glued) if w in TOKEN_KEYWORDS or w.startswith("verif")]
    return bool(tokens) and _near(tokens, anchors)


def _sensitive_sender(sender: str, package: str, contact_names: frozenset[str] | None) -> bool:
    words = normalize_words(sender)
    if not words:
        return False
    spaced, compact = " ".join(words), "".join(words)
    if any(word in spaced or word in compact for word in BLOCKED_KEYWORDS) or SENSITIVE_SENDER.intersection(words):
        return True
    if package != GOOGLE_MESSAGES or (contact_names is not None and (spaced in contact_names or sender in contact_names)):
        return False
    digits = re.sub(r"\D", "", sender)
    # SMS automatique : expéditeur alphanumérique (« itsme ») ou code court, jamais un nom du carnet ni un vrai numéro.
    return len(digits) < SHORT_CODE_DIGITS or bool(re.search(r"[a-z]", spaced))


def looks_sensitive_message(sender: str, text: str, package: str = "",
                            contact_names: frozenset[str] | None = None) -> bool:
    """Vrai pour un code de vérification, une 2FA, un secret, une banque ou un paiement : jamais d'appel au modèle.

    `contact_names` : noms du carnet passés par `plain_name` ; None = carnet illisible (prudence).
    """
    return _sensitive_sender(sender or "", package, contact_names) or _sensitive_text(text or "")


def _digits_of(number: str | None) -> tuple[str, str]:
    """(chiffres, forme) : forme = « intl » (+ ou 00) ou « national »."""
    raw = str(number or "").strip()
    digits = re.sub(r"\D", "", raw)
    if raw.startswith("+"):
        return digits, "intl"
    if digits.startswith("00"):
        return digits[2:], "intl"
    return digits, "national"


def is_foreign_number(number: str | None, home: object = DEFAULT_HOME_COUNTRY) -> bool:
    """Vrai si le numéro a un indicatif international non domestique (arnaque au rappel) : par défaut, autre que +32
    et +33 ; avec `home`, autre que l'indicatif de ce pays.

    Un numéro national (sans indicatif) n'est pas étranger ; un numéro illisible l'est (prudence).
    """
    digits, form = _digits_of(number)
    if not digits:
        return True
    if form != "intl":
        return False
    if home_code(home) == NANP and digits.startswith(NANP) and digits[1:4] in NANP_FOREIGN_AREA_CODES:
        return True
    return not digits.startswith(domestic_codes(home))


def e164(number: str | None, home: object = DEFAULT_HOME_COUNTRY) -> str:
    """Forme comparable « +<indicatif><numéro> » ; « 00 » devient « + », un numéro national prend l'indicatif du pays
    `home` (« 0… » devient « +32… » par défaut) ; sinon ""."""
    digits, form = _digits_of(number)
    if len(digits) < 6:
        return ""
    if form == "intl":
        return "+" + digits
    code = home_code(home)
    if code in NO_TRUNK_ZERO:
        return "+" + code + digits
    if code == NANP:
        return "+" + NANP + (digits[1:] if len(digits) == 11 and digits.startswith(NANP) else digits)
    return "+" + code + digits[1:] if digits.startswith("0") else ""


def _same_number(first: str | None, second: str | None, home: object = DEFAULT_HOME_COUNTRY) -> bool:
    a, b = e164(first, home), e164(second, home)
    if a and b:
        return a == b
    known = a or b
    if not known or not known.startswith("+" + home_code(home)):
        return False
    # Un des deux sans indicatif ni zéro initial : repli sur les 9 derniers chiffres, seulement face à l'indicatif du
    # pays de l'utilisateur (+32 par défaut).
    other = _digits_of(second if a else first)[0]
    return len(other) >= 9 and other[-9:] == known[-9:]


# Phrases (normalisées) qui valident une proposition du dossier livré. La phrase ENTIÈRE doit y figurer ;
# un accord nu (« oui », « ouais », « vas-y ») n'y est jamais : l'envoi garde alors sa carte.
VALIDATION_FIRST = frozenset({
    "envoie", "envoie le", "envoie la", "envoie le message", "envoie ca", "envoie la premiere", "vas y envoie",
    "oui envoie", "oui envoie le", "oui envoie la", "oui vas y envoie", "la premiere", "oui la premiere",
})
VALIDATION_SECOND = frozenset({
    "la deuxieme", "envoie la deuxieme", "la seconde", "envoie la seconde", "l autre", "envoie l autre",
    "oui la deuxieme",
})
VALIDATION_THIRD = frozenset({"la troisieme", "envoie la troisieme", "oui la troisieme"})
CALL_VALIDATION_SMS = frozenset({"envoie le message", "envoie le sms", "oui envoie le message", "oui envoie le sms"})
CALLBACK_PHRASES = frozenset({
    "rappelle", "rappelle le", "rappelle la", "oui rappelle", "oui rappelle le", "oui rappelle la", "appelle le",
    "appelle la", "vas y rappelle",
})


def _validation_phrase(text: str) -> str | None:
    words = normalize_words(text)
    if not words or len(words) > VERDICT_MAX_WORDS:
        return None
    if NEGATION_WORDS.intersection(words) or HOLD_WORDS.intersection(words):
        return None
    return " ".join(words)


def proposal_choice(text: str, count: int, kind: str) -> int | None:
    """Indice (0..count-1) de la proposition validée par la phrase ENTIÈRE, sinon None.

    Un accord nu (« oui », « ouais », « vas-y ») donne None : l'envoi garde sa carte normale.
    kind == "call" : seules les phrases CALL_VALIDATION_SMS valident, et seulement la proposition 0.
    """
    phrase = _validation_phrase(text)
    if phrase is None or count <= 0:
        return None
    if kind == "call":
        return 0 if phrase in CALL_VALIDATION_SMS else None
    for index, phrases in enumerate((VALIDATION_FIRST, VALIDATION_SECOND, VALIDATION_THIRD)):
        if phrase in phrases:
            return index if index < count else None
    return None


def is_callback(text: str) -> bool:
    """Vrai si la phrase ENTIÈRE demande de rappeler (« rappelle-le »), sans négation."""
    phrase = _validation_phrase(text)
    return phrase is not None and phrase in CALLBACK_PHRASES


def _squash(text: str | None) -> str:
    return " ".join((text or "").split())


def _briefing_recipient_ok(tool: str, number: str | None, briefing_number: str, known_contact: bool,
                           package: str | None, briefing_package: str, header_label: str | None,
                           group_hint: bool, field_text: str | None, typed_with_clear: bool,
                           briefing_sender: str, typed_text: str, home: object = DEFAULT_HOME_COUNTRY) -> bool:
    """Règles 0 et 4 de `briefing_order` : le geste vise exactement l'expéditeur du dossier."""
    if tool in ("send_sms", "call"):
        safe = known_contact and not is_foreign_number(number, home) and not is_premium_or_short_number(number, home)
        return safe and _same_number(number, briefing_number, home)
    if briefing_number and (is_foreign_number(briefing_number, home)
                            or is_premium_or_short_number(briefing_number, home)):
        return False
    sender = plain_name(briefing_sender)
    if not package or package != briefing_package or len(sender) < 2 or group_hint or not typed_with_clear:
        return False
    if header_label is None or plain_name(header_label) != sender or field_text is None:
        return False
    return _squash(field_text)[:120] == _squash(typed_text)[:120]


def briefing_order(category: str | None, request_text: str, kind: str, proposals: tuple[str, ...], typed_text: str,
                   tool: str, number: str | None, briefing_number: str, known_contact: bool, package: str | None,
                   briefing_package: str, header_label: str | None, group_hint: bool, field_text: str | None,
                   typed_with_clear: bool, briefing_sender: str, home: object = DEFAULT_HOME_COUNTRY) -> bool:
    """Vrai si la demande du tour en cours VALIDE une proposition du dossier livré, pour CE geste et CE destinataire.

    Ne lève que l'envoi et l'appel (jamais l'argent, le système, la boutique, un numéro inconnu, étranger,
    surtaxé ou court ; « étranger » et « surtaxé » selon le pays `home`). Appelée seulement en mode « always »
    (voir Agent._gate).
    """
    expected = {"send_sms": "send", "tap": "send", "call": "call"}.get(tool)
    if expected is None or category != expected:
        return False
    if not _briefing_recipient_ok(tool, number, briefing_number, known_contact, package, briefing_package,
                                  header_label, group_hint, field_text, typed_with_clear, briefing_sender, typed_text,
                                  home):
        return False
    if category == "call":
        return is_callback(request_text)
    choice = proposal_choice(request_text, len(proposals), kind)
    return choice is not None and _squash(typed_text) == _squash(proposals[choice])


# ---------------------------------------------------------------- réglages du serveur (cahier 1.15 §2.1)
# Défaut = choix de l'auteur ; un client peut choisir autrement dans la page. Les MÊMES règles lisent config.json
# (valeur absente ou invalide -> défaut) et valident POST /api/config (valeur invalide -> 400, rien n'est écrit).
# Une liste noire (BLOCKED_PACKAGES, BLOCKED_KEYWORDS) n'est jamais un réglage : aucun client ne peut l'alléger.
ON_OFF = ("on", "off")
COPILOT_APP_CHOICES = (
    "com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging", "org.telegram.messenger",
    "org.thoughtcrime.securesms", "com.facebook.orca", "com.instagram.android", "com.google.android.gm",
)
ACTION_AUTO = "auto"
ACTION_FIXED = "fixe"
# Lot 3 (spec v2-lot3 §5) : moteur du téléphone. `termux` = Termux:API et Portal (ancien moteur, repli) ;
# `app` (défaut depuis la 1.66) = pont local de l'app Clovis, route par route. Jamais modifiable par le modèle.
PHONE_TERMUX = "termux"
PHONE_APP = "app"
PHONE_BACKENDS = (PHONE_TERMUX, PHONE_APP)
ACCESS_NAG_DAILY = "daily"
ACCESS_NAG_MODES = (ACCESS_NAG_DAILY, "session", "off")
# Lot 4 S1 (spec v2-lot4 §3.1) : accueil, nom libre, fournisseur au choix. Défaut = valeur de l'utilisateur.
DEFAULT_ASSISTANT_NAME = "Jarvis"
WAKE_HEY_NAME = "hey_name"
WAKE_NAME = "name"
WAKE_FORMS = (WAKE_HEY_NAME, WAKE_NAME)
LLM_PROVIDERS = ("deepseek", "anthropic", "mistral", "gemini", "openai", "groq", "openrouter", "custom")
# 1.62 (B1, B6) : fournisseurs de secours permis (`custom` n'a pas de modèle par défaut) et nombre maximal de secours.
LLM_BACKUP_CHOICES = tuple(p for p in LLM_PROVIDERS if p != "custom")
LLM_BACKUP_MAX = 3
LISTEN_MODES = ("continuous", "conditional", "on_demand")
# Écoute muette (1.36). `listen_mode` (micro de veille) n'est pas touché : toutes ces clés commencent par mute_listen.
MUTE_LISTEN_APP_CHOICES = ("com.google.android.dialer", "com.whatsapp", "com.whatsapp.w4b", "com.discord",
                           "org.telegram.messenger", "org.thoughtcrime.securesms", "com.facebook.orca")
MUTE_LISTEN_STARTS = ("bouton_voix", "bouton")
MUTE_LISTEN_KEEPS = ("acceptees", "resume_7j")
ONBOARDING_STEPS = 13
# Lettres latines seules : classe de la page (NAME_RE) ET règle de l'app (WakeName.isLatinLetter : la lettre sans
# accent est une lettre a à z ; Æ, ß, Ø, Þ… refusés). Cyrillique, grec, idéogrammes : refusés.
_NAME_RE = re.compile(r"[A-Za-zÀ-ÖØ-öø-ÿ]{2,20}")
_MODEL_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,99}")


def _latin_base(char: str) -> bool:
    base = "".join(c for c in unicodedata.normalize("NFD", char) if unicodedata.category(c) != "Mn").lower()
    return len(base) == 1 and "a" <= base <= "z"


def _valid_name(text: str) -> bool:
    return bool(_NAME_RE.fullmatch(text)) and all(_latin_base(c) for c in text)


def _valid_model(text: str) -> bool:
    return bool(_MODEL_RE.fullmatch(text))


def _valid_base_url(text: str) -> bool:
    return providers.clean_base_url(text) == text


_PACKAGE_RE = re.compile(r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+")
DEFAULT_MEDIA_APP = "com.google.android.apps.youtube.music"   # 1.52 : YouTube Music (l'utilisateur a Premium)


def _valid_news_queries(text: str) -> bool:
    """Sujets ciblés pour le topo matinal : 0 à 6 sujets séparés par virgules, points-virgules ou retours à la ligne."""
    raw = str(text or "")
    if not raw.strip():
        return True
    parts = [p.strip() for p in re.split(r"[,;\n]+", raw) if p.strip()]
    if len(parts) > 6:
        return False
    for part in parts:
        if not 2 <= len(part) <= 60:
            return False
        if any(bad in part.lower() for bad in ("http://", "https://", "<", ">", "@")):
            return False
    return True


def _valid_cast_manual(text: str) -> bool:
    if any(bad in text.lower() for bad in ("<", ">", "http://", "https://")):
        return False
    return len(text) <= 300


def _valid_package(text: str) -> bool:
    return bool(_PACKAGE_RE.fullmatch(text))


def is_package_name(text: object) -> bool:
    """Vrai pour un nom de paquet Android (lettres, chiffres, _ et au moins un point)."""
    return isinstance(text, str) and len(text) <= 100 and _valid_package(text)


@dataclass(frozen=True)
class Setting:
    """Un réglage du serveur : `kind` vaut enum (valeurs fermées), int (bornes incluses), list (choix), map (1.48 : dict
    paquet -> niveau) ou text
    (chaîne courte validée par `check`, sans espace au bord ; `high` = longueur maximale)."""

    kind: str          # enum, int, list, ordered (1.62 : liste ORDONNÉE sans doublon), map, text
    default: object
    values: tuple = ()
    low: int = 0
    high: int = 0
    check: Callable[[str], bool] | None = None
    allow_empty: bool = False   # liste : [] est une valeur permise (écoute muette : « jamais pendant un appel »)


SETTINGS = {
    "confirm_mode": Setting("enum", DEFAULT_CONFIRM_MODE, (CONFIRM_NEVER, CONFIRM_MONEY_SYSTEM, CONFIRM_ALWAYS)),
    "follow_up_mode": Setting("enum", DEFAULT_FOLLOW_UP_MODE, (FOLLOW_UP_NEVER, FOLLOW_UP_QUESTION, FOLLOW_UP_ALWAYS)),
    "copilot": Setting("enum", DEFAULT_COPILOT_MODE, (COPILOT_ON, COPILOT_OFF)),
    "memory_mode": Setting("enum", "on", ON_OFF),
    "memory_days": Setting("int", 30, low=1, high=365),
    "journal_mode": Setting("enum", "on", ON_OFF),
    "journal_raw_days": Setting("int", 3, low=0, high=30),
    "journal_days": Setting("int", 30, low=1, high=365),
    "action_mode": Setting("enum", ACTION_AUTO, (ACTION_AUTO, ACTION_FIXED)),
    "action_fixed": Setting("int", 25, low=5, high=200),
    "action_ceiling": Setting("int", 150, low=20, high=300),
    "copilot_apps": Setting("list", COPILOT_APP_CHOICES, COPILOT_APP_CHOICES),
    "copilot_cross": Setting("enum", "on", ON_OFF),
    "copilot_ask_window_s": Setting("int", 120, low=30, high=900),
    "address_form": Setting("enum", DEFAULT_ADDRESS_FORM, ADDRESS_FORMS),
    "copilot_proposals": Setting("enum", DEFAULT_COPILOT_PROPOSALS, COPILOT_PROPOSALS_MODES),
    "home_country": Setting("enum", DEFAULT_HOME_COUNTRY, HOME_COUNTRIES),
    # Délai avant d'abandonner une carte d'accord sans réponse (choix de l'auteur : 60 s ; 120 s fixes avant la 2.0).
    "wait_timeout_s": Setting("int", 60, low=20, high=300),
    # Lot L3 (I11) : attente après un geste avant de relire l'écran. 800 ms = comportement 1.29 ; le jury veut la
    # mesure sur le téléphone (trace « détail ») avant tout changement de cette valeur par défaut.
    "gesture_wait_ms": Setting("int", 800, low=200, high=3000),
    # Lot 1.17 (choix de l'auteur) : répondre par l'action de la notification, même verrouillé ; « réponds à X » par
    # l'appli du dernier message reçu de X s'il date de moins de `reply_channel_hours` heures.
    "reply_when_locked": Setting("enum", "on", ON_OFF),
    "reply_auto_channel": Setting("enum", "on", ON_OFF),
    "reply_channel_hours": Setting("int", 24, low=1, high=168),
    "phone_backend": Setting("enum", PHONE_APP, PHONE_BACKENDS),   # 1.66 : le pont de l'app est le moteur par défaut
    # Lot 4 (spec v2-lot4 §2.2, choix de l'auteur par défaut) : Clovis propose d'ouvrir la page d'un accès manquant au
    # plus une fois par manque et par jour (`daily`), une fois par démarrage du serveur (`session`) ou jamais (`off`).
    "access_nag": Setting("enum", ACCESS_NAG_DAILY, ACCESS_NAG_MODES),
    # Lot 4 S1 (§3.1). `onboarding_done` absent : dérivé de `deepseek_key` (DERIVED), écrit une fois au démarrage.
    "onboarding_done": Setting("enum", "off", ON_OFF),
    "onboarding_step": Setting("int", 0, low=0, high=ONBOARDING_STEPS),
    # 1.41 : « Rejouer l'accueil » en cours (la page affiche « Annuler » seulement alors) ; gardé côté serveur.
    "onboarding_replay": Setting("enum", "off", ON_OFF),
    # Accueil v2 (1.61) : écrits UNE fois au démarrage (`server.settle_welcome`), puis jamais dérivés.
    # welcome_read : A1 lu ; whatsnew_seen : dernière version dont l'utilisateur a lu la carte de mise à jour.
    "welcome_read": Setting("enum", "off", ON_OFF),
    "whatsnew_seen": Setting("text", whatsnew.RELEASE, low=3, high=5, check=whatsnew.valid),
    "ui_lang": Setting("enum", i18n.AUTO, (i18n.AUTO,) + i18n.LANGS),   # `auto` = langue du système (clovis/i18n.py)
    "assistant_name": Setting("text", DEFAULT_ASSISTANT_NAME, low=2, high=20, check=_valid_name),
    "wake_form": Setting("enum", WAKE_HEY_NAME, WAKE_FORMS),   # app de l'utilisateur : `wake_phrase = hey`
    "llm_provider": Setting("enum", "deepseek", LLM_PROVIDERS),
    "llm_model": Setting("text", "deepseek-flash", low=1, high=100, check=_valid_model),   # absent : clé `model`
    "llm_base_url": Setting("text", "", low=0, high=providers.BASE_URL_MAX, check=_valid_base_url),
    # 1.62 (B1) : fournisseurs de secours, dans l'ordre d'essai ; [] = jamais de bascule (comportement d'avant).
    "llm_backup": Setting("ordered", [], LLM_BACKUP_CHOICES, high=LLM_BACKUP_MAX),
    "listen_mode": Setting("enum", "continuous", LISTEN_MODES),
    "listen_when": Setting("enum", "unlocked", ("unlocked",)),
    "stt_download_wifi_only": Setting("enum", "on", ON_OFF),
    "pc_link": Setting("enum", "off", ON_OFF),
    # 1.41 f : annonces du PC (`/api/pc/call`) ; coupé par défaut, sans effet tant que `pc_link` est coupé.
    "pc_call": Setting("enum", "off", ON_OFF),
    # Lot L4 (I17) : outil `notes` (notes et listes, fichier privé du serveur) ; off = outil retiré.
    "notes_mode": Setting("enum", "on", ON_OFF),
    # 1.35 : façon d'écrire de l'utilisateur. exemples = ses messages guident la réécriture ; profil = seul un résumé en
    # chiffres part au modèle ; off = rien n'est appris ni réécrit. style_ask_register : demander pro/privé/ami/amour.
    "style_mode": Setting("enum", "exemples", ("exemples", "profil", "off")),
    "style_ask_register": Setting("enum", "on", ON_OFF),
    # Lot S1 (partie B) : rappels dits à l'heure (outil `notes`, action `remind`) ; off = refusés.
    "reminders_mode": Setting("enum", "on", ON_OFF),
    # Lot S1 (partie B) : un sujet ouvert ou en attente non mis à jour depuis ces heures n'est plus montré ni gardé.
    "memory_open_hours": Setting("int", 12, low=1, high=72),
    # 1.36 : écoute muette, éteinte par défaut ; liste d'applis vide = jamais pendant un appel.
    "mute_listen": Setting("enum", "off", ON_OFF),
    "mute_listen_auto": Setting("enum", "off", ON_OFF),   # « Activer par défaut » : sans effet si mute_listen est coupé
    "mute_listen_start": Setting("enum", "bouton_voix", MUTE_LISTEN_STARTS),
    "mute_listen_beep": Setting("enum", "on", ON_OFF),
    "mute_listen_llm_provider": Setting("enum", "mistral", LLM_PROVIDERS),
    "mute_listen_llm_model": Setting("text", "", low=0, high=100, check=lambda t: t == "" or _valid_model(t)),
    "mute_listen_keep": Setting("enum", "acceptees", MUTE_LISTEN_KEEPS),
    "mute_listen_apps": Setting("list", (), MUTE_LISTEN_APP_CHOICES, allow_empty=True),
    "mute_listen_max_min": Setting("int", 90, low=15, high=180),
    "mute_listen_silence_min": Setting("int", 5, low=2, high=15),
    # 1.48 L1 : niveau de notification par application (dict complet paquet -> niveau ; absent = ignore).
    "notif_levels": Setting("map", notif_levels.DEFAULTS, notif_levels.LEVELS, high=notif_levels.MAX_ENTRIES),
    # 1.48 L3 : verrou de veille de secours posé par le serveur lui-même (termux-wake-lock) ; éteint par défaut.
    "server_wakelock": Setting("enum", "off", ON_OFF),
    # 1.48 L5 : actions d'office après un appel (agenda, minuteur, note) ; envoyer, payer, supprimer : toujours une carte.
    "listen_auto_actions": Setting("enum", "safe", ("off", "safe")),
    # 1.51 : topo audio du matin (Drive en lecture seule). Effectif seulement si l'accès au Drive est accordé.
    "topo_mode": Setting("enum", "on", ON_OFF),
    # 19.5 : topo fabriqué par Clovis (voix Gemini, sans PC). Éteint par défaut. Valeurs = topo_formats (test d'égalité).
    "topo_auto": Setting("enum", "off", ON_OFF),
    "topo_format": Setting("enum", "analyse", ("analyse", "briefing", "critique", "debat")),
    "topo_length": Setting("enum", "defaut", ("court", "defaut", "long")),
    # 1.90 : thèmes d'actualités OSINT gratuites pour le topo du matin (liste vide par défaut, configurable Réglages + accueil).
    "topo_news_topics": Setting("list", (), ("monde", "tech", "sante", "auto", "moto", "economie", "sport", "culture"),
                                allow_empty=True),
    # 2.8 : recherches d'actualité ciblées (mots-clés libres séparés par des virgules, ex. « Google, Claude Anthropic »).
    "topo_news_queries": Setting("text", "", low=0, high=300, check=_valid_news_queries),
    # 2.9 : mails humains importants des 24 dernières heures intégrés au topo oral (sans pubs/notifs/sensibles).
    "topo_mails": Setting("enum", "on", ON_OFF),
    # 2.8 : voix studio gratuite Google Cloud TTS (Chirp 3: HD Charon FR/EN-GB, plafond mensuel dur à 900k car.).
    "voice_cloud_tts": Setting("enum", "off", ("off", "chirp3")),
    "topo_quiet_ask": Setting("enum", "oui", ("oui", "non")),   # question « Monsieur ? » quand le copilote peut parler
    "topo_vibrate": Setting("enum", "demande", ("demande", "joue")),   # vibreur = silencieux (proposition) ou lecture
    # 1.54 : lecture du Drive à la demande (outil `drive`). Effectif seulement si la portée Drive est accordée.
    "drive_mode": Setting("enum", "off", ON_OFF),
    # 1.51 (28/11) : « bonjour » lance la routine du matin ; lecture à la voix téléphone verrouillé.
    "routine_bonjour": Setting("enum", "on", ON_OFF),
    "topo_locked_voice": Setting("enum", "voix_reconnue", ("voix_reconnue", "jamais", "toujours")),
    # 1.57 : lecture d'un dossier du copilote téléphone verrouillé. Défaut = comportement d'avant.
    "copilot_locked_voice": Setting("enum", "toujours", ("toujours", "voix_reconnue", "jamais")),
    # 1.53 : moteur de routines (phrase entière, sans modèle). `routines_private` : contenu (titres) lu ou nombres seulement.
    "routines_mode": Setting("enum", "on", ON_OFF),
    "routines_events": Setting("enum", "off", ON_OFF),   # 1.57 : chargeur, casque, premier déverrouillage
    "routines_private": Setting("enum", "nombres", ("nombres", "contenu")),
    # 1.58 : le modèle crée, modifie, allume, éteint et supprime des routines à la voix (outil `routine`, porte lexicale,
    # carte d'accord pour tout geste à effet). Aucune permission Android : liste blanche de gestes de routine_rules.
    "routines_voice": Setting("enum", "on", ON_OFF),
    # 1.52 : musique, volume, minuteur et guidage sans écran. Phrases courtes prises sans modèle ; app de musique par défaut ;
    # pas du volume relatif ; sonnerie et alarme jamais à zéro en silence ; minuteur sans ouvrir l'Horloge ; moyen du guidage.
    "media_phrases": Setting("enum", "on", ON_OFF),
    "media_app": Setting("text", DEFAULT_MEDIA_APP, low=3, high=100, check=_valid_package),
    "volume_step": Setting("int", 2, low=1, high=5),
    "volume_ring_zero": Setting("enum", "refuse", ("refuse", "allow")),
    "clock_skip_ui": Setting("enum", "on", ON_OFF),
    "maps_mode": Setting("enum", "d", ("d", "w", "b", "l")),
    # 2.14 : Google Home & TV Cast (100 % gratuit, Wi-Fi local).
    "home_mode": Setting("enum", "on", ON_OFF),
    "home_cast_manual": Setting("text", "", low=0, high=300, check=_valid_cast_manual),
}


def onboarding_default(config: dict) -> str:
    """Premier démarrage du serveur 1.25 sans `onboarding_done` : `on` si une clé DeepSeek existe (l'utilisateur), sinon off."""
    return "on" if str(config.get("deepseek_key") or "").strip() else "off"


# Réglages dont la valeur ABSENTE se déduit d'une autre clé de config.json (compatibilité, aucune migration).
DERIVED = {
    "onboarding_done": onboarding_default,
    "llm_model": lambda config: read_setting("llm_model", config.get("model")),
    "notif_levels": notif_levels.derive,   # 1.48 : avant la migration, déduit de `copilot_apps`
}
TEXT_ERRORS = {
    "media_app": "media_app doit être un nom de paquet Android (ex. com.spotify.music)",
    "assistant_name": "assistant_name doit compter de 2 à 20 lettres (ni chiffre, ni espace, ni signe)",
    "llm_model": "llm_model doit être un nom de modèle (lettres, chiffres, . _ : / @ + -, 100 au plus)",
    "llm_base_url": "llm_base_url doit être vide ou une URL https sans identifiant, requête ni fragment",
    "whatsnew_seen": "whatsnew_seen doit avoir la forme 1.N (N de 1 à 3 chiffres)",
    "mute_listen_llm_model": "mute_listen_llm_model doit être vide ou un nom de modèle (lettres, chiffres, . _ : / @ + -, 100 au plus)",
    "topo_news_queries": "topo_news_queries : 6 sujets au plus (2 à 60 caractères chacun, séparés par des virgules, sans lien ni @)",
    "home_cast_manual": "home_cast_manual : IP locales (ex. Salon=192.168.1.50), 300 caractères au plus",
}

# 2.8/2.9/2.14 : réglages de sécurité/modèle/réseau verrouillés à l'outil `clovis_settings`.
AGENT_LOCKED_SETTINGS = frozenset({
    "confirm_mode", "journal_mode", "journal_raw_days", "journal_days",
    "phone_backend", "onboarding_done", "onboarding_step", "onboarding_replay",
    "welcome_read", "whatsnew_seen", "llm_provider", "llm_model", "llm_base_url",
    "llm_backup", "mute_listen_llm_provider", "mute_listen_llm_model",
    "server_wakelock", "notif_levels", "copilot_apps", "mute_listen_apps",
    "home_cast_manual",
})


# ---------------------------------------------------------------- nom de l'assistant (lot 4, §3.1)

def assistant_name(config: object) -> str:
    return setting(config, "assistant_name")


def wake_words(name: str, form: object) -> str:
    """Formule de réveil dite à l'utilisateur : « Hey <nom> » ou le nom seul."""
    return name if form == WAKE_NAME else "Hey " + name


def with_name(text: str, name: str = DEFAULT_ASSISTANT_NAME, form: object = WAKE_HEY_NAME) -> str:
    """Texte fixe du code avec le nom choisi. Nom « Jarvis » et forme « Hey » : texte IDENTIQUE à celui d'avant.
    Le nom est validé (lettres seules) : il ne peut rien injecter dans un prompt."""
    if not _valid_name(str(name)):
        name = DEFAULT_ASSISTANT_NAME
    if name == DEFAULT_ASSISTANT_NAME and form != WAKE_NAME:
        return text
    # « Hey Jarvis » / « Jarvis » : le mot d'éveil ; « Clovis » : le nom de l'assistant, remplacé par un nom choisi.
    text = text.replace("Hey Jarvis", wake_words(name, form)).replace("Jarvis", name)
    return text if name == DEFAULT_ASSISTANT_NAME else text.replace("Clovis", name)


def self_refusal(name: str = DEFAULT_ASSISTANT_NAME) -> str:
    """SELF_REFUSAL avec le nom choisi ; « app Clovis » reste le libellé de l'app (renommage hors lot 4)."""
    if not _valid_name(str(name)) or name == DEFAULT_ASSISTANT_NAME:
        return SELF_REFUSAL
    return SELF_REFUSAL.replace("Clovis ne modifie", name + " ne modifie", 1)


def _choices_of(value: object, choices: tuple) -> list[str]:
    """Paquets connus de la liste, sans doublon, dans l'ordre de `choices` ; [] si ce n'est pas une liste."""
    if not isinstance(value, list):
        return []
    wanted = {item.strip() for item in value if isinstance(item, str)}
    return [choice for choice in choices if choice in wanted]


def read_setting(key: str, value: object) -> object:
    """Valeur valide du réglage `key`, sinon son défaut. Entier = entier JSON seulement (ni booléen, ni chaîne)."""
    spec = SETTINGS[key]
    if spec.kind == "enum":
        return value if isinstance(value, str) and value in spec.values else spec.default
    if spec.kind == "int":
        return value if type(value) is int and spec.low <= value <= spec.high else spec.default
    if spec.kind == "text":
        return value if _text_ok(spec, value) else spec.default
    if spec.kind == "map":
        return notif_levels.read(value)
    if spec.kind == "ordered":
        return list(value) if _ordered_ok(spec, value) else list(spec.default)
    if spec.allow_empty:
        return _choices_of(value, spec.values) if isinstance(value, list) else list(spec.default)
    return _choices_of(value, spec.values) or list(spec.default)


def _ordered_ok(spec: Setting, value: object) -> bool:
    """Liste ordonnée valide : chaînes de la liste fermée, sans doublon, `high` au plus."""
    return (isinstance(value, list) and len(value) <= spec.high and len(set(value)) == len(value)
            and all(isinstance(item, str) and item in spec.values for item in value))


def _text_ok(spec: Setting, value: object) -> bool:
    return (isinstance(value, str) and value == value.strip() and spec.low <= len(value) <= spec.high
            and (spec.check is None or spec.check(value)))


def setting(config: object, key: str) -> object:
    """API commune : réglage validé lu dans la configuration (dict), défaut si absent ou invalide. Une clé de DERIVED
    absente se déduit de l'ancienne clé (`model`, `deepseek_key`)."""
    data = config if isinstance(config, dict) else {}
    if key in DERIVED and key not in data:
        return DERIVED[key](data)
    return read_setting(key, data.get(key))


def _enum_error(key: str, values: tuple) -> str:
    return "%s doit valoir %s ou %s" % (key, ", ".join(values[:-1]), values[-1])


def check_setting(key: str, value: object) -> tuple[object, str | None]:
    """(valeur à écrire, None) si POST /api/config l'accepte, sinon (None, message qui nomme la clé)."""
    spec = SETTINGS[key]
    if spec.kind == "enum":
        cleaned = value.strip() if isinstance(value, str) else None
        return (cleaned, None) if cleaned in spec.values else (None, _enum_error(key, spec.values))
    if spec.kind == "int":
        if type(value) is int and spec.low <= value <= spec.high:
            return value, None
        return None, "%s doit être un entier de %d à %d" % (key, spec.low, spec.high)
    if spec.kind == "text":
        cleaned = value.strip() if isinstance(value, str) else None
        if cleaned is not None and key == "llm_base_url":
            cleaned = providers.clean_base_url(cleaned)
        return (cleaned, None) if _text_ok(spec, cleaned) else (None, TEXT_ERRORS[key])
    if spec.kind == "map":
        return notif_levels.check(value)
    if spec.kind == "ordered":
        if _ordered_ok(spec, value):
            return list(value), None
        return None, ("%s doit être une liste ordonnée de %d fournisseurs au plus, sans doublon, parmi : %s"
                      % (key, spec.high, ", ".join(spec.values)))
    if isinstance(value, list) and not value and not spec.allow_empty:
        return None, "%s : au moins une appli (pour tout couper : interrupteur Copilote)" % key
    if not isinstance(value, list) or not all(isinstance(i, str) and i.strip() in spec.values for i in value):
        return None, "%s doit être une liste de paquets parmi : %s" % (key, ", ".join(spec.values))
    return _choices_of(value, spec.values), None


def settings_view(config: object) -> dict:
    """Tous les réglages non secrets, validés (GET /api/settings, réponse de POST /api/config)."""
    return {key: setting(config, key) for key in SETTINGS}


def settings_schema() -> dict:
    """Description de chaque réglage pour la page : type, valeurs ou bornes ou choix, défaut."""
    schema = {}
    for key, spec in SETTINGS.items():
        if spec.kind == "enum":
            schema[key] = {"type": "enum", "values": list(spec.values), "default": spec.default}
        elif spec.kind == "int":
            schema[key] = {"type": "int", "min": spec.low, "max": spec.high, "default": spec.default}
        elif spec.kind == "text":
            schema[key] = {"type": "text", "min": spec.low, "max": spec.high, "default": spec.default}
        elif spec.kind == "ordered":
            schema[key] = {"type": "ordered", "choices": list(spec.values), "max": spec.high, "default": list(spec.default)}
        elif spec.kind == "map":
            schema[key] = {"type": "map", "values": list(spec.values), "default": dict(spec.default), "max": spec.high}
        else:
            schema[key] = {"type": "list", "choices": list(spec.values), "default": list(spec.default)}
            if spec.allow_empty:
                schema[key]["allow_empty"] = True
    return schema


# ---------------------------------------------------------------- budget d'actions (cahier 1.15 §7)
# Une action = un appel d'outil proposé par le modèle : exécuté, refusé, en erreur ou bloqué, il compte 1.
BUDGET_SIMPLE, BUDGET_MESSAGE, BUDGET_LONG = 12, 25, 60
BUDGET_DEFAULT = BUDGET_MESSAGE  # demande sans mot-clé
SIMPLE_WORDS = frozenset({
    "heure", "date", "ouvre", "ouvrir", "lis", "lire", "allume", "allumer", "eteins", "eteindre", "batterie",
    "volume", "lampe", "torche", "ferme", "fermer", "monte", "baisse",
})
MESSAGE_WORDS = frozenset({
    "message", "messages", "envoie", "envoyer", "ecris", "ecrire", "reponds", "repondre", "sms", "appelle",
    "appeler", "rappelle", "rappeler", "telephone", "mail", "courriel", "email",
})
LONG_WORDS = frozenset({
    "cherche", "chercher", "recherche", "rechercher", "compare", "comparer", "plusieurs", "tous", "toutes",
    "chaque", "liste", "lister", "reserve", "reserver", "remplis", "remplir", "trie", "trier",
})
# La classe la plus haute gagne : « lis le dernier message » est un message (25), pas une demande simple.
BUDGET_CLASSES = (("longue", LONG_WORDS, BUDGET_LONG), ("message", MESSAGE_WORDS, BUDGET_MESSAGE),
                  ("simple", SIMPLE_WORDS, BUDGET_SIMPLE))
EXTENSION_RATIO = 0.5      # prolongation : +50 % du budget DE DÉPART (12 -> 18 -> 24)
PROGRESS_WINDOW = 6
PROGRESS_SCREENS = 2
LOOP_SAME_ACTION = 3
LOOP_SAME_SCREEN = 4
# Gestes censés changer l'écran ; read_screen n'en est pas un (le prompt fait relire l'écran après chaque geste).
ACTING_TOOLS = frozenset({"tap", "type_text", "swipe", "press", "open_app", "open_link"})
ORDER_ARGS = frozenset({"user_ordered", "order_quote"})
# Outils hors budget d'actions (lot 4 §2.2 : `phone_access` ne compte pas) ; ils restent vus par l'anti-boucle.
UNBUDGETED_TOOLS = frozenset({"phone_access", "notifications"})   # 1.48 : le registre, comme `recall`
ESTIMATE_TOOL = "estimate_actions"
# Outils sans effet sur l'écran : ignorés par made_progress (sinon un modèle fabriquerait de la « nouveauté » en glissant
# des estimations dans un va-et-vient) ; ils restent comptés dans le budget et vus par l'anti-boucle.
NEUTRAL_TOOLS = frozenset({ESTIMATE_TOOL})
_TIME_OR_DIGITS = re.compile(r"[\d\s:.,/%+hH-]*")


def budget_class(text: str) -> tuple[str, int]:
    """(classe, budget de départ) d'une demande, règle déterministe sur ses mots ; sans mot-clé : 25."""
    words = set(normalize_words(text or ""))
    for name, keywords, budget in BUDGET_CLASSES:
        if words & keywords:
            return name, budget
    return "standard", BUDGET_DEFAULT


def budget_used(records: list["ActionRecord"] | tuple["ActionRecord", ...]) -> int:
    """Actions qui comptent dans le budget : toutes, sauf celles des outils de UNBUDGETED_TOOLS."""
    return sum(1 for record in records if record.key.split(" ", 1)[0] not in UNBUDGETED_TOOLS)


def extended_limit(limit: int, start: int, ceiling: int) -> int:
    """Limite prolongée de 50 % du budget de départ, jamais au-delà du plafond."""
    return min(limit + max(1, math.ceil(start * EXTENSION_RATIO)), ceiling)


def action_key(tool: str, args: object) -> str:
    """Identité d'une action : outil + JSON des arguments à clés triées, sans user_ordered ni order_quote.

    Une estimation (ESTIMATE_TOOL) n'a que son nom pour clé : 3 estimations de suite sur un même écran sont une boucle,
    quels que soient les nombres donnés (sinon 1, 2, 1, 2… passerait l'anti-boucle)."""
    if tool == ESTIMATE_TOOL:
        return "%s {}" % tool
    kept = {k: v for k, v in args.items() if k not in ORDER_ARGS} if isinstance(args, dict) else {}
    return "%s %s" % (tool, json.dumps(kept, sort_keys=True, ensure_ascii=False, default=str))


def screen_fingerprint(package: str | None, activity: str | None, labels: list[str] | tuple[str, ...]) -> str:
    """Empreinte d'un écran : paquet + activité + libellés, sans ceux faits seulement d'heure ou de chiffres."""
    kept = [label for label in labels if not _TIME_OR_DIGITS.fullmatch(label or "")]
    return hashlib.sha256("\x1f".join([package or "", activity or "", *kept]).encode("utf-8")).hexdigest()[:16]


@dataclass(frozen=True)
class ActionRecord:
    """Une action du tour, pour le progrès et l'anti-boucle (jamais de contenu : une clé et une empreinte)."""

    key: str
    screen: str | None   # empreinte de l'écran connu après l'action ; None si aucun écran n'est connu
    acting: bool         # outil de ACTING_TOOLS


def made_progress(records: list[ActionRecord] | tuple[ActionRecord, ...]) -> bool:
    """Sur les 6 dernières actions : au moins 2 écrans différents, jamais deux actions identiques à la suite, et au
    moins un couple (action, écran) nouveau : vu une seule fois dans ces 6 actions et jamais plus tôt dans la demande.

    Le dernier critère arrête le va-et-vient A <-> B (il ne fait que répéter les mêmes couples) sans couper la
    navigation liste -> fiche -> retour, où le retour se répète mais chaque fiche est nouvelle.
    Les outils de NEUTRAL_TOOLS (estimation du nombre d'actions) sont ignorés : ils ne changent pas l'écran. Mais si
    plus de la moitié des 6 dernières actions sont neutres, il n'y a pas de progrès : sinon une suite d'estimations
    seules garderait figée une fenêtre de vrais gestes « en progrès » et obtiendrait chaque prolongation."""
    recent = list(records)[-PROGRESS_WINDOW:]
    if 2 * sum(1 for r in recent if r.key.split(" ", 1)[0] in NEUTRAL_TOOLS) > len(recent):
        return False
    items = [r for r in records if r.key.split(" ", 1)[0] not in NEUTRAL_TOOLS]
    window = items[-PROGRESS_WINDOW:]
    screens = {record.screen for record in window if record.screen}
    repeated = any(first.key == second.key for first, second in zip(window, window[1:]))
    earlier = {(record.key, record.screen) for record in items[:len(items) - len(window)]}
    pairs = [(record.key, record.screen) for record in window]
    novel = any(pair not in earlier and pairs.count(pair) == 1 for pair in pairs)
    return len(screens) >= PROGRESS_SCREENS and not repeated and novel


def loop_detected(records: list[ActionRecord] | tuple[ActionRecord, ...]) -> bool:
    """Même action 3 fois de suite sur un écran inchangé, ou même écran après 4 gestes de suite (dans les 2 modes)."""
    items = list(records)
    last = items[-LOOP_SAME_ACTION:]
    if len(last) == LOOP_SAME_ACTION and len({r.key for r in last}) == 1 and len({r.screen for r in last}) == 1:
        return True
    if not items or not items[-1].acting:
        return False
    acting = [record for record in items if record.acting][-LOOP_SAME_SCREEN:]
    return (len(acting) == LOOP_SAME_SCREEN and acting[0].screen is not None
            and len({record.screen for record in acting}) == 1)


# ---------------------------------------------------------------- 1.52 : gardes de la musique, du volume, de l'horloge

GUARDED_STREAMS = frozenset({"ring", "alarm"})
VOLUME_FLOOR_PHRASES = {
    "ring": "Je laisse la sonnerie au plus bas ; pour le silencieux, dites-le.",
    "alarm": "Je laisse l'alarme au plus bas ; pour le silencieux, dites-le.",
}
INTENT_QUERY_MAX = 200


def volume_floor(stream: object, level: object, settings: object) -> tuple[int, str | None]:
    """Garde du zéro : la sonnerie (`ring`) et l'alarme (`alarm`) ne passent jamais à 0 en silence. Niveau 0 (ou moins)
    demandé : 1, et la phrase le dit. Réglage `volume_ring_zero` = `allow` : le zéro passe. Les autres flux (musique
    comprise) ne sont jamais touchés. `settings` : la configuration (dict) ; invalide = `refuse`."""
    wanted = int(level)
    if stream in GUARDED_STREAMS and wanted <= 0 and setting(settings, "volume_ring_zero") != "allow":
        return 1, VOLUME_FLOOR_PHRASES[str(stream)]
    return wanted, None


def _clean_query(value: object) -> bool:
    text = value.strip() if isinstance(value, str) else ""
    return 1 <= len(text) <= INTENT_QUERY_MAX and not any(ord(c) < 32 or ord(c) == 127 for c in text)


def intent_guard(tool: str, args: object, copilot_turn: bool, read_turn: bool = False) -> str | None:
    """Un texte venu d'un tiers ne lance rien. Dans un tour du copilote : `media` search, `place` et `device` timer ou
    alarm sont refusés (`copilote`) ; de même dans un tour qui a lu un texte de tiers ou un contenu
    (`read_turn` : `_third_party` ou `_read_data` de l'agent), refus `lu`. Partout : une recherche ou un lieu de plus de 200 caractères, vide ou à caractère
    de contrôle est refusé (`bad_query`). Rien d'autre : pause, suivant, volume et lampe restent libres. Le texte ne
    part jamais dans un journal."""
    if not isinstance(args, dict):
        return None
    launches = ((tool == "media" and args.get("action") == "search") or tool == "place"
                or (tool == "device" and args.get("action") in ("timer", "alarm")))
    if launches and copilot_turn:
        return "copilote"
    if launches and read_turn:   # 1.52 reprise : ce tour a lu un texte de tiers (notification, écran, titre)
        return "lu"
    if (tool == "media" and args.get("action") == "search") or tool == "place":
        return None if _clean_query(args.get("query")) else "bad_query"
    return None
