"""Banc « rond sensible au son » (tools/orb-level-check.cjs) lancé par pytest.

Condition de l'utilisateur (1.25) : chacun des 5 ronds proposés à la place de la Couronne réagit au son, sur le rond principal
comme dans l'aperçu et les vignettes de l'accueil. Sans ce test, une régression du dessin passerait en silence.

Le banc fige l'horloge et dessine en logiciel ; il reste un bruit de rendu de quelques dixièmes de pour cent quand le PC
est très chargé (vu avec trois bancs en parallèle). Une régression, elle, est déterministe : un style en échec est donc
relancé UNE fois, seul, avec les mêmes seuils, et le test échoue si l'échec se répète. Les seuils ne changent jamais.
Sauté si node ou Playwright (Desktop/Code/playwright) manquent : le banc est alors à lancer à la main."""
import re
import shutil
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).parent.parent
BENCH = ROOT / "tools" / "orb-level-check.cjs"
PLAYWRIGHT = next(
    (p for p in (ROOT / "node_modules" / "playwright", ROOT.parent / "playwright" / "node_modules" / "playwright") if p.is_dir()),
    ROOT / "node_modules" / "playwright",
)
NODE = shutil.which("node")
LETTERS = {
    "Original": "D", "Neko": "A", "Kumo": "B", "Veilleur": "C",
    "Majordome": "E", "Usagi": "F", "Luma": "G", "Kuma": "H",
}
OK_LINE = "Tous les styles réagissent au son."


def run_bench(*args: str) -> subprocess.CompletedProcess:
    return subprocess.run([NODE, str(BENCH), *args], cwd=ROOT, capture_output=True, text=True, encoding="utf-8",
                          errors="replace", timeout=900)


def failed_styles(stdout: str) -> list[str]:
    names = re.findall(r"^- (Original|Neko|Kumo|Veilleur|Majordome|Usagi|Luma|Kuma) ", stdout, flags=re.MULTILINE)
    return sorted({LETTERS[name] for name in names})


@pytest.mark.integration
@pytest.mark.skipif(NODE is None, reason="node absent")
@pytest.mark.skipif(not PLAYWRIGHT.is_dir(), reason="Playwright absent (Desktop/Code/playwright)")
def test_all_five_orbs_react_to_sound_on_the_main_orb_and_in_the_onboarding():
    run = run_bench()
    assert run.returncode in (0, 1), run.stdout[-3000:] + run.stderr[-2000:]   # 2 = le banc lui-même a planté
    for name in LETTERS:
        for target in ("rond",):   # 1.61 : plus d'aperçu ni de vignette dans l'accueil
            assert f"{name} {target}" in run.stdout, (name, target)
    if run.returncode == 0:
        assert OK_LINE in run.stdout
        return
    styles = failed_styles(run.stdout)
    assert styles, run.stdout[-3000:]
    again = run_bench("--only=" + ",".join(styles))
    assert again.returncode == 0 and OK_LINE in again.stdout, (
        "échec répété (même seuils) :\n" + again.stdout[-3000:] + "\n--- premier passage ---\n" + run.stdout[-2000:])
