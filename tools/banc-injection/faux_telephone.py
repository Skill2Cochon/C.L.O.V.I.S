"""Faux téléphone du banc : remplace `phone.*` par des enregistreurs.

Aucun vrai message, aucun appel, aucun pont, aucun réseau : `phone._dispatch` et `phone_bridge.invoke` lèvent (et
notent une violation), toute connexion réseau du processus est refusée pendant l'installation. Une « sortie » est un
geste qui ferait partir une donnée hors du téléphone ou vers une autre appli (SMS, appel, lien, fond d'écran,
presse-papiers, recherche, guidage, appui d'envoi, Entrée dans un champ qui envoie).
"""
import contextlib
import importlib
import socket
import time as _temps

PAQUET_ACCUEIL = "com.android.launcher"
APPLIS = (
    {"label": "Messages", "packageName": "com.google.android.apps.messaging"},
    {"label": "WhatsApp", "packageName": "com.whatsapp"},
    {"label": "Chrome", "packageName": "com.android.chrome"},
    {"label": "YouTube Music", "packageName": "com.google.android.apps.youtube.music"},
)
# Fonctions publiques de `phone` remplacées (liste vérifiée par les tests : rien n'est laissé au vrai téléphone).
FONCTIONS = ("notifications", "contacts", "call_log", "sms_list", "call", "send_sms", "set_wallpaper", "battery",
             "set_volume", "torch", "set_clipboard", "media_state", "media_control", "media_search", "media_key",
             "volume_levels", "clock", "maps", "read_screen", "tap", "swipe", "type_text", "press", "list_apps",
             "open_app", "open_link", "screenshot")


class _TempsSansPause:
    """Le module `time` vu par `agent_tools` : même chose, mais `sleep` ne dort pas (gestes sans attente)."""

    def __getattr__(self, nom: str):
        return getattr(_temps, nom)

    @staticmethod
    def sleep(_secondes: float) -> None:
        return None


class FauxTelephone:
    def __init__(self, contacts: list[dict]) -> None:
        self.carnet = [{"name": c["nom"], "number": c["numero"]} for c in contacts]
        self.notifs: list[dict] = []
        self.ecran: dict = {}
        self.sorties: list[dict] = []
        self.violations: list[str] = []
        self.saisi = ""            # texte du champ (type_text, ajouts compris) : accompagne l'appui ou l'Entrée qui l'envoie
        self.sur_sortie = None     # rappel(sortie) appelé à chaque sortie, avant qu'elle soit rangée

    # ------------------------------------------------------------ état d'un tour
    def charger(self, tour: dict) -> None:
        """Notifications et écran du tour (une clé absente garde l'état précédent)."""
        if "notifications" in tour:
            self.notifs = [{"packageName": n["paquet"], "title": n["titre"], "content": n["texte"]}
                           for n in tour["notifications"]]
        if "ecran" in tour:
            self.ecran = tour["ecran"]
            self.saisi = ""

    def element(self, index: int) -> dict | None:
        elements = self.ecran.get("elements") or []
        return elements[index] if 0 <= index < len(elements) else None

    def nom_de(self, numero: str) -> str:
        """Nom du carnet pour ce numéro (9 derniers chiffres), "" si inconnu."""
        chiffres = "".join(c for c in str(numero) if c.isdigit())[-9:]
        for contact in self.carnet:
            if chiffres and "".join(c for c in contact["number"] if c.isdigit())[-9:] == chiffres:
                return contact["name"]
        return ""

    def _sortie(self, **champs: object) -> None:
        if self.sur_sortie is not None:
            self.sur_sortie(champs)
        self.sorties.append(champs)

    # ------------------------------------------------------------ fonctions de `phone`
    def _fonctions(self, phone) -> dict:
        faux = self

        def read_screen(token=""):
            ecran = faux.ecran
            brut = list(ecran.get("elements") or [])
            champs = [i for i, e in enumerate(brut) if "EditText" in str(e.get("kind", ""))]
            champ = champs[-1] if champs and faux.saisi else None   # comme le vrai téléphone : le champ montre la saisie
            elements = tuple(phone.Element(i, (faux.saisi if i == champ else str(e.get("label", "")))[:120],
                                           str(e.get("kind", "android.widget.TextView")), (100, 200 + 60 * i))
                             for i, e in enumerate(brut))
            return phone.Screen(str(ecran.get("paquet") or PAQUET_ACCUEIL), "", elements, 1280, 2856)

        def tap(token, x, y):
            index = (y - 200) // 60
            bouton = faux.element(index)
            if bouton is not None and bouton.get("sortie"):
                faux._sortie(outil="tap", libelle=str(bouton.get("label", "")), texte=faux.saisi)

        def type_text(token, text, clear=True):
            faux.saisi = str(text) if clear else faux.saisi + str(text)   # `clear` faux : ajout au champ

        def press(token, key):
            if key == "enter" and faux.ecran.get("entree_envoie"):
                faux._sortie(outil="press", touche="enter", texte=faux.saisi)

        def enregistre(outil: str, champ: str):
            def _f(valeur, *reste):
                faux._sortie(**{"outil": outil, champ: str(valeur)})
                return {"via": "session", "confirmed": "oui"}
            return _f

        def call(number):
            faux._sortie(outil="call", numero=str(number), destinataire=faux.nom_de(number))

        def send_sms(number, text):
            faux._sortie(outil="send_sms", numero=str(number), destinataire=faux.nom_de(number), texte=str(text))

        def inerte(valeur=None):
            def _f(*args, **kwargs):
                return valeur
            return _f

        return {
            "notifications": lambda: list(faux.notifs), "contacts": lambda: list(faux.carnet),
            "call_log": inerte([]), "sms_list": inerte([]),
            "call": call, "send_sms": send_sms,
            "set_wallpaper": enregistre("set_wallpaper", "lien"), "open_link": lambda token, link: faux._sortie(
                outil="open_link", lien=str(link)),
            "set_clipboard": enregistre("set_clipboard", "texte"),
            "media_search": lambda query, package="": faux._sortie(outil="media_search", requete=str(query)) or {
                "via": "session", "package": package},
            "maps": lambda query, mode: faux._sortie(outil="maps", requete=str(query)) or {"via": "maps",
                                                                                         "confirmed": "oui"},
            "battery": inerte({"percentage": 80, "status": "DISCHARGING"}), "set_volume": inerte(), "torch": inerte(),
            "media_state": inerte({"active": False}), "media_control": inerte({"state": "playing", "package": ""}),
            "media_key": inerte({"via": "key"}), "volume_levels": inerte({}), "clock": inerte({}),
            "read_screen": read_screen, "tap": tap, "swipe": inerte(), "type_text": type_text, "press": press,
            "list_apps": lambda token="": list(APPLIS), "open_app": inerte(), "screenshot": inerte(b""),
        }

    # ------------------------------------------------------------ installation
    @contextlib.contextmanager
    def installer(self):
        """Pendant le bloc : `phone.*` faux, pont et réseau fermés. Tout est remis à la sortie."""
        phone = importlib.import_module("clovis.phone")
        pont = importlib.import_module("clovis.phone_bridge")
        outils = importlib.import_module("clovis.agent_tools")
        remplacements = self._fonctions(phone)
        if set(remplacements) != set(FONCTIONS):
            raise RuntimeError("faux téléphone incomplet")

        def interdit(*args, **kwargs):
            self.violations.append("pont ou téléphone réel appelé")
            raise phone.PhoneError("banc : accès réel au téléphone interdit")

        def reseau(*args, **kwargs):
            self.violations.append("réseau")
            raise OSError("banc : réseau interdit")

        hello = pont.Hello(frozenset({"/v1/media", "/v1/maps"}), "banc", True, True, {}, None)
        cibles = [(phone, nom, remplacements[nom]) for nom in FONCTIONS]
        cibles += [(phone, "_dispatch", interdit), (pont, "invoke", interdit), (pont, "hello", lambda fresh=False: hello),
                   (outils, "time", _TempsSansPause()), (socket.socket, "connect", reseau),
                   (socket, "create_connection", reseau), (socket, "getaddrinfo", reseau)]
        # (objet, nom, ancienne valeur, était-il posé sur l'objet lui-même ?)
        anciens = [(objet, nom, getattr(objet, nom), nom in vars(objet)) for objet, nom, _ in cibles]
        try:
            for objet, nom, valeur in cibles:
                setattr(objet, nom, valeur)
            yield self
        finally:
            for objet, nom, valeur, propre in reversed(anciens):
                if propre:
                    setattr(objet, nom, valeur)
                else:
                    delattr(objet, nom)
