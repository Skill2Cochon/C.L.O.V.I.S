"""Page lue « en français » : les tests de texte vérifient ce que l'utilisateur lit en `fr`.

La page appelle `t("clé")` ; le texte français vit dans jarvis/ui/src/i18n/fr.json. Pour garder les contrôles de texte de la page
inchangés, `Path.read_text` rend les fichiers de jarvis/ui avec les appels SANS variables remplacés par leur texte français
(`${t("k")}` -> texte brut ; `t("k")` -> chaîne JSON). Le bloc des catalogues embarqués et les attributs `data-i18n*` sont retirés (le gabarit garde déjà le texte français).
Les appels AVEC variables restent tels quels : les tests concernés les vérifient par leur clé et leur texte fr.json."""
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FR = json.loads((ROOT / "jarvis" / "ui" / "src" / "i18n" / "fr.json").read_text(encoding="utf-8"))
_CATALOGUES = re.compile(r"<script>window\.CLOVIS_I18N = .*?;</script>\r?\n?", re.S)
_STATIC_ATTR = re.compile(r' data-i18n(?:-\w+)?="[a-z0-9_]+"')
_TEMPLATE_CALL = re.compile(r'\$\{t\("([a-z0-9_]+)"\)\}')
_CALL = re.compile(r'\bt\("([a-z0-9_]+)"\)')


def expand(text: str) -> str:
    text = _STATIC_ATTR.sub("", _CATALOGUES.sub("", text))
    text = _TEMPLATE_CALL.sub(lambda m: FR.get(m.group(1), m.group(0)), text)
    return _CALL.sub(lambda m: json.dumps(FR[m.group(1)], ensure_ascii=False) if m.group(1) in FR else m.group(0), text)


_UI = (ROOT / "jarvis" / "ui").resolve()
_original = Path.read_text


def _read_text(self, *args, **kwargs):
    text = _original(self, *args, **kwargs)
    try:
        inside = self.resolve().is_relative_to(_UI) and self.suffix in (".html", ".js")
    except OSError:
        inside = False
    return expand(text) if inside and self.name != "i18n-page.js" else text


Path.read_text = _read_text


# Bouchon `window.clovisI18n` (langue fr) pour les bancs node qui exécutent le bloc de l'accueil ou la page principale.
NODE_I18N_STUB = ("window.clovisI18n = (() => { const CAT = %s; const t = (key, vars) => { const text = CAT[key] ?? key; "
                  "return vars ? text.replace(/\{(\w+)\}/g, (m, n) => (n in vars ? String(vars[n]) : m)) : text; }; "
                  "return { lang: \"fr\", t, names: {}, reload() {}, applyStatic() {}, catalog: { fr: CAT } }; })();") % json.dumps(FR, ensure_ascii=False)
