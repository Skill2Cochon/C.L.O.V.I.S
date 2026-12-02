"""1.52 : sonde des points « À MESURER » du contrat (§ 14), sur le téléphone, par Termux (`run-as com.termux`).

    python -m clovis.media_probe <cas> [argument]

Cas : `state` (session média), `pause` / `play` / `next` / `previous` (geste), `levels` (volumes), `ring0` (sonnerie à zéro :
la garde doit la laisser à 1), `search <texte>`, `timer <secondes>`, `alarm <heure> <minute>`, `maps <lieu>`.
Ne rend QUE des nombres, des codes, des classes et des états fixes : jamais un titre, un artiste, une recherche, un lieu ni
une étiquette. Le texte donné en argument part au pont, il n'est jamais réécrit. Code de sortie : 0 si le pont a répondu,
1 sur une erreur du pont (classe et code seulement), 2 si le cas est inconnu.
"""
import sys

from . import phone, policy

USAGE = "cas : state, pause, play, next, previous, levels, ring0, search <texte>, timer <s>, alarm <h> <m>, maps <lieu>"


def _error(error: BaseException) -> str:
    code = getattr(error, "code", "")
    return "erreur %s%s" % (type(error).__name__, " code " + code if isinstance(code, str) and code else "")


def _state() -> str:
    state = phone.media_state()
    return "média : active %s, état %s, position %d s, durée %d s" % (
        "oui" if state.get("active") is True else "non", state.get("state") if state.get("state") in (
            "playing", "paused", "stopped", "none") else "autre", int(state.get("position_s") or 0),
        int(state.get("duration_s") or 0))


def _levels() -> str:
    levels = phone.volume_levels()
    return "volumes : " + ", ".join("%s %d sur %d" % (name, levels[name]["level"], levels[name]["max"])
                                    for name in ("music", "ring", "alarm") if isinstance(levels.get(name), dict))


def _ring0() -> str:
    level, phrase = policy.volume_floor("ring", 0, {})
    phone.set_volume("ring", level)
    return "sonnerie demandée à 0, écrite à %d, garde %s" % (level, "oui" if phrase else "non")


def run(args: list[str]) -> str:
    case, rest = (args[0] if args else ""), args[1:]
    if case == "state":
        return _state()
    if case in ("pause", "play", "next", "previous"):
        answer = phone.media_control(case)
        return "média : action %s, état %s" % (case, answer.get("state") if isinstance(answer, dict) else "inconnu")
    if case == "levels":
        return _levels()
    if case == "ring0":
        return _ring0()
    if case == "search" and rest:
        answer = phone.media_search(" ".join(rest))
        return "recherche : %d caractères, voie %s" % (len(" ".join(rest)), answer.get("via") if isinstance(answer, dict) else "?")
    if case == "timer" and rest:
        phone.clock("timer", seconds=int(rest[0]), skip_ui=True)
        return "horloge : timer %d s lancé" % int(rest[0])
    if case == "alarm" and len(rest) >= 2:
        phone.clock("alarm", hour=int(rest[0]), minute=int(rest[1]), skip_ui=True)
        return "horloge : alarm %02d h %02d lancée" % (int(rest[0]), int(rest[1]))
    if case == "maps" and rest:
        answer = phone.maps(" ".join(rest), "d")
        return "carte : %d caractères, voie %s" % (len(" ".join(rest)), answer.get("via") if isinstance(answer, dict) else "?")
    raise LookupError(USAGE)


def main(argv: list[str] | None = None) -> int:
    try:
        print(run(list(sys.argv[1:] if argv is None else argv)))
        return 0
    except LookupError as error:
        print(error)
        return 2
    except (phone.PhoneError, ValueError, KeyError, TypeError) as error:   # jamais le message : il peut porter un texte
        print(_error(error))
        return 1


if __name__ == "__main__":
    sys.exit(main())
