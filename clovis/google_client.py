"""1.49 : identifiant client OAuth Google intégré à Clovis (connexion « en un bouton »).

Un OAuth Google exige un client enregistré une fois dans une console Google Cloud. Ce client est de type « Desktop app »
(application installée qui ouvre le navigateur du téléphone et reçoit la redirection sur `http://127.0.0.1:<port>`,
avec PKCE S256 : voir `google_auth`). Une fois créé, ses deux valeurs se posent ici et tous les utilisateurs n'ont plus
qu'un bouton à toucher.

Pourquoi ces valeurs ne sont pas confidentielles : Google le dit lui-même pour les applications installées. Le « secret »
d'un client Desktop est embarqué dans l'application et « n'est évidemment pas traité comme un secret » ; un client Desktop
est un client public, et c'est PKCE (un vérificateur aléatoire neuf à chaque connexion) qui protège l'échange du code.
Sources et détail : notes internes.

Règles gardées quand même : `GET /api/google/status` ne rend qu'un booléen (`builtin`) ; aucun journal n'écrit les
valeurs. L'identifiant (public) part bien vers la page dans `auth_url`, l'adresse de consentement de Google : c'est
inévitable pour un OAuth. Le secret ne sort jamais, et `~/.clovis/google.json` ne le garde pas (relu ici à chaque
rafraîchissement : un secret changé dans ce fichier atteint un compte déjà relié).
Un identifiant collé par l'utilisateur (« Utiliser mon propre accès ») passe toujours avant l'intégré.

Depuis la 1.50 le client intégré est de type Android (voir plus bas) ; la description « Desktop » ci-dessus vaut pour un
client collé par l'utilisateur.
"""
from __future__ import annotations

import logging

from .google_auth import CLIENT_ID_RE, CLIENT_SECRET_RE

log = logging.getLogger("clovis.google")

# À remplir une seule fois, par le créateur du client (mode d'emploi : notes internes).
#
# 1.50 : le client « Application de bureau » était refusé à l'échange sans client_secret. Le client intégré est désormais
# de type ANDROID : aucun secret, retour par un schéma d'URI personnalisé (`com.googleusercontent.apps.<id>:/oauth2redirect`)
# reçu par l'app (OAuthRedirectActivity) et transmis au serveur par POST /api/google/callback. Aucun écouteur loopback.
CLIENT_ID = ""       # forme : « <chiffres>-<lettres et chiffres>.apps.googleusercontent.com »
CLIENT_SECRET = ""   # un client Android n'a pas de secret ; jamais envoyé en mode « scheme »
VERIFIED_ONLY = False   # 2.0 : activé au build avec CLOVIS_GOOGLE_CLIENT_ID (portées VERIFIED_SERVICES, zéro audit CASA)
REDIRECT_MODE = "scheme"   # mode de retour du client intégré : "scheme" (URI personnalisée) ; un client collé reste en "loopback"
SCHEME_PREFIX = "com.googleusercontent.apps."
SCHEME_PATH = ":/oauth2redirect"
ID_SUFFIX = ".apps.googleusercontent.com"


def redirect_uri(client_id: str) -> str:
    """URI de retour du client intégré en mode « scheme » : identifiant inversé de Google + `:/oauth2redirect`."""
    return SCHEME_PREFIX + client_id.removesuffix(ID_SUFFIX) + SCHEME_PATH


def valid(client_id: object, client_secret: object) -> bool:
    """Mêmes règles que pour un identifiant collé (contrat L6)."""
    return (isinstance(client_id, str) and bool(CLIENT_ID_RE.fullmatch(client_id))
            and isinstance(client_secret, str) and bool(CLIENT_SECRET_RE.fullmatch(client_secret)))


def builtin_client() -> tuple[str, str] | None:
    """(identifiant, secret) du client intégré, ou None s'il est absent ou mal formé. Lu à chaque appel."""
    client_id, client_secret = CLIENT_ID, CLIENT_SECRET
    if client_id == "":
        return None
    if not valid(client_id, client_secret):
        log.warning("google : client intégré invalide, ignoré")
        return None
    return client_id, client_secret
