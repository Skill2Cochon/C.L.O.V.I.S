"""1.68 : tous les modules de jarvis/ s'importent sans DeprecationWarning (sous 3.13 : ne prouve PAS 3.14, voir cahier 3.1)."""
import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

SCRIPT = """
import importlib, pathlib
names = sorted(p.stem for p in pathlib.Path('jarvis').glob('*.py'))
for name in names:
    importlib.import_module('jarvis' if name == '__init__' else 'jarvis.' + name)
print(len(names))
"""


def test_all_modules_import_without_deprecation(tmp_path):
    home = tmp_path / "home"
    home.mkdir()
    env = {**os.environ, "USERPROFILE": str(home), "HOME": str(home), "JARVIS_DATA_DIR": str(tmp_path / "donnees"),
           "PYTHONPATH": str(ROOT), "PYTHONIOENCODING": "utf-8"}
    env.pop("JARVIS_SERVER_HOST", None)
    done = subprocess.run([sys.executable, "-W", "error::DeprecationWarning", "-c", SCRIPT], cwd=ROOT, env=env,
                          capture_output=True, text=True, timeout=120)
    assert done.returncode == 0, done.stderr[-2000:]
    assert int(done.stdout.strip()) > 100
    assert not (tmp_path / "donnees").exists()
