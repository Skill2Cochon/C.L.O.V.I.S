"""Garde des textes de l'interface (contrat i18n du 02/12/2026), lancée par build.sh avant tout banc.

Vérifie : (1) values/strings.xml (anglais) et values-fr/strings.xml (français) ont les mêmes clés et les mêmes
variables « %1$s » ; (2) chaque R.string.x et chaque UiText.t("x", ...) du code existe ; (3) le texte français de repli
passé à UiText.t est identique à celui de values-fr (il ne peut pas dériver).
Usage : check_strings.py <dossier android>
"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from gen_bench_strings import unescape  # noqa: E402

JAVA_LIT = r'"((?:[^"\\\n]|\\.)*)"'


def load(path):
    out = {}
    for node in ET.parse(path).getroot().iter("string"):
        out[node.get("name")] = unescape("".join(node.itertext()))
    return out


def unjava(body):
    out, i = [], 0
    while i < len(body):
        c = body[i]
        if c == "\\":
            n = body[i + 1]
            if n == "u":
                out.append(chr(int(body[i + 2:i + 6], 16)))
                i += 6
                continue
            out.append({"n": "\n", "t": "\t", "r": "\r"}.get(n, n))
            i += 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


def main(root):
    errors = []
    en = load(os.path.join(root, "res", "values", "strings.xml"))
    fr = load(os.path.join(root, "res", "values-fr", "strings.xml"))
    for key in sorted(set(en) ^ set(fr)):
        errors.append("clé seulement dans %s : %s" % ("l'anglais" if key in en else "le français", key))
    slot = re.compile(r"%\d\$[sd]|%\d\$0\dd|%[sd]")
    for key in sorted(set(en) & set(fr)):
        if sorted(slot.findall(en[key])) != sorted(slot.findall(fr[key])):
            errors.append("variables différentes entre anglais et français : " + key)
    uses = 0
    for path in glob.glob(os.path.join(root, "src", "**", "*.java"), recursive=True):
        text = open(path, encoding="utf-8").read()
        name = os.path.basename(path)
        for m in re.finditer(r"R\.string\.(\w+)", text):
            uses += 1
            if m.group(1) not in en:
                errors.append("%s : R.string.%s absent des ressources" % (name, m.group(1)))
        for m in re.finditer(r'UiText\.t\(\s*"(\w+)"\s*,\s*' + JAVA_LIT, text):
            uses += 1
            key, default = m.group(1), unjava(m.group(2))
            if key not in en:
                errors.append("%s : UiText.t(\"%s\") absent des ressources" % (name, key))
            elif fr.get(key) != default:
                errors.append("%s : le repli français de « %s » diffère de values-fr" % (name, key))
    if errors:
        print("ERREUR : textes de l'interface\n  " + "\n  ".join(errors[:40]), file=sys.stderr)
        return 1
    print("textes de l'interface : %d clés, %d emplois, repli français identique" % (len(en), uses))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
