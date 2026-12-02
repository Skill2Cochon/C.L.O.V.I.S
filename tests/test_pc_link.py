"""Lien avec le PC, contrat v1 : vecteurs du PC à l'octet, table de refus du schéma, fabrication, vérification."""
from __future__ import annotations

import hashlib
import hmac
import json
import os
import re
from typing import Any

import pytest

from clovis import pc_link

VECTEURS_CHEMIN = os.path.join(os.path.dirname(__file__), "fixtures", "pc_link_vecteurs.json")
with open(VECTEURS_CHEMIN, encoding="utf-8") as _f:
    VECTEURS = json.load(_f)
CLE_TEST = VECTEURS["cle_de_test"]
KID_TEST = VECTEURS["kid_de_test"]

SECRET_D = "secret-descendant-synthetique-0123456789abcd"
SECRET_M = "secret-montant-synthetique-0123456789abcdef"
KID_D = "d1"
KID_M = "m1"
NOW = 1794787200.0  # 2026-11-16T00:00:00Z
TS_NOW = pc_link.ts_depuis_epoch(NOW)


def base(**over: Any) -> dict[str, Any]:
    msg: dict[str, Any] = {
        "v": 1, "id": "abc-1", "ts": "2026-11-15T18:00:00Z", "kid": "k1", "sens": "montant",
        "type": "demande", "resume": "bonjour", "priorite": 3, "nonce": "n" * 16, "sig": "a" * 64,
    }
    return {**msg, **over}


def sans(cle: str) -> dict[str, Any]:
    return {k: v for k, v in base().items() if k != cle}


def descendant(secret: str = SECRET_D, **over: Any) -> dict[str, Any]:
    brut = {"v": 1, "id": "pc-abc", "ts": TS_NOW, "kid": KID_D, "sens": "descendant", "type": "message",
            "resume": "Résultat prêt", "priorite": 3, "nonce": "N" * 20, **over}
    return pc_link.signer(brut, secret)


# ----- vecteurs du PC -----

@pytest.mark.parametrize("vec", VECTEURS["vecteurs"], ids=lambda v: v["message_sans_sig"]["id"])
def test_vecteur_du_pc_a_l_octet(vec: dict[str, Any]) -> None:
    propre = pc_link.valider(vec["message_sans_sig"], avec_sig=False)
    chaine = pc_link.chaine_a_signer(propre)
    octets = chaine.encode("utf-8")
    assert chaine == vec["chaine_signee"]
    assert len(octets) == vec["octets_utf8"]
    assert hashlib.sha256(octets).hexdigest() == vec["sha256_de_la_chaine"]
    assert pc_link.calculer_sig(propre, CLE_TEST) == vec["sig"]
    signe = pc_link.signer(vec["message_sans_sig"], CLE_TEST)
    assert signe["sig"] == vec["sig"]
    assert pc_link.signature_ok(signe, {KID_TEST: CLE_TEST}) == "ok"
    assert pc_link.valider(signe) == signe


def test_vecteurs_montants_refuses_dans_le_sens_descendant() -> None:
    vec = VECTEURS["vecteurs"][0]
    signe = pc_link.signer(vec["message_sans_sig"], CLE_TEST)
    v = pc_link.verifier_descendant(pc_link.serialiser(signe), {KID_TEST: CLE_TEST}, NOW)
    assert (v.ok, v.motif) == (False, "sens")


def test_fixture_porte_sa_provenance() -> None:
    assert VECTEURS["provenance"]["source"].endswith("vecteurs-telephone-v1.json")
    assert len(VECTEURS["vecteurs"]) == 5


# ----- table de refus du schéma -----

EMOJI = "\U0001F600"
REFUS = [
    ("champ en trop", base(extra=1)),
    ("champ manquant", sans("nonce")),
    ("sig manquante", sans("sig")),
    ("pas un objet", [base()]),
    ("v = 2", base(v=2)),
    ("v booléen", base(v=True)),
    ("v chaîne", base(v="1")),
    ("priorite booléen", base(priorite=True)),
    ("priorite 0", base(priorite=0)),
    ("priorite 6", base(priorite=6)),
    ("priorite 2.5", base(priorite=2.5)),
    ("priorite chaîne", base(priorite="3")),
    ("priorite null", base(priorite=None)),
    ("id accentué", base(id="abcé")),
    ("id 65", base(id="a" * 65)),
    ("id vide", base(id="")),
    ("id saut de ligne final", base(id="abc\n")),
    ("ts chiffres arabes", base(ts="٢٠٢٦-11-15T18:00:00Z")),
    ("ts chiffres pleine chasse", base(ts="２026-11-15T18:00:00Z")),
    ("ts saut de ligne final", base(ts="2026-11-15T18:00:00Z\n")),
    ("ts sans Z", base(ts="2026-11-15T18:00:00")),
    ("ts décalage", base(ts="2026-11-15T18:00:00+00:00")),
    ("ts millisecondes à 2 chiffres", base(ts="2026-11-15T18:00:00.25Z")),
    ("ts 30 février", base(ts="2026-02-30T00:00:00Z")),
    ("ts 31 avril", base(ts="2026-04-31T00:00:00Z")),
    ("ts 24 h", base(ts="2026-11-15T24:00:00Z")),
    ("ts mois 13", base(ts="2026-13-01T00:00:00Z")),
    ("ts année 0", base(ts="0000-01-01T00:00:00Z")),
    ("kid 33", base(kid="k" * 33)),
    ("kid espace", base(kid="k 1")),
    ("sens inconnu", base(sens="monte")),
    ("type inconnu", base(type="autre")),
    ("type non chaîne", base(type=1)),
    ("resume vide", base(resume="")),
    ("resume blancs", base(resume=" \t\n　 ")),
    ("resume BOM seul (trim JS)", base(resume="﻿ ")),
    ("resume 1001", base(resume="x" * 1001)),
    ("resume 501 émojis = 1002 en UTF-16", base(resume=EMOJI * 501)),
    ("resume 999 + émoji = 1001 en UTF-16", base(resume="x" * 999 + EMOJI)),
    ("resume surrogat isolé", base(resume="a\ud800")),
    ("ref vide", base(ref="")),
    ("ref null", base(ref=None)),
    ("ref saut de ligne", base(ref="a\nb")),
    ("ref saut de ligne final", base(ref="ab\n")),
    ("ref DEL", base(ref="a\x7fb")),
    ("ref 257", base(ref="r" * 257)),
    ("ref 129 émojis = 258 en UTF-16", base(ref=EMOJI * 129)),
    ("nonce 15", base(nonce="n" * 15)),
    ("nonce 65", base(nonce="n" * 65)),
    ("nonce chiffres arabes", base(nonce="٣" * 16)),
    ("sig majuscules", base(sig="A" * 64)),
    ("sig 63", base(sig="a" * 63)),
    ("sig saut de ligne final", base(sig="a" * 64 + "\n")),
]


@pytest.mark.parametrize("nom,donnee", REFUS, ids=[n for n, _ in REFUS])
def test_refus_du_schema(nom: str, donnee: Any) -> None:
    with pytest.raises(pc_link.ContratErreur) as e:
        pc_link.valider(donnee)
    assert e.value.motif == "forme"


def test_table_de_refus_assez_grande() -> None:
    assert len(REFUS) >= 25


ACCEPTES = [
    ("priorite 3.0 (JSON.parse)", base(priorite=3.0)),
    ("v 1.0", base(v=1.0)),
    ("resume 500 émojis = 1000 en UTF-16", base(resume=EMOJI * 500)),
    ("resume \\x1c non retiré par trim JS", base(resume="\x1c")),
    ("resume \\x85 non retiré par trim JS", base(resume="\x85")),
    ("ref 128 émojis = 256", base(ref=EMOJI * 128)),
    ("ref avec U+2028 (pas un contrôle)", base(ref="a b")),
    ("ts avec millisecondes", base(ts="2024-02-29T23:59:59.999Z")),
    ("resume multiligne", base(resume="a\nb\r\nc")),
]


@pytest.mark.parametrize("nom,donnee", ACCEPTES, ids=[n for n, _ in ACCEPTES])
def test_accepte_comme_zod(nom: str, donnee: Any) -> None:
    propre = pc_link.valider(donnee)
    assert isinstance(propre["priorite"], int) and not isinstance(propre["priorite"], bool)
    assert propre["v"] == 1 and type(propre["v"]) is int


def test_valider_ne_modifie_pas_l_entree() -> None:
    entree = base(priorite=3.0)
    copie = json.loads(json.dumps(entree))
    sortie = pc_link.valider(entree)
    assert entree == copie and sortie is not entree
    assert pc_link.chaine_a_signer(sortie).split("\n")[8] == "3"


def test_longueur_utf16_et_trim() -> None:
    assert pc_link.longueur_utf16(EMOJI) == 2
    assert pc_link.longueur_utf16("é") == 1
    assert pc_link.trim_js("﻿ a 　") == "a"
    assert pc_link.trim_js("\x1ca") == "\x1ca"


# ----- fabrication -----

@pytest.mark.parametrize("type_,sujet", [("etat", "jarvis-etat"), ("message", "jarvis-montant"),
                                          ("appel_manque", "jarvis-montant"), ("demande", "jarvis-montant")])
def test_sujet_selon_le_type(type_: str, sujet: str) -> None:
    s, msg, corps = pc_link.fabriquer_montant(type_=type_, resume="ok", kid=KID_M, secret=SECRET_M, now=NOW)
    assert s == sujet and msg["type"] == type_ and json.loads(corps) == msg


def test_savoir_refuse() -> None:
    with pytest.raises(pc_link.ContratErreur) as e:
        pc_link.fabriquer_montant(type_="savoir", resume="x", kid=KID_M, secret=SECRET_M, now=NOW)
    assert e.value.motif == "type"


def test_fabrication_forme_et_signature_independante() -> None:
    _, msg, corps = pc_link.fabriquer_montant(type_="demande", resume="Prépare le dossier 😀", kid=KID_M,
                                              secret=SECRET_M, now=NOW + 0.1234, ref="r:1", priorite=4)
    assert msg["ts"] == "2026-11-16T00:00:00.123Z"
    assert re.fullmatch(r"pix-[A-Za-z0-9_-]{16}", msg["id"])
    assert re.fullmatch(r"[A-Za-z0-9_-]{24}", msg["nonce"])
    attendu = "\n".join(["jarvis-telephone", "1", "montant", "demande", msg["id"], msg["ts"], msg["nonce"],
                         KID_M, "4", "r:1", "Prépare le dossier 😀"])
    sig = hmac.new(SECRET_M.encode(), attendu.encode("utf-8"), hashlib.sha256).hexdigest()
    assert msg["sig"] == sig
    assert "😀" in corps and "\\u" not in corps
    assert len(corps.encode("utf-8")) <= pc_link.TAILLE_MAX_OCTETS


def test_fabrication_id_fourni_et_aleatoire() -> None:
    _, a, _ = pc_link.fabriquer_montant(type_="message", resume="x", kid=KID_M, secret=SECRET_M, now=NOW, id_="stable-1")
    _, b, _ = pc_link.fabriquer_montant(type_="message", resume="x", kid=KID_M, secret=SECRET_M, now=NOW)
    _, c, _ = pc_link.fabriquer_montant(type_="message", resume="x", kid=KID_M, secret=SECRET_M, now=NOW)
    assert a["id"] == "stable-1" and b["id"] != c["id"] and b["nonce"] != c["nonce"]


@pytest.mark.parametrize("over,motif", [
    ({"resume": "\x01" * 1000}, "taille"),
    ({"resume": ""}, "forme"),
    ({"id_": "pas valide!"}, "forme"),
    ({"priorite": 9}, "forme"),
    ({"kid": "k" * 40}, "forme"),
    ({"secret": ""}, "cle"),
])
def test_fabrication_refusee(over: dict[str, Any], motif: str) -> None:
    args = {"type_": "message", "resume": "ok", "kid": KID_M, "secret": SECRET_M, "now": NOW, **over}
    with pytest.raises(pc_link.ContratErreur) as e:
        pc_link.fabriquer_montant(**args)
    assert e.value.motif == motif
    assert SECRET_M not in str(e.value)


def test_fabrication_mille_caracteres_cjk_tient_en_4096() -> None:
    _, _, corps = pc_link.fabriquer_montant(type_="message", resume="字" * 1000, kid=KID_M, secret=SECRET_M, now=NOW)
    assert len(corps.encode("utf-8")) <= 4096


# ----- vérification descendante -----

def verifier(o: Any, now: float = NOW) -> pc_link.Verdict:
    brut = pc_link.serialiser(o) if isinstance(o, dict) else o
    return pc_link.verifier_descendant(brut, {KID_D: SECRET_D}, now)


def test_croise_fabrication_puis_verification() -> None:
    msg = descendant()
    v = verifier(msg)
    assert v.ok and v.motif is None and v.message == msg


@pytest.mark.parametrize("brut,motif", [
    ("x" * 4097, "taille"),
    ("{pas du json", "json"),
    ('{"v": NaN}', "json"),
    ('{"v": Infinity}', "json"),
    ("[1]", "forme"),
    (json.dumps({"v": 1}), "forme"),
    (123, "forme"),
])
def test_verification_premiers_controles(brut: Any, motif: str) -> None:
    assert verifier(brut).motif == motif


def test_verification_ordre_des_controles() -> None:
    assert verifier(descendant(sens="montant")).motif == "sens"
    assert verifier(descendant(kid="inconnu")).motif == "kid"
    assert verifier(descendant(secret=SECRET_M)).motif == "signature"
    faux = {**descendant(), "resume": "modifié"}
    assert verifier(faux).motif == "signature"
    vieux = pc_link.ts_depuis_epoch(NOW - 48 * 3600 - 1)
    assert verifier(descendant(ts=vieux)).motif == "age"
    assert verifier(descendant(ts=pc_link.ts_depuis_epoch(NOW + 11 * 60))).motif == "age"
    assert verifier(descendant(ts=pc_link.ts_depuis_epoch(NOW + 5 * 60))).ok
    assert verifier(descendant(ts=pc_link.ts_depuis_epoch(NOW - 47 * 3600))).ok
    assert verifier(descendant(type="demande")).motif == "type"
    assert verifier(descendant(type="savoir")).motif == "type"
    # Le sens est contrôlé avant le kid, comme sur le PC.
    assert verifier(descendant(sens="montant", kid="inconnu")).motif == "sens"


def test_verification_sig_d_un_autre_kid() -> None:
    msg = descendant()
    v = pc_link.verifier_descendant(pc_link.serialiser(msg), {"autre": SECRET_D}, NOW)
    assert v.motif == "kid"


def test_aucun_texte_dans_les_motifs() -> None:
    for nom, donnee in REFUS:
        with pytest.raises(pc_link.ContratErreur) as e:
            pc_link.valider(donnee)
        assert str(e.value) == "forme", nom
