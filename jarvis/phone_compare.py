"""Comparaison Termux:API / pont de l'app Jarvis, lecture par lecture (lot 3, L3 ; spec notes internes §8).

Pour contacts, journal d'appels, SMS et notifications : appelle les deux moteurs et ne rend QUE des nombres, des jeux
de clés, des noms de types et des égalités oui/non (nombre, clés, types, empreintes, ordre). Jamais un nom, un numéro,
un texte, une valeur ni une empreinte ; une erreur n'est rendue que par sa classe (et le code du pont).

Sur le téléphone : python -m jarvis.phone_compare [--json]
Code de sortie : 0 si les deux moteurs ont répondu aux quatre lectures, 1 sinon.
"""
import hashlib
import json
import sys
from typing import Callable

from . import phone, phone_bridge

READS = ("contacts", "call_log", "sms_list", "notifications")
CALL_LOG_LIMIT = 30     # même limite des deux côtés
SMS_LIMIT = 50
FLAGS = ("same_count", "same_keys", "same_types", "same_fingerprint", "same_order")

Engine = dict[str, Callable[[], object]]


def type_name(value: object) -> str:
    """Nom de type stable ; bool avant int."""
    if value is None:
        return "null"
    if isinstance(value, bool):
        return "bool"
    return type(value).__name__


def _fingerprint(item: dict) -> str:
    return hashlib.sha256(json.dumps(item, sort_keys=True, ensure_ascii=False, default=str).encode("utf-8")).hexdigest()


def _error_label(error: BaseException) -> str:
    code = getattr(error, "code", "")
    name = type(error).__name__
    return "%s:%s" % (name, code) if isinstance(code, str) and code else name


def _side(read: Callable[[], object]) -> tuple[dict, list[str] | None]:
    """(résumé sans contenu, empreintes triées par élément ; None si la lecture a échoué)."""
    try:
        result = read()
    except Exception as error:      # noqa: BLE001 - jamais le message : il peut porter un nom ou un numéro
        return {"ok": False, "error": _error_label(error)}, None
    items = [item for item in result if isinstance(item, dict)] if isinstance(result, list) else []
    types: dict[str, set] = {}
    for item in items:
        for key, value in item.items():
            types.setdefault(str(key), set()).add(type_name(value))
    summary = {"ok": True, "count": len(items), "keys": sorted(types),
               "types": {key: sorted(names) for key, names in sorted(types.items())}}
    return summary, [_fingerprint(item) for item in items]


def compare_read(name: str, termux: Callable[[], object], bridge: Callable[[], object]) -> dict:
    left, left_prints = _side(termux)
    right, right_prints = _side(bridge)
    entry: dict = {"read": name, "termux": left, "bridge": right}
    if left_prints is None or right_prints is None:
        entry.update({flag: False for flag in FLAGS})
        return entry
    entry["same_count"] = left["count"] == right["count"]
    entry["same_keys"] = left["keys"] == right["keys"]
    entry["same_types"] = left["types"] == right["types"]
    entry["same_fingerprint"] = sorted(left_prints) == sorted(right_prints)
    entry["same_order"] = left_prints == right_prints
    return entry


def compare_all(termux: Engine, bridge: Engine) -> dict:
    return {"reads": [compare_read(name, termux[name], bridge[name]) for name in READS]}


# ---------------------------------------------------------------- moteurs réels

def termux_engine() -> Engine:
    return {
        "contacts": phone._termux_contacts,
        "call_log": lambda: phone._termux_call_log(CALL_LOG_LIMIT),
        "sms_list": lambda: phone._termux_sms_list(SMS_LIMIT),
        "notifications": phone._termux_notifications,
    }


def bridge_engine() -> Engine:
    """Lectures par le pont, quel que soit `phone_backend`. Hello neuf une fois ; route absente ou pont muet = erreur."""
    state: dict = {}

    def hello():
        if "value" not in state:
            state["value"] = phone_bridge.hello(fresh=True)
        return state["value"]

    def reader(name: str, *args: object) -> Callable[[], object]:
        def read() -> object:
            answer = hello()
            if answer is None:
                raise phone_bridge.BridgeUnreachable(phone_bridge.DOWN_MESSAGE)
            if phone_bridge.ROUTES[name].path not in answer.routes:
                raise phone.PhoneError("route absente")
            return phone_bridge.invoke(name, *args)
        return read

    return {
        "contacts": reader("contacts"),
        "call_log": reader("call_log", CALL_LOG_LIMIT),
        "sms_list": reader("sms_list", SMS_LIMIT),
        "notifications": reader("notifications"),
    }


# ---------------------------------------------------------------- affichage

def _yes(flag: bool) -> str:
    return "oui" if flag else "non"


def _side_line(label: str, side: dict) -> str:
    if not side["ok"]:
        return "  %-7s erreur %s" % (label, side["error"])
    return "  %-7s %d élément(s), clés : %s" % (label, side["count"], ", ".join(side["keys"]) or "aucune")


def render(report: dict) -> str:
    lines = []
    for entry in report["reads"]:
        lines.append(entry["read"])
        lines.append(_side_line("termux", entry["termux"]))
        lines.append(_side_line("pont", entry["bridge"]))
        lines.append("  même nombre : %s ; mêmes clés : %s ; mêmes types : %s ; mêmes empreintes : %s ; même ordre : %s"
                     % tuple(_yes(entry[flag]) for flag in FLAGS))
        if entry["termux"]["ok"] and entry["bridge"]["ok"] and not entry["same_types"]:
            for key, names in entry["termux"]["types"].items():
                other = entry["bridge"]["types"].get(key)
                if other != names:
                    lines.append("  type différent pour %s : termux %s, pont %s"
                                 % (key, "/".join(names), "/".join(other) if other else "absent"))
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    args = sys.argv[1:] if argv is None else argv
    report = compare_all(termux_engine(), bridge_engine())
    print(json.dumps(report, ensure_ascii=False, indent=2) if "--json" in args else render(report))
    return 0 if all(entry["termux"]["ok"] and entry["bridge"]["ok"] for entry in report["reads"]) else 1


if __name__ == "__main__":
    sys.exit(main())
