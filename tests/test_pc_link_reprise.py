"""Lien avec le PC : un test par défaut des relectures du 15/11 (contrat et sécurité)."""
from __future__ import annotations

import json
import os
import socket
import threading
import time
from typing import Any, Iterator

import pytest

from jarvis import pc_link
from jarvis import pc_link_client as pc
from jarvis import pc_link_store as ps
from test_pc_link_client import (  # noqa: F401  (fixtures réutilisées)
    CLES_D, JETON, KID_D, KID_M, SECRET_D, SECRET_M, T0, TEXTE_PRIVE, FauxRelais, desc, ev, magasin,
    mettre_en_file, relais, relever, vider,
)


# ----- contrat 1 : événement sans « topic » -----

@pytest.mark.parametrize("topic", ["absent", None, 5, ["jarvis-descendant"]])
def test_topic_absent_ou_non_chaine_refuse_sujet(relais: FauxRelais, magasin: ps.MagasinLien, topic: Any) -> None:
    o: dict[str, Any] = {"id": "e1", "time": 1, "event": "message", "message": desc("pc-1")}
    if topic != "absent":
        o["topic"] = topic
    relais.lignes = [json.dumps(o)]
    bilan = relever(magasin, relais.url, JETON, CLES_D, T0)
    assert bilan.acceptes == () and dict(bilan.rejets) == {"sujet": 1}
    assert magasin.since() == "e1"


# ----- sécurité 1 : verrous -----

def test_vidage_et_releve_occupes(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    mettre_en_file(magasin)
    assert magasin.verrou_reseau.acquire(blocking=False)
    try:
        assert vider(magasin, relais.url, JETON, T0).arret == "occupe"
        assert relever(magasin, relais.url, JETON, CLES_D, T0).arret == "occupe"
        assert relais.requetes == []
    finally:
        magasin.verrou_reseau.release()
    assert vider(magasin, relais.url, JETON, T0).envoyes == 1


def test_ajouts_simultanes_sans_perte(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    depart = threading.Barrier(4)

    def travail() -> None:
        depart.wait()
        for _ in range(8):
            mettre_en_file(m)

    fils = [threading.Thread(target=travail) for _ in range(4)]
    for f in fils:
        f.start()
    for f in fils:
        f.join(30)
    assert len(m.file()) == 32 and m.sante(T0)["compteurs"]["ajoutes"] == 32
    assert len(ps.MagasinLien(str(tmp_path), T0).file()) == 32


def test_vidages_simultanes_un_seul_envoi_par_entree(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    for _ in range(5):
        mettre_en_file(magasin)
    depart = threading.Barrier(3)
    bilans: list[pc.BilanEnvoi] = []

    def travail() -> None:
        depart.wait()
        bilans.append(vider(magasin, relais.url, JETON, T0))

    fils = [threading.Thread(target=travail) for _ in range(3)]
    for f in fils:
        f.start()
    for f in fils:
        f.join(30)
    assert sum(b.envoyes for b in bilans) == 5 and len(relais.requetes) == 5
    assert magasin.sante(T0)["envois_derniere_heure"] == 5


# ----- sécurité 2 : échéance totale -----

class RelaisLent:
    """Serveur brut qui envoie sa réponse un octet à la fois (en-têtes ou corps), jusqu'à l'arrêt."""

    def __init__(self, phase: str) -> None:
        self.phase = phase
        self.stop = threading.Event()
        self.ecoute = socket.socket()
        self.ecoute.bind(("127.0.0.1", 0))
        self.ecoute.listen(4)
        self.ecoute.settimeout(0.2)
        self.url = "http://127.0.0.1:%d" % self.ecoute.getsockname()[1]
        self.fil = threading.Thread(target=self._servir, daemon=True)
        self.fil.start()

    def _servir(self) -> None:
        while not self.stop.is_set():
            try:
                c, _ = self.ecoute.accept()
            except OSError:
                continue
            with c:
                self._goutte(c)

    def _goutte(self, c: socket.socket) -> None:
        c.settimeout(2)
        try:
            c.recv(65536)
            if self.phase == "corps":
                c.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: 100000\r\n\r\n")
            else:
                c.sendall(b"HTTP/1.1 200 OK\r\nX-Lent: ")
            while not self.stop.is_set():
                c.sendall(b"a")
                time.sleep(0.05)
        except OSError:
            return

    def fermer(self) -> None:
        self.stop.set()
        self.ecoute.close()
        self.fil.join(5)


@pytest.fixture(params=["corps", "entetes"])
def lent(request: Any) -> Iterator[RelaisLent]:
    r = RelaisLent(request.param)
    try:
        yield r
    finally:
        r.fermer()


def test_echeance_totale_coupe_un_relais_au_goutte_a_goutte(lent: RelaisLent, magasin: ps.MagasinLien) -> None:
    debut = time.monotonic()
    bilan = relever(magasin, lent.url, JETON, CLES_D, T0, delai=1.0, echeance=0.8)
    assert bilan.arret == "reseau"
    assert time.monotonic() - debut < 4.0
    assert not magasin.verrou_reseau.locked()
    mettre_en_file(magasin)
    debut = time.monotonic()
    assert vider(magasin, lent.url, JETON, T0 + 3600, delai=1.0, echeance=0.8).arret == "reseau"
    assert time.monotonic() - debut < 4.0 and len(magasin.file()) == 1


# ----- sécurité 7 : http seulement en essai (voir aussi test_http_local_refuse_hors_essai) -----

def test_https_reste_accepte_sans_essai() -> None:
    assert pc.valider_relais("https://monpc:8443").schema == "https"


# ----- sécurité 8 : clés descendantes distinctes de la clé montante -----

@pytest.mark.parametrize("cles", [
    {KID_D: SECRET_D, KID_M: "autre-secret-0123456789"},
    {KID_D: SECRET_M},
    {KID_D: SECRET_D, "d2": SECRET_M},
    {},
    {KID_D: ""},
    {KID_D: 5},
])
def test_cles_melangees_refusees(relais: FauxRelais, magasin: ps.MagasinLien, cles: Any) -> None:
    relais.lignes = [ev("e1", desc("pc-1"))]
    assert relever(magasin, relais.url, JETON, cles, T0).arret == "cles"
    assert relais.requetes == []


def test_message_signe_avec_la_cle_montante_jamais_accepte(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    relais.lignes = [ev("e1", desc("pc-1", secret=SECRET_M, kid=KID_M))]
    assert relever(magasin, relais.url, JETON, {KID_M: SECRET_M}, T0).arret == "cles"
    bilan = relever(magasin, relais.url, JETON, CLES_D, T0)
    assert bilan.acceptes == () and dict(bilan.rejets) == {"kid": 1}


# ----- sécurité 6 : aucun texte de message dans un repr -----

def test_repr_sans_texte(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    mettre_en_file(magasin)
    entree = magasin.file()[0]
    relais.lignes = [ev("e1", desc("pc-1"))]
    bilan = relever(magasin, relais.url, JETON, CLES_D, T0)
    verdict = pc_link.verifier_descendant(desc("pc-2"), CLES_D, T0)
    reponse = pc.Reponse(200, TEXTE_PRIVE.encode("utf-8"))
    assert len(bilan.acceptes) == 1 and verdict.ok
    for objet in (entree, bilan, verdict, reponse):
        assert TEXTE_PRIVE not in repr(objet) and "priv" not in repr(objet)


# ----- sécurité 3 et 4 : réinitialisation -----

def _casse(dossier: Any) -> ps.MagasinLien:
    (dossier / ps.FICHIER).write_bytes(b"casse")
    return ps.MagasinLien(str(dossier), T0)


@pytest.mark.parametrize("panne", ["replace", "fsync"])
def test_reinitialiser_en_echec_ne_change_rien(tmp_path: Any, monkeypatch: Any, panne: str) -> None:
    m = _casse(tmp_path)

    def echoue(*_a: Any) -> None:
        raise OSError("disque plein")

    monkeypatch.setattr(ps.os, panne, echoue)
    with pytest.raises(ps.MagasinErreur) as e:
        m.reinitialiser(T0 + 5)
    monkeypatch.undo()
    assert e.value.motif == "ecriture"
    assert m.degrade == "illisible" and m.sante(T0) == {"statut": "degrade", "motif": "illisible"}
    assert m.dus(T0) == () and m.file() == ()
    assert os.listdir(tmp_path) == [ps.FICHIER] and (tmp_path / ps.FICHIER).read_bytes() == b"casse"
    assert ps.MagasinLien(str(tmp_path), T0).degrade == "illisible"


def test_reinitialiser_deux_fois_dans_la_meme_seconde(tmp_path: Any) -> None:
    premier = _casse(tmp_path).reinitialiser(T0 + 5)
    (tmp_path / ps.FICHIER).write_bytes(b"casse-bis")
    second = ps.MagasinLien(str(tmp_path), T0).reinitialiser(T0 + 5)
    assert premier != second
    assert (tmp_path / premier).read_bytes() == b"casse" and (tmp_path / second).read_bytes() == b"casse-bis"


# ----- sécurité 5 : entrée ou compteur hors forme = dégradé, pas plantage -----

def _etat_avec(tmp_path: Any, **champs: Any) -> ps.MagasinLien:
    m = ps.MagasinLien(str(tmp_path), T0)
    mettre_en_file(m)
    o = json.loads((tmp_path / ps.FICHIER).read_text(encoding="utf-8"))
    entree = {**o["file"][0], **champs.pop("entree", {})}
    o = {**o, "file": [entree], **champs}
    (tmp_path / ps.FICHIER).write_text(json.dumps(o), encoding="utf-8")
    return ps.MagasinLien(str(tmp_path), T0)


@pytest.mark.parametrize("champs", [
    {"entree": {"x": 1}}, {"entree": {"ts_ms": True}}, {"echecs": True}, {"compteurs": {"ajoutes": True}},
    {"rejets": {"sig": False}},
])
def test_etat_hors_forme_donne_degrade(tmp_path: Any, champs: dict[str, Any]) -> None:
    m = _etat_avec(tmp_path, **champs)
    assert m.degrade == "illisible" and m.file() == () and m.dus(T0) == ()


# ----- sécurité 9 : horloge qui recule -----

def test_horloge_qui_recule_ne_bloque_pas(tmp_path: Any) -> None:
    m = ps.MagasinLien(str(tmp_path), T0)
    for _ in range(31):
        mettre_en_file(m, now=T0)
    for e in m.dus(T0)[:30]:
        m.marquer_envoye(e.id, T0)
    mettre_en_file(m, "etat", now=T0)
    m.marquer_envoye(m.dus(T0 + 900)[-1].id, T0 + 900)
    mettre_en_file(m, "etat", now=T0 - 86400)
    recule = T0 - 86400
    assert m.sante(recule)["envois_derniere_heure"] == 0
    assert sorted(e.type for e in m.dus(recule)) == ["etat", "message"]
    m.echec(T0, "reseau")
    assert m.peut_essayer(recule)
    assert not m.peut_essayer(T0 + 30)
