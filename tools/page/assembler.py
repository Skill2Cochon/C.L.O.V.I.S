"""Assemble la page servie : `clovis/ui/src/page.html` + fragments `clovis/ui/src/js/*.js` -> `clovis/ui/index.html`.

Chaque ligne repère `<!-- @inclure js/<nom>.js -->` (seule sur sa ligne) est remplacée par le contenu exact du
fragment. Tout se fait en octets : aucune conversion de fin de ligne.

Usage : python tools/page/assembler.py            écrit clovis/ui/index.html
        python tools/page/assembler.py --verifier  compare, code de sortie 1 si différent
"""
import json
import re
import sys
from pathlib import Path

RACINE = Path(__file__).resolve().parent.parent.parent
SRC = RACINE / "clovis" / "ui" / "src"
PAGE = RACINE / "clovis" / "ui" / "index.html"

_REPERE = re.compile(rb"^<!-- @inclure (.*?) -->(\r?\n|\Z)", re.M)
_NOM_OK = re.compile(r"js/[a-z0-9-]+\.js")


_MARQUE_CATALOGUES = b"<!-- @catalogues -->"


def catalogues(src_dir):
    """Bloc `<script>` des catalogues `src/i18n/*.json` (en d'abord, puis fr, puis les autres par code) : page sans réseau."""
    dossier = Path(src_dir) / "i18n"
    fichiers = sorted(dossier.glob("*.json"), key=lambda f: ({"en": 0, "fr": 1}.get(f.stem, 2), f.stem))
    tout = {f.stem: json.loads(f.read_bytes().decode("utf-8")) for f in fichiers}
    corps = json.dumps(tout, ensure_ascii=False, separators=(",", ":")).replace("</", r"<\/")
    return ("<script>window.CLOVIS_I18N = " + corps + ";</script>").encode("utf-8")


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

    return _REPERE.sub(remplacer, squelette).replace(_MARQUE_CATALOGUES, catalogues(src))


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
