"""Lien avec le PC, état local : file, remplacement de l'etat, 48 h, 30 par heure, attente, dégradé, atomicité."""
from __future__ import annotations

import json
import os
from typing import Any

import pytest

from jarvis import pc_link
from jarvis import pc_link_store as ps

SECRET = "secret-montant-synthetique-0123456789abcdef"
KID = "m1"
T0 = 1794787200.0


def fab(type_: str = "message", now: float = T0, resume: str = "texte privé", id_: Any = None) -> tuple[str, dict, str]:
    return pc_link.fabriquer_montant(type_=type_, resume=resume, kid=KID, secret=SECRET, now=now, id_=id_)


def ajouter(m: ps.MagasinLien, type_: str = "message", now: float = T0, **kw: Any) -> str:
    sujet, msg, corps = fab(type_, now, **kw)
    return m.ajouter(sujet, msg, corps, now)


def test_premier_demarrage_since_heure_d_activation(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0 + 0.7)
    assert m.since() == str(int(T0))
    assert m.since() != "all"
    assert os.path.exists(tmp_path / ps.FICHIER)
    assert m.sante(T0)["statut"] == "ok"


def test_persistance_apres_reouverture(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    ajouter(m)
    m.noter_releve("abc123", ("pc-1",), {"signature": 2}, 1)
    m2 = ps.MagasinLien(str(tmp_path), T0 + 999)
    assert len(m2.file()) == 1 and m2.since() == "abc123" and m2.deja_vu("pc-1")
    assert m2.sante(T0)["rejets"] == {"signature": 2}


def test_etat_recent_remplace_celui_qui_attend(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    assert ajouter(m, "etat", resume="batterie 80") == "ajoute"
    ajouter(m, "message")
    sujet, msg, corps = fab("etat", T0 + 10, resume="batterie 79")
    assert m.ajouter(sujet, msg, corps, T0 + 10) == "remplace"
    types = [e.type for e in m.file()]
    assert types == ["message", "etat"]
    assert m.file()[1].id == msg["id"] and m.file()[1].sujet == "jarvis-etat"


def test_meme_id_ne_s_ajoute_pas_deux_fois(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    ajouter(m, id_="stable-1")
    ajouter(m, id_="stable-1")
    assert len(m.file()) == 1


def test_message_de_plus_de_48h_jete_et_compte(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    assert ajouter(m, now=T0) == "ajoute"
    sujet, vieux, corps = fab(now=T0 - 49 * 3600)
    assert m.ajouter(sujet, vieux, corps, T0) == "perime"
    assert m.purger(T0 + 47 * 3600) == 0
    assert m.purger(T0 + 48 * 3600) == 1
    assert m.file() == ()
    assert m.sante(T0)["compteurs"]["perimes"] == 2


def test_file_bornee(tmp_path: Any, monkeypatch: Any) -> None:
    monkeypatch.setattr(ps, "FILE_MAX", 3)
    m = ps.MagasinLien(str(tmp_path), T0)
    assert [ajouter(m) for _ in range(4)] == ["ajoute", "ajoute", "ajoute", "file_pleine"]
    assert len(m.file()) == 3 and m.sante(T0)["compteurs"]["file_pleine"] == 1


def test_trente_par_heure_hors_etat(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    for _ in range(35):
        ajouter(m)
    ajouter(m, "etat", resume="ok")
    dus = m.dus(T0)
    assert sum(1 for e in dus if e.type != "etat") == 30
    assert sum(1 for e in dus if e.type == "etat") == 1
    for e in dus:
        m.marquer_envoye(e.id, T0)
    assert m.dus(T0 + 60) == ()
    assert m.sante(T0)["envois_derniere_heure"] == 30
    reste = m.dus(T0 + 3601)
    assert len(reste) == 5


def test_un_etat_toutes_les_15_minutes(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    ajouter(m, "etat")
    m.marquer_envoye(m.dus(T0)[0].id, T0)
    ajouter(m, "etat", now=T0 + 60)
    assert m.dus(T0 + 60) == ()
    assert m.dus(T0 + 899) == ()
    assert [e.type for e in m.dus(T0 + 900)] == ["etat"]


def test_attente_qui_double_de_1_minute_a_1_heure(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    ajouter(m)
    attentes = [m.echec(T0, "reseau") - T0 for _ in range(9)]
    assert attentes == [60, 120, 240, 480, 960, 1920, 3600, 3600, 3600]
    assert not m.peut_essayer(T0 + 3599) and m.dus(T0 + 3599) == ()
    assert m.peut_essayer(T0 + 3600) and len(m.dus(T0 + 3600)) == 1
    m.succes_reseau()
    assert m.peut_essayer(T0) and m.sante(T0)["echecs"] == 0
    assert m.echec(T0, "reseau") - T0 == 60


def test_jeton_refuse_arrete_tout(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    ajouter(m)
    m.refuser_jeton()
    assert m.sante(T0)["statut"] == "jeton_refuse" and m.dus(T0) == ()
    m.reprendre_jeton()
    assert len(m.dus(T0)) == 1


def test_ids_vus_bornes(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    ids = tuple("pc-%d" % i for i in range(ps.VUS_MAX + 100))
    m.noter_releve("x1", ids, {}, len(ids))
    assert not m.deja_vu("pc-0") and m.deja_vu("pc-%d" % (ps.VUS_MAX + 99))
    m.noter_releve(None, ("pc-0",), {}, 1)
    assert m.since() == "x1" and m.deja_vu("pc-0")


@pytest.mark.parametrize("contenu", [b"{pas du json", b"", b"[]", json.dumps({"v": 1}).encode(),
                                     json.dumps({"v": 99}).encode(), b"\xff\xfe\x00"])
def test_fichier_illisible_donne_un_etat_degrade(tmp_path: Any, contenu: bytes) -> None:
    chemin = tmp_path / ps.FICHIER
    chemin.write_bytes(contenu)
    m = ps.MagasinLien(str(tmp_path), T0)
    assert m.degrade == "illisible"
    assert m.sante(T0) == {"statut": "degrade", "motif": "illisible"}
    assert m.file() == () and m.dus(T0) == ()
    with pytest.raises(ps.MagasinDegrade):
        ajouter(m)
    with pytest.raises(ps.MagasinDegrade):
        m.since()
    with pytest.raises(ps.MagasinDegrade):
        m.noter_releve("x", (), {}, 0)
    assert chemin.read_bytes() == contenu


def test_reinitialiser_met_de_cote_sans_effacer(tmp_path: Any) -> None:
    (tmp_path / ps.FICHIER).write_bytes(b"casse")
    m = ps.MagasinLien(str(tmp_path), T0)
    nom = m.reinitialiser(T0 + 5)
    assert (tmp_path / nom).read_bytes() == b"casse"
    assert m.degrade is None and m.since() == str(int(T0 + 5))


def test_ecriture_atomique_simulee(tmp_path: Any, monkeypatch: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    ajouter(m)
    avant_disque = (tmp_path / ps.FICHIER).read_bytes()
    avant_file = m.file()

    def panne(_a: str, _b: str) -> None:
        raise OSError("disque plein")

    monkeypatch.setattr(ps.os, "replace", panne)
    with pytest.raises(ps.MagasinErreur) as e:
        ajouter(m)
    assert e.value.motif == "ecriture"
    assert (tmp_path / ps.FICHIER).read_bytes() == avant_disque
    assert m.file() == avant_file
    assert sorted(os.listdir(tmp_path)) == [ps.FICHIER]
    monkeypatch.undo()
    ajouter(m)
    assert len(ps.MagasinLien(str(tmp_path), T0).file()) == 2


def test_panne_pendant_l_ecriture_du_temporaire(tmp_path: Any, monkeypatch: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    avant = (tmp_path / ps.FICHIER).read_bytes()

    def panne(_fd: int) -> None:
        raise OSError("coupure")

    monkeypatch.setattr(ps.os, "fsync", panne)
    with pytest.raises(ps.MagasinErreur):
        ajouter(m)
    assert (tmp_path / ps.FICHIER).read_bytes() == avant
    assert sorted(os.listdir(tmp_path)) == [ps.FICHIER]


def test_fichier_en_lf_et_sans_texte_dans_la_sante(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    ajouter(m, resume="texte très privé")
    m.jeter(m.file()[0].id, "http_413")
    assert b"\r\n" not in (tmp_path / ps.FICHIER).read_bytes()
    sante = json.dumps(m.sante(T0), ensure_ascii=False)
    assert "privé" not in sante and SECRET not in sante
    assert m.sante(T0)["compteurs"]["jetes_http_413"] == 1
