"""Banc des textes : écrit un R de substitution (sans Android) à partir de res/values-fr/strings.xml.

Les classes qui parlent à Android lisent leurs textes par AppLocale.t(R.string.x). Dans les bancs android/check, R
n'existe pas (aapt2 ne tourne pas) : ce script écrit un R de substitution avec la table id -> texte français, que
AppLocale lit par réflexion quand le processus n'est pas initialisé. Les bancs vérifient ainsi les mêmes phrases qu'avant.
Usage : gen_bench_strings.py <values-fr/strings.xml> <dossier de sortie>
"""
import os
import sys
import xml.etree.ElementTree as ET


def unescape(text):
    """Texte d'une ressource Android : guillemets d'enrobage retirés, \\n \\' \\" \\@ \\? résolus."""
    out, i = [], 0
    if len(text) >= 2 and text[0] == '"' and text[-1] == '"':
        text = text[1:-1]
    while i < len(text):
        c = text[i]
        if c == "\\" and i + 1 < len(text):
            n = text[i + 1]
            out.append({"n": "\n", "t": "\t"}.get(n, n))
            i += 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


def java(text):
    return (text.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n").replace("\r", "\\r")
            .replace("\t", "\\t"))


def main(src, out_dir):
    names = []
    texts = {}
    for node in ET.parse(src).getroot().iter("string"):
        name = node.get("name")
        names.append(name)
        texts[name] = unescape("".join(node.itertext()))
    pkg_dir = os.path.join(out_dir, "app", "jarvis", "pocket")
    os.makedirs(pkg_dir, exist_ok=True)
    lines = ["package app.jarvis.pocket;", "", "public final class R {", "    public static final class string {"]
    for i, name in enumerate(names):
        lines.append("        public static final int %s = %d;" % (name, 1000 + i))
    lines += ["", "        private static final String[] T = {"]
    lines += ['            "%s",' % java(texts[name]) for name in names]
    lines += ["        };", "", "        /** Lu par AppLocale (par réflexion) : le texte français de l'id. */",
              "        public static String bench(int id) {", "            return T[id - 1000];", "        }",
              "    }", "}", ""]
    with open(os.path.join(pkg_dir, "R.java"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
