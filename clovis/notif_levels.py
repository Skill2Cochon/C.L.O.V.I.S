"""1.48 L1 : niveaux de notification par application (`notif_levels`). Module pur, sans dépendance au reste du serveur.

Niveaux : `ignore` (jamais envoyée par l'app), `silent` (rangée sans parole), `inform` (annoncée), `important`
(annoncée, attend un accusé). Règle de lecture : `level(config, paquet)` = niveau du paquet, `ignore` s'il est absent.
Jamais de nom, de titre ni de texte ici : des paquets et des niveaux seulement.
"""
from __future__ import annotations

import re

IGNORE, SILENT, INFORM, IMPORTANT = "ignore", "silent", "inform", "important"
LEVELS = (IGNORE, SILENT, INFORM, IMPORTANT)
MAX_ENTRIES = 500
MAX_PACKAGE_CHARS = 200
PACKAGE_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$")
DIALER = "com.google.android.dialer"
# Les 8 premiers sont les messageries (dossier du copilote) ; Gmail est la 8e, puis le téléphone (1.69 : Outlook n'est
# plus un défaut ; l'utilisateur le coche lui-même).
MESSAGING = ("com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging", "org.telegram.messenger",
             "org.thoughtcrime.securesms", "com.facebook.orca", "com.instagram.android", "com.google.android.gm")
OTHER_DEFAULTS = (DIALER,)
# 1.69 : applis professionnelles décochées d'office par une migration unique (marqueur `notif_levels_pro`).
PRO_PACKAGES = ("com.microsoft.office.outlook", "com.microsoft.teams")
PRO_MARKER = "notif_levels_pro"
DEFAULT_PACKAGES = (*MESSAGING, *OTHER_DEFAULTS)
DEFAULTS = {package: INFORM for package in DEFAULT_PACKAGES}


def valid_package(value: object) -> bool:
    return isinstance(value, str) and len(value) <= MAX_PACKAGE_CHARS and bool(PACKAGE_RE.fullmatch(value))


def default_levels() -> dict[str, str]:
    return dict(DEFAULTS)


def check(value: object) -> tuple[dict[str, str] | None, str | None]:
    """(dict propre, None) ou (None, « notif_levels : … ») : dict complet, paquets au motif, niveaux connus, 500 au plus."""
    if not isinstance(value, dict):
        return None, "notif_levels : un dictionnaire paquet -> niveau est attendu"
    if len(value) > MAX_ENTRIES:
        return None, "notif_levels : %d paquets au plus" % MAX_ENTRIES
    clean: dict[str, str] = {}
    for package, level in value.items():
        if not valid_package(package):
            return None, "notif_levels : nom de paquet invalide"
        if not isinstance(level, str) or level not in LEVELS:
            return None, "notif_levels : niveau inconnu (%s)" % ", ".join(LEVELS)
        clean[package] = level
    return clean, None


def read(value: object) -> dict[str, str]:
    """Valeur lisible dans la configuration : le dict propre, sinon les défauts (jamais d'exception)."""
    clean, error = check(value)
    return clean if error is None and clean is not None else default_levels()


def derive(config: object) -> dict[str, str]:
    """Niveaux d'une configuration SANS `notif_levels` (avant la migration, ou tests) : les défauts, puis chaque
    messagerie absente d'un `copilot_apps` valide passe à `ignore` (même calcul que la migration)."""
    data = config if isinstance(config, dict) else {}
    listed = data.get("copilot_apps")
    if isinstance(listed, list) and listed and all(isinstance(name, str) for name in listed):
        return from_copilot_apps(listed, default_levels())
    return default_levels()


def levels_of(config: object) -> dict[str, str]:
    data = config if isinstance(config, dict) else {}
    return read(data["notif_levels"]) if "notif_levels" in data else derive(data)


def level(config: object, package: str) -> str:
    return levels_of(config).get(package, IGNORE)


def active_apps(config: object) -> dict[str, str]:
    """Paquets de niveau différent de `ignore` (ce que l'app lit : 500 au plus)."""
    return {p: l for p, l in levels_of(config).items() if l != IGNORE}


def from_copilot_apps(listed: object, current: dict[str, str] | None = None) -> dict[str, str]:
    """Ancienne liste `copilot_apps` -> niveaux : messageries listées = `inform` (sauf si déjà plus haut), messageries
    non listées = `ignore` ; les autres paquets de `current` sont gardés tels quels."""
    base = dict(current) if current is not None else default_levels()
    wanted = {name.strip() for name in listed if isinstance(name, str)} if isinstance(listed, list) else set()
    for package in MESSAGING:
        if package in wanted:
            base[package] = base[package] if base.get(package, IGNORE) != IGNORE else INFORM
        else:
            base[package] = IGNORE
    return base


def migrate(config: dict) -> tuple[dict | None, int, int]:
    """Migration unique au démarrage : `notif_levels` absent -> `derive` (défauts, puis `copilot_apps`). Rend
    (nouvelle configuration | None si rien à faire, paquets, ignorés)."""
    if "notif_levels" in config:
        return None, 0, 0
    levels = derive(config)
    ignored = sum(1 for value in levels.values() if value == IGNORE)
    return {**config, "notif_levels": levels}, len(levels), ignored


def handled(config: object, package: object) -> bool:
    """1.69 : Clovis gère cette appli (case cochée) = son niveau n'est pas `ignore`. Paquet absent ou illisible = non."""
    return isinstance(package, str) and level(config, package) != IGNORE


def keep_handled(config: object, items: list[dict]) -> tuple[list[dict], int]:
    """1.69 : (notifications des applis gérées, dans l'ordre ; nombre écartées). Clé `packageName` ; les entrées
    d'origine ne sont pas modifiées. Un seul calcul des niveaux pour toute la liste."""
    levels = levels_of(config)
    kept = [item for item in items if isinstance(item, dict) and isinstance(item.get("packageName"), str)
            and levels.get(item["packageName"], IGNORE) != IGNORE]
    return kept, len(items) - len(kept)


def migrate_pro(config: dict) -> dict | None:
    """1.69, migration unique : marqueur absent -> Outlook et Teams quittent `notif_levels` (= décochés) et le marqueur
    passe à 1 ; marqueur présent -> None (l'utilisateur peut recocher Outlook, ce choix n'est plus touché). La configuration reçue
    n'est pas modifiée."""
    if PRO_MARKER in config:
        return None
    levels = {package: value for package, value in levels_of(config).items() if package not in PRO_PACKAGES}
    return {**config, "notif_levels": levels, PRO_MARKER: 1}
