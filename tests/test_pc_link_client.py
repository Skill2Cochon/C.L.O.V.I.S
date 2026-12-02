"""Lien avec le PC, réseau : faux relais ntfy en http sur 127.0.0.1 (port libre, lancé et arrêté par le test)."""
from __future__ import annotations

import json
import logging
import socket
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Iterator, Optional
from urllib.parse import parse_qs, urlsplit

import pytest

from jarvis import pc_link
from jarvis import pc_link_client as pc
from jarvis import pc_link_store as ps

JETON = "tk_jeton-telephone-synthetique-0123456789"
SECRET_M = "secret-montant-synthetique-0123456789abcdef"
SECRET_D = "secret-descendant-synthetique-0123456789abcd"
KID_M, KID_D = "m1", "d1"
CLES_D = {KID_D: SECRET_D}
T0 = 1794787200.0
TEXTE_PRIVE = "Texte privé du message, à ne jamais journaliser"


class Gestion(BaseHTTPRequestHandler):
    """Gestionnaire du faux relais ; `relais` est posé par une sous-classe propre à chaque relais."""

    relais: "FauxRelais"

    def log_message(self, *_a: Any) -> None:
        return

    def _noter(self, corps: bytes) -> Optional[str]:
        relais = self.relais
        auth = self.headers.get("Authorization")
        relais.requetes.append({"methode": self.command, "chemin": self.path, "auth": auth, "corps": corps})
        if relais.mode == "coupure":
            self.close_connection = True
            self.connection.shutdown(socket.SHUT_RDWR)
            return "fin"
        if auth != "Bearer " + JETON:
            self._repondre(401, b'{"code":40101}')
            return "fin"
        if relais.mode == "redirection" and not self.path.startswith("/ailleurs"):
            self.send_response(302)
            self.send_header("Location", "/ailleurs")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return "fin"
        return None

    def _repondre(self, statut: int, corps: bytes) -> None:
        self.send_response(statut)
        self.send_header("Content-Type", "application/x-ndjson")
        self.send_header("Content-Length", str(len(corps)))
        self.end_headers()
        self.wfile.write(corps)

    def do_POST(self) -> None:
        corps = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        if self._noter(corps):
            return
        self._repondre(self.relais.statut_post, b'{"id":"srv1","event":"message"}\n')

    def do_GET(self) -> None:
        if self._noter(b""):
            return
        self._repondre(200, "".join(l + "\n" for l in self.relais.lignes).encode("utf-8"))


class FauxRelais:
    """Relais ntfy minimal : POST /<sujet>, GET /<sujet>/json?poll=1&since=… en lignes JSON."""

    def __init__(self) -> None:
        self.requetes: list[dict[str, Any]] = []
        self.statut_post = 200
        self.mode: Optional[str] = None
        self.lignes: list[str] = []
        gestion = type("GestionRelais", (Gestion,), {"relais": self})
        self.serveur = ThreadingHTTPServer(("127.0.0.1", 0), gestion)
        self.url = "http://127.0.0.1:%d" % self.serveur.server_address[1]
        self.fil = threading.Thread(target=self.serveur.serve_forever, daemon=True)
        self.fil.start()

    def fermer(self) -> None:
        self.serveur.shutdown()
        self.serveur.server_close()
        self.fil.join(5)


@pytest.fixture
def relais() -> Iterator[FauxRelais]:
    r = FauxRelais()
    try:
        yield r
    finally:
        r.fermer()


@pytest.fixture
def magasin(tmp_path: Any) -> ps.MagasinLien:
    return ps.MagasinLien(str(tmp_path), T0)


def mettre_en_file(m: ps.MagasinLien, type_: str = "message", now: float = T0) -> dict[str, Any]:
    sujet, msg, corps = pc_link.fabriquer_montant(type_=type_, resume=TEXTE_PRIVE, kid=KID_M, secret=SECRET_M, now=now)
    m.ajouter(sujet, msg, corps, now)
    return msg


def desc(id_: str, secret: str = SECRET_D, **over: Any) -> str:
    brut = {"v": 1, "id": id_, "ts": pc_link.ts_depuis_epoch(T0), "kid": KID_D, "sens": "descendant",
            "type": "message", "resume": TEXTE_PRIVE, "priorite": 3, "nonce": "N" * 20, **over}
    return pc_link.serialiser(pc_link.signer(brut, secret))


def ev(id_: str, message: str, event: str = "message", topic: str = "jarvis-descendant") -> str:
    return json.dumps({"id": id_, "time": int(T0), "event": event, "topic": topic, "message": message})


def vider(m: ps.MagasinLien, url: str, jeton: str, now: float, **kw: Any) -> pc.BilanEnvoi:
    """Faux relais en http sur 127.0.0.1 : seul cas où `essai=True` est permis."""
    return pc.vider_file(m, url, jeton, now, essai=True, **kw)


def relever(m: ps.MagasinLien, url: str, jeton: str, cles: Any, now: float, **kw: Any) -> pc.BilanReleve:
    return pc.relever(m, url, jeton, cles, now, kid_montant=KID_M, secret_montant=SECRET_M, essai=True, **kw)


# ----- adresse et jeton -----

@pytest.mark.parametrize("url", ["https://monpc.tail1234.ts.net:8443", "https://monpc:8443/",
                                 "http://127.0.0.1:2586", "http://[::1]:2586", "https://pc"])
def test_adresse_acceptee(url: str) -> None:
    assert pc.valider_relais(url, essai=True).schema in ("http", "https")


@pytest.mark.parametrize("url", [
    "http://192.168.1.5:2586", "http://monpc:8443", "http://localhost:2586", "https://localhost:8443",
    "https://a.localhost", "https://user:mdp@monpc:8443", "https://user@monpc", "https://monpc:8443/ntfy",
    "https://monpc:8443/jarvis-montant", "https://monpc:8443?x=1", "https://monpc:8443/?", "https://monpc#f",
    "ftp://monpc", "http://127.0.0.1.evil.com:2586", "https://monpc:99999", "https://", "", " https://monpc",
    "https://mönpc", None, "https://monpc:8443\\@evil",
])
def test_adresse_refusee(url: Any) -> None:
    with pytest.raises(pc.LienErreur) as e:
        pc.valider_relais(url)
    assert str(e.value) == "adresse"


@pytest.mark.parametrize("url", ["http://127.0.0.1:2586", "http://[::1]:2586"])
def test_http_local_refuse_hors_essai(url: str, magasin: ps.MagasinLien) -> None:
    with pytest.raises(pc.LienErreur):
        pc.valider_relais(url)
    mettre_en_file(magasin)
    assert pc.vider_file(magasin, url, JETON, T0).arret == "adresse"
    assert pc.relever(magasin, url, JETON, CLES_D, T0, kid_montant=KID_M, secret_montant=SECRET_M).arret == "adresse"


@pytest.mark.parametrize("jeton", ["", "jeton", "tk_", "tk_a b", "Bearer tk_x", "tk_x\n", "tk_é", None])
def test_jeton_refuse(jeton: Any) -> None:
    with pytest.raises(pc.LienErreur):
        pc.valider_jeton(jeton)


def test_adresse_invalide_aucun_envoi(magasin: ps.MagasinLien) -> None:
    mettre_en_file(magasin)
    assert vider(magasin, "http://localhost:1", JETON, T0).arret == "adresse"
    assert vider(magasin, "http://127.0.0.1:1", "mauvais", T0).arret == "jeton"
    assert len(magasin.file()) == 1


# ----- publication -----

def test_publication_reussie_bearer_et_corps(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    msg = mettre_en_file(magasin)
    etat = mettre_en_file(magasin, "etat")
    bilan = vider(magasin, relais.url, JETON, T0)
    assert (bilan.envoyes, bilan.gardes, bilan.arret) == (2, 0, None)
    chemins = [r["chemin"] for r in relais.requetes]
    assert chemins == ["/jarvis-montant", "/jarvis-etat"]
    assert all(r["auth"] == "Bearer " + JETON for r in relais.requetes)
    assert json.loads(relais.requetes[0]["corps"]) == msg
    assert json.loads(relais.requetes[1]["corps"])["id"] == etat["id"]
    assert all(JETON not in c for c in chemins)
    assert pc_link.verifier_descendant(relais.requetes[0]["corps"].decode(), {KID_M: SECRET_M}, T0).motif == "sens"


def test_401_arret_et_jeton_refuse(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    for _ in range(3):
        mettre_en_file(magasin)
    bilan = vider(magasin, relais.url, "tk_mauvais", T0)
    assert bilan.arret == "jeton_refuse" and bilan.gardes == 3 and len(relais.requetes) == 1
    assert magasin.sante(T0)["statut"] == "jeton_refuse"
    assert vider(magasin, relais.url, JETON, T0).envoyes == 0
    assert relever(magasin, relais.url, JETON, CLES_D, T0, ignorer_attente=True).arret == "jeton_refuse"
    assert len(relais.requetes) == 1


@pytest.mark.parametrize("statut", [400, 413])
def test_400_413_jete_avec_motif(relais: FauxRelais, magasin: ps.MagasinLien, statut: int) -> None:
    mettre_en_file(magasin)
    mettre_en_file(magasin)
    relais.statut_post = statut
    bilan = vider(magasin, relais.url, JETON, T0)
    assert (bilan.jetes, bilan.gardes) == (2, 0)
    assert magasin.sante(T0)["compteurs"]["jetes_http_%d" % statut] == 2


def test_coupure_reseau_garde_et_attend(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    mettre_en_file(magasin)
    relais.mode = "coupure"
    bilan = vider(magasin, relais.url, JETON, T0, delai=5.0)
    assert bilan.arret == "reseau" and bilan.gardes == 1
    assert magasin.sante(T0)["prochain_essai"] == T0 + 60
    relais.mode = None
    assert vider(magasin, relais.url, JETON, T0 + 30).envoyes == 0
    assert vider(magasin, relais.url, JETON, T0 + 60).envoyes == 1
    assert magasin.sante(T0)["echecs"] == 0


def test_relais_eteint(magasin: ps.MagasinLien) -> None:
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    mettre_en_file(magasin)
    bilan = vider(magasin, "http://127.0.0.1:%d" % port, JETON, T0, delai=5.0)
    assert bilan.arret == "reseau" and bilan.gardes == 1


def test_500_garde_et_attend(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    mettre_en_file(magasin)
    relais.statut_post = 503
    bilan = vider(magasin, relais.url, JETON, T0)
    assert bilan.arret == "http_503" and bilan.gardes == 1 and not magasin.peut_essayer(T0 + 1)


def test_redirection_non_suivie(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    mettre_en_file(magasin)
    relais.mode = "redirection"
    assert vider(magasin, relais.url, JETON, T0).arret == "redirection"
    assert relever(magasin, relais.url, JETON, CLES_D, T0, ignorer_attente=True).arret == "redirection"
    assert len(magasin.file()) == 1
    assert not any(r["chemin"].startswith("/ailleurs") for r in relais.requetes)


# ----- relève -----

def test_releve_complete(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    relais.lignes = [
        json.dumps({"id": "open1", "time": int(T0), "event": "open", "topic": "jarvis-descendant"}),
        json.dumps({"id": "ka1", "time": int(T0), "event": "keepalive", "topic": "jarvis-descendant"}),
        ev("e1", desc("pc-ok")),
        ev("e2", desc("pc-sig", secret=SECRET_M)),
        ev("e3", desc("pc-sens", sens="montant")),
        ev("e4", desc("pc-vieux", ts=pc_link.ts_depuis_epoch(T0 - 49 * 3600))),
        ev("e5", desc("pc-ok")),
        ev("e6", desc("pc-type", type="demande")),
        ev("e7", desc("pc-sujet"), topic="jarvis-montant"),
        ev("e8", desc("pc-kid", kid="d9")),
        "pas du json",
        ev("e9", "{casse"),
    ]
    bilan = relever(magasin, relais.url, JETON, CLES_D, T0)
    assert [m["id"] for m in bilan.acceptes] == ["pc-ok"]
    assert bilan.acceptes[0]["resume"] == TEXTE_PRIVE
    assert dict(bilan.rejets) == {"signature": 1, "sens": 1, "age": 1, "rejeu": 1, "type": 1, "sujet": 1,
                                  "kid": 1, "evenement": 1, "json": 1}
    q = parse_qs(urlsplit(relais.requetes[0]["chemin"]).query)
    assert urlsplit(relais.requetes[0]["chemin"]).path == "/jarvis-descendant/json"
    assert q == {"poll": ["1"], "since": [str(int(T0))]}
    assert relais.requetes[0]["auth"] == "Bearer " + JETON
    assert magasin.since() == "e9"
    assert magasin.sante(T0)["rejets"]["signature"] == 1


def test_curseur_avance_et_rejeu_entre_deux_releves(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    relais.lignes = [ev("a1", desc("pc-1")), ev("a2", desc("pc-2"))]
    assert len(relever(magasin, relais.url, JETON, CLES_D, T0).acceptes) == 2
    relais.lignes = [ev("a2", desc("pc-2")), ev("a3", desc("pc-3"))]
    bilan = relever(magasin, relais.url, JETON, CLES_D, T0 + 600)
    assert [m["id"] for m in bilan.acceptes] == ["pc-3"] and bilan.rejets == {"rejeu": 1}
    assert parse_qs(urlsplit(relais.requetes[1]["chemin"]).query)["since"] == ["a2"]
    assert magasin.since() == "a3"


def test_releve_vide_ne_bouge_pas_le_curseur(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    relais.lignes = [json.dumps({"id": "k", "time": 1, "event": "keepalive"})]
    bilan = relever(magasin, relais.url, JETON, CLES_D, T0)
    assert bilan.acceptes == () and magasin.since() == str(int(T0))


def test_releve_reponse_tronquee(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    relais.lignes = [ev("b%d" % i, desc("pc-%d" % i)) for i in range(5)]
    taille = len(relais.lignes[0].encode()) + 1
    bilan = relever(magasin, relais.url, JETON, CLES_D, T0, max_octets=taille * 2 + 10)
    assert bilan.arret == "tronque" and len(bilan.acceptes) == 2 and magasin.since() == "b1"


def test_releve_respecte_l_attente_sauf_ouverture(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    magasin.echec(T0, "reseau")
    assert relever(magasin, relais.url, JETON, CLES_D, T0 + 1).arret == "attente"
    assert relais.requetes == []
    relais.lignes = [ev("c1", desc("pc-c"))]
    assert len(relever(magasin, relais.url, JETON, CLES_D, T0 + 1, ignorer_attente=True).acceptes) == 1


def test_releve_401(relais: FauxRelais, magasin: ps.MagasinLien) -> None:
    assert relever(magasin, relais.url, "tk_autre", CLES_D, T0).arret == "jeton_refuse"
    assert magasin.sante(T0)["statut"] == "jeton_refuse"


# ----- aucun secret ni texte dans les journaux -----

def test_journaux_sans_secret_ni_texte(relais: FauxRelais, magasin: ps.MagasinLien, caplog: Any) -> None:
    caplog.set_level(logging.DEBUG)
    mettre_en_file(magasin)
    vider(magasin, relais.url, JETON, T0)
    relais.lignes = [ev("d1", desc("pc-d")), ev("d2", desc("pc-x", secret=SECRET_M))]
    relever(magasin, relais.url, JETON, CLES_D, T0)
    relais.mode = "coupure"
    mettre_en_file(magasin)
    vider(magasin, relais.url, JETON, T0)
    relais.mode = None
    vider(magasin, relais.url, "tk_autre-jeton-0000", T0 + 7200)
    relever(magasin, "http://localhost:1", JETON, CLES_D, T0)
    assert caplog.records, "les journaux doivent avoir été produits"
    texte = caplog.text + "".join(str(r.args) for r in caplog.records)
    for interdit in (JETON, "tk_autre-jeton-0000", SECRET_M, SECRET_D, TEXTE_PRIVE, "privé", "pc-d", relais.url):
        assert interdit not in texte
    etat = json.dumps(magasin.sante(T0), ensure_ascii=False)
    for interdit in (JETON, SECRET_M, SECRET_D, TEXTE_PRIVE):
        assert interdit not in etat
