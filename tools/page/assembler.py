"""Assemble la page servie : `jarvis/ui/src/page.html` + fragments `jarvis/ui/src/js/*.js` -> `jarvis/ui/index.html`.

Chaque ligne repère `<!-- @inclure js/<nom>.js -->` (seule sur sa ligne) est remplacée par le contenu exact du
fragment. Tout se fait en octets : aucune conversion de fin de ligne.

Usage : python tools/page/assembler.py            écrit jarvis/ui/index.html
        python tools/page/assembler.py --verifier  compare, code de sortie 1 si différent
"""
import re
import sys
from pathlib import Path

RACINE = Path(__file__).resolve().parent.parent.parent
SRC = RACINE / "jarvis" / "ui" / "src"
PAGE = RACINE / "jarvis" / "ui" / "index.html"

_REPERE = re.compile(rb"^<!-- @inclure (.*?) -->(\r?\n|\Z)", re.M)
_NOM_OK = re.compile(r"js/[a-z0-9-]+\.js")


def assembler(src_dir):
    """Retourne les octets de la page assemblée depuis `src_dir`."""
    src = Path(src_dir)
    squelette = (src / "page.html").read_bytes()

    def remplacer(m):
        nom = m.group(1).decode("utf-8", "replace")
        if not _NOM_OK.fullmatch(nom):
            raise ValueError("repère refusé (nom hors js/[a-z0-9-]+.js) : " + repr(nom))
        fichier = src / nom
        if not fichier.is_file():
            raise FileNotFoundError("fragment manquant : " + nom)
        return fichier.read_bytes()

    return _REPERE.sub(remplacer, squelette)


def main(argv):
    octets = assembler(SRC)
    if "--verifier" in argv:
        if PAGE.read_bytes() == octets:
            print("page à jour")
            return 0
        print("la page ne correspond pas aux fragments : relancer tools/page/assembler.py")
        return 1
    PAGE.write_bytes(octets)
    print("écrit %s (%d octets)" % (PAGE, len(octets)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
