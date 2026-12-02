"""La page servie (`clovis/ui/index.html`) est GÉNÉRÉE par `tools/page/assembler.py` depuis `clovis/ui/src/`
(squelette `page.html` + fragments `js/*.js`). Ce test garde l'égalité octet pour octet : qui modifie `index.html`
à la main, sans passer par les fragments, le fait échouer."""
import importlib.util
import re
import shutil
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "clovis" / "ui" / "src"
PAGE = ROOT / "clovis" / "ui" / "index.html"
NODE = shutil.which("node")
MARQUE = re.compile(rb"^<!-- @inclure (\S+) -->$", re.M)


def _outil():
    spec = importlib.util.spec_from_file_location("page_assembler", ROOT / "tools" / "page" / "assembler.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _fragments():
    return sorted((SRC / "js").glob("*.js"))


def test_assemblage_egal_a_la_page_servie():
    assert _outil().assembler(SRC) == PAGE.read_bytes()


def test_aucune_fin_de_ligne_crlf():
    fichiers = [SRC / "page.html"] + _fragments()
    assert len(fichiers) > 1
    for fichier in fichiers:
        assert b"\r" not in fichier.read_bytes(), fichier.name


@pytest.mark.skipif(NODE is None, reason="node absent")
def test_chaque_fragment_est_du_javascript_valide(tmp_path):
    assert _fragments()
    for fragment in _fragments():
        resultat = subprocess.run([NODE, "--check", str(fragment)], capture_output=True, text=True, timeout=60)
        assert resultat.returncode == 0, fragment.name + "\n" + resultat.stderr


def test_aucun_repere_restant_dans_la_page_assemblee():
    assert b"@inclure" not in _outil().assembler(SRC)


def test_chaque_fragment_est_inclus_une_seule_fois():
    noms = [m.group(1).decode() for m in MARQUE.finditer((SRC / "page.html").read_bytes())]
    attendus = ["js/" + f.name for f in _fragments()]
    assert sorted(noms) == sorted(attendus)
    assert len(noms) == len(set(noms))
