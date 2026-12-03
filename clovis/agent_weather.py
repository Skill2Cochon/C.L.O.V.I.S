"""1.86 : l'outil `weather` du modèle (météo en lecture seule, Open-Meteo).

Offert à chaque tour, sans réglage. Réutilise `topo_weather` (géocodage puis prévisions, deux hôtes exacts en HTTPS, délai
court, taille bornée, aucune redirection, aucune clé) : seul le nom de la ville part. Une ville passée par le modèle doit
figurer dans la demande de l'utilisateur (un texte de tiers lu pendant le tour ne choisit pas ce qui part) ; sans ville,
celle du fuseau du téléphone (`topo_zone`, comme le topo). La réponse cite la ville DEMANDÉE, jamais le nom rendu par le
service : rien d'un tiers n'entre dans le prompt. Journal : le nombre de jours et « nommee » / « defaut », jamais la ville.
Données Open-Meteo sous licence CC-BY 4.0 (attribution gardée dans la réponse et dans `topo_weather`).
"""
from __future__ import annotations

from typing import TYPE_CHECKING, Callable

from . import policy, topo_weather, topo_zone

if TYPE_CHECKING:  # pragma: no cover
    from .agent import Agent

TOOL_NAME = "weather"
DAYS_MAX = topo_weather.DAYS
DAY_NAMES = ("aujourd'hui", "demain", "après-demain")

TOOL = {
    "type": "function",
    "function": {
        "name": TOOL_NAME,
        "description": ("Météo (lecture seule) : températures, ciel et pluie, `days` jours (1 à 3, défaut 1) à partir "
                        "d'aujourd'hui. `city` : seulement la ville que l'utilisateur a nommée, telle qu'il l'a dite ; "
                        "sans ville, celle du téléphone."),
        "parameters": {"type": "object", "properties": {
            "city": {"type": "string"}, "days": {"type": "integer"},
        }, "required": []},
    },
}

NO_CITY = "Pas de ville connue pour la météo. Demande à l'utilisateur pour quelle ville."
BAD_CITY = "Erreur : nom de ville illisible. Demande à l'utilisateur de redire la ville."
NOT_SAID = "Erreur : donne la ville exactement comme l'utilisateur l'a dite dans sa demande."
BAD_DAYS = "Erreur : days de 1 à 3."
UNAVAILABLE = "Erreur : météo indisponible pour %s (ville inconnue ou réseau). Dis-le en une phrase."


def offered(agent: "Agent") -> bool:
    return True   # aucune clé, aucun compte, aucun réglage : offert à chaque tour


def tools(agent: "Agent") -> list[dict]:
    return [TOOL]


def _days(value: object) -> int | None:
    """Nombre de jours valide (1 par défaut), ou None."""
    if value is None:
        return 1
    return value if type(value) is int and 1 <= value <= DAYS_MAX else None


def _named(value: object) -> bool:
    return isinstance(value, str) and bool(value.strip())


def public_args(args: object) -> dict:
    """Montré à la page et écrit au journal : jamais le nom de la ville."""
    if not isinstance(args, dict):
        return {"days": 1, "ville": "defaut"}
    days = _days(args.get("days"))
    return {"days": days if days is not None else "invalide", "ville": "nommee" if _named(args.get("city")) else "defaut"}


def _city(agent: "Agent", raw: object, zone: Callable[[], str] | None) -> tuple[str, str]:
    """(ville, refus) : exactement l'un des deux est vide."""
    if _named(raw):
        city = topo_weather.valid_city(raw)
        if not city:
            return "", BAD_CITY
        request = " %s " % policy.plain_name(getattr(agent, "_request_text", "") or "")
        return (city, "") if " %s " % policy.plain_name(city) in request else ("", NOT_SAID)
    city = topo_weather.valid_city(topo_zone.city_of((zone or topo_zone.zone)()))
    return (city, "") if city else ("", NO_CITY)


def _line(index: int, day: topo_weather.WeatherDay) -> str:
    rain = "" if day.pluie_pct is None else ", pluie %d %%" % day.pluie_pct
    return "- %s (%s) : %d à %d °C, %s%s" % (DAY_NAMES[index], day.jour, day.tmin, day.tmax, day.resume, rain)


def run(agent: "Agent", args: object, transport: topo_weather.Transport | None = None,
        zone: Callable[[], str] | None = None) -> str:
    """Prévisions courtes en texte. `transport` et `zone` : injectés par les tests (aucune requête)."""
    args = args if isinstance(args, dict) else {}
    days = _days(args.get("days"))
    if days is None:
        return BAD_DAYS
    city, refused = _city(agent, args.get("city"), zone)
    if refused:
        return refused
    try:
        found = topo_weather.forecast(city, transport)
    except Exception:  # noqa: BLE001 (jamais d'exception vers la boucle : une phrase)
        found = None
    if not found:
        return UNAVAILABLE % city
    return "\n".join(["Météo à %s (Open-Meteo) :" % city, *(_line(i, day) for i, day in enumerate(found[:days]))])
