"""19.5 : fuseau du téléphone (`persist.sys.timezone`) et ville qu'on en tire pour la météo. Bibliothèque standard seule."""
from __future__ import annotations

import re
import subprocess
from typing import Callable

COMMAND = ("/system/bin/getprop", "persist.sys.timezone")   # chemin absolu, sans interpréteur : propriété publique d'Android
TIMEOUT_S = 3
ZONE_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z][A-Za-z0-9_+-]*){0,2}$")
ZONE_MAX = 64
REFUSED = frozenset({"UTC", "GMT", "UCT", "ZULU", "UNIVERSAL"})


def zone(run: Callable = subprocess.run) -> str:
    """Le fuseau du téléphone. Tout échec rend "" (PC, commande absente, délai, valeur étrange)."""
    try:
        done = run(COMMAND, capture_output=True, timeout=TIMEOUT_S, check=True)
        value = done.stdout[:256].decode("ascii").strip()
    except Exception:  # noqa: BLE001 (aucune erreur ne sort : pas de fuseau = pas de ville)
        return ""
    return value if len(value) <= ZONE_MAX and ZONE_RE.fullmatch(value) else ""


def city_of(value: object) -> str:
    """« Europe/Brussels » donne « Brussels » (dernier segment, `_` en espace). Etc/, UTC, GMT et le reste : ""."""
    if not isinstance(value, str) or len(value) > ZONE_MAX or not ZONE_RE.fullmatch(value):
        return ""
    parts = value.split("/")
    if parts[0] == "Etc" or value.upper() in REFUSED or parts[-1].upper() in REFUSED:
        return ""
    return parts[-1].replace("_", " ").strip()
