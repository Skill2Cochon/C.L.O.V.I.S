"""2.0 : profil Google OpenID Connect (openid, userinfo.email, userinfo.profile). Bibliothèque standard seule.

Portées NON SENSIBLES (aucun audit CASA). Permet d'afficher le compte relié dans Réglages > Connexions et de savoir qui
est l'utilisateur (« moi »). Aucune donnée personnelle n'est écrite dans un journal.
"""
from __future__ import annotations

import logging

from .google_auth import GoogleAuth, GoogleError, api_json

log = logging.getLogger("clovis.google")

USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo"
NAME_MAX = 80
EMAIL_MAX = 120


def _clean(value: object, limit: int) -> str:
    if not isinstance(value, str):
        return ""
    return " ".join(value.split())[:limit]


def get_profile(auth: GoogleAuth) -> dict[str, str]:
    """Lit le profil OpenID Connect de l'utilisateur relié : `{"name", "given_name", "email"}` (bornés)."""
    try:
        _, payload = api_json(auth, "GET", USERINFO_URL)
    except GoogleError as error:
        log.warning("google profil : refus (%s)", error.code)
        raise
    if not isinstance(payload, dict):
        return {"name": "", "given_name": "", "email": ""}
    return {
        "name": _clean(payload.get("name"), NAME_MAX),
        "given_name": _clean(payload.get("given_name"), NAME_MAX),
        "email": _clean(payload.get("email"), EMAIL_MAX).lower(),
    }
