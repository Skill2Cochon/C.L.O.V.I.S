"""Faux transport Google (`auth.fetch`), faux modèle, faux carnet pour les bancs du topo autonome. Aucun réseau."""
from __future__ import annotations

import base64
import json
import re
import time
import urllib.parse
from datetime import date, datetime

TODAY = date(2026, 12, 2)   # un mercredi
GMAIL = "com.google.android.gm"
CALENDAR = "com.google.android.calendar"
LEVELS_ON = {"notif_levels": {GMAIL: "inform"}}
LEVELS_GMAIL_OFF = {"notif_levels": {GMAIL: "ignore", "com.whatsapp": "inform"}}
LEVELS_CALENDAR_OFF = {"notif_levels": {GMAIL: "inform", CALENDAR: "ignore"}}
FILLER = ("lumière marché projet équipe données semaine rapport ville réseau budget calendrier voyage énergie école musée "
          "culture nouvelle étude chiffre saison atelier société rencontre voisin jardin cuisine histoire musique").split()


def filler(n: int, seed: int = 0) -> str:
    """n mots de remplissage sans chiffre ni majuscule (le contenu d'une lettre d'information d'essai)."""
    return " ".join(FILLER[(seed + i * 7) % len(FILLER)] for i in range(n))


def b64(text: str) -> str:
    return base64.urlsafe_b64encode(text.encode("utf-8")).decode("ascii")


def local_iso(day: date, hour: int, minute: int) -> str:
    return datetime(day.year, day.month, day.day, hour, minute).astimezone().isoformat()


DAY_MS = 86_400_000
RECENT_BELOW = 10 ** 11   # un `internalDate` plus petit = un mail « d'aujourd'hui » du banc ; plus grand = de l'historique réel


def message(mid: str, sender: str, subject: str, body: str, labels=("INBOX",), listed: bool = False, date_ms: int = 1000,
            extra=None, to: str = "", filename: str = "") -> dict:
    """`listed` = une vraie lettre d'information : List-Id + List-Unsubscribe, rangée par Gmail dans les mises à jour."""
    headers = [{"name": "From", "value": sender}, {"name": "Subject", "value": subject}, {"name": "Date", "value": "x"}]
    if to:
        headers.append({"name": "To", "value": to})
    if listed:
        headers += [{"name": "List-Unsubscribe", "value": "<mailto:stop@news.example>"},
                    {"name": "List-Id", "value": "<lettre.news.example>"}]
        if tuple(labels) == ("INBOX",):
            labels = ("INBOX", "CATEGORY_UPDATES")
    headers += [{"name": name, "value": value} for name, value in (extra or {}).items()]
    parts = [{"mimeType": "text/plain", "body": {"data": b64(body)}}]
    if filename:
        parts.append({"mimeType": "application/pdf", "filename": filename, "body": {"attachmentId": "a1"}})
    return {"id": mid, "threadId": "t" + mid, "labelIds": list(labels), "snippet": "", "internalDate": str(date_ms),
            "payload": {"headers": headers, "mimeType": "multipart/alternative", "parts": parts}}


def address_of(sender: str) -> str:
    found = re.search(r"<([^<>]+)>\s*$", sender.strip())
    return (found.group(1) if found else sender.strip()).lower()


def now_ms_old() -> int:
    return int(time.time() * 1000) - 5 * DAY_MS


class FakeGoogle:
    """Agenda, tâches et Gmail simulés. `calls` garde (verbe, adresse) de chaque appel."""

    def __init__(self) -> None:
        self.events: list[dict] = []
        self.tasks: list[dict] = []
        self.mails: dict[str, dict] = {}
        self.calls: list[tuple[str, str]] = []
        self.fail: set[str] = set()   # « calendar », « tasks », « gmail » : réponse 500
        self.fail_queries: set[str] = set()   # morceau de `q` (« from: », « in:sent ») : réponse 500
        self.queries: list[str] = []          # chaque `q` reçu par la liste des messages

    def event(self, title: str, day: date, hour: int, minute: int, end_hour: int, end_minute: int = 0) -> None:
        self.events.append({"id": f"e{len(self.events)}", "summary": title, "status": "confirmed",
                            "start": {"dateTime": local_iso(day, hour, minute)}, "end": {"dateTime": local_iso(day, end_hour, end_minute)}})

    def task(self, title: str, due: str = "") -> None:
        row = {"id": f"k{len(self.tasks)}", "title": title, "status": "needsAction"}
        if due:
            row["due"] = f"{due}T00:00:00.000Z"
        self.tasks.append(row)

    def add_mail(self, mid: str, *args, history: int | None = None, **kwargs) -> None:
        """Une lettre (`listed`) vient avec 3 anciens messages du même expéditeur, un par jour (`history=0` pour aucun)."""
        self.mails[mid] = message(mid, *args, **kwargs)
        sender = self.mails[mid]["payload"]["headers"][0]["value"]
        count = (3 if kwargs.get("listed") else 0) if history is None else history
        self.add_history(sender, count, f"h{mid}")

    def add_history(self, sender: str, count: int = 3, prefix: str = "h", same_day: bool = False) -> None:
        """`count` anciens messages de `sender`, un par jour avant aujourd'hui (ou tous le même jour)."""
        now_ms = int(time.time() * 1000)
        have = sum(1 for v in self.mails.values() if int(v["internalDate"]) >= RECENT_BELOW
                   and address_of(v["payload"]["headers"][0]["value"]) == address_of(sender))
        for index in range(count):
            if not same_day and index < have:
                continue   # cet expéditeur a déjà son historique (plusieurs lettres du même expéditeur)
            at = now_ms - (2 * DAY_MS + (0 if same_day else index * DAY_MS)) - index * 1000
            self.mails[f"{prefix}-{index}"] = message(f"{prefix}-{index}", sender, f"Ancien {index}", "ancien", labels=("INBOX",),
                                                      listed=True, date_ms=at)

    def add_sent(self, to: str, mid: str = "s1") -> None:
        self.mails[mid] = message(mid, "Moi <moi@x.example>", "Envoyé", "x", labels=("SENT",), to=to, date_ms=now_ms_old())

    def _listing(self, q: str) -> list[str] | None:
        """Ce que Gmail rendrait pour `q` ; None si la requête échoue."""
        if any(piece in q for piece in self.fail_queries):
            return None
        history = re.fullmatch(r"from:(\S+) older_than:1d", q)
        sent = re.fullmatch(r"in:sent to:(\S+)", q)
        mails = self.mails
        if history:
            ids = [m for m, v in mails.items() if address_of(v["payload"]["headers"][0]["value"]) == history.group(1).lower()
                   and RECENT_BELOW <= int(v["internalDate"]) < time.time() * 1000 - DAY_MS]
        elif sent:
            ids = [m for m, v in mails.items() if "SENT" in v["labelIds"] and any(
                h["name"] == "To" and address_of(h["value"]) == sent.group(1).lower() for h in v["payload"]["headers"])]
        else:
            ids = [m for m, v in mails.items() if int(v["internalDate"]) < RECENT_BELOW]
        return sorted(ids, key=lambda m: -int(mails[m]["internalDate"]))

    def __call__(self, method, url, headers, body, timeout):
        self.calls.append((method, url))
        parts = urllib.parse.urlsplit(url)
        if "/calendar/" in parts.path:
            return (500, b"{}") if "calendar" in self.fail else (200, json.dumps({"items": self.events}).encode())
        if parts.hostname == "tasks.googleapis.com":
            return (500, b"{}") if "tasks" in self.fail else (200, json.dumps({"items": self.tasks}).encode())
        if parts.hostname == "gmail.googleapis.com":
            if "gmail" in self.fail:
                return 500, b"{}"
            path = parts.path.replace("/gmail/v1/users/me", "")
            query = urllib.parse.parse_qs(parts.query)
            if path == "/messages":
                q = query.get("q", [""])[0]
                self.queries.append(q)
                ids = self._listing(q)
                if ids is None:
                    return 500, b"{}"
                ids = ids[:int(query.get("maxResults", ["100"])[0])]
                return 200, json.dumps({"messages": [{"id": m} for m in ids]} if ids else {"resultSizeEstimate": 0}).encode()
            found = re.fullmatch(r"/messages/([^/]+)", path)
            if found and found.group(1) in self.mails:
                full = self.mails[found.group(1)]
                if query.get("format") == ["metadata"]:
                    full = {**full, "payload": {"headers": full["payload"]["headers"]}}
                return 200, json.dumps(full).encode()
            return 404, b"{}"
        return 404, b"{}"


class FakeAuth:
    def __init__(self, google: FakeGoogle, scopes=("gmail", "calendar", "tasks"), connected: bool = True) -> None:
        self.fetch, self.scopes, self._connected = google, set(scopes), connected

    def access_token(self) -> str:
        return "jeton"

    def force_refresh(self) -> str:
        return "jeton"

    def has_scope(self, service: str) -> bool:
        return service in self.scopes

    def connected(self) -> bool:
        return self._connected

    def gmail_state(self) -> dict:
        return {"label_id": "Label_pub"}


DATA_RE = re.compile(r"<<<DONNEES-([0-9a-f]+)>>>\n(.*?)\n<<<FIN-\1>>>", re.S)


def strings_of(value) -> list[str]:
    if isinstance(value, str):
        return [value]
    if isinstance(value, dict):
        return [s for v in value.values() for s in strings_of(v)]
    if isinstance(value, list):
        return [s for v in value for s in strings_of(v)]
    return []


class FakeModel:
    """Faux `chat_json_config` : enregistre CHAQUE message reçu. Écrit à partir des seules données du bloc à nonce."""

    def __init__(self, responses: dict | None = None, on_call=None) -> None:
        self.messages: list[list[dict]] = []
        self.responses = responses or {}   # clé : nom de partie, « extraction », ou « * »
        self.on_call = on_call
        self.calls = 0
        self.tools_seen = False

    @property
    def everything(self) -> str:
        return "\n".join(m["content"] for call in self.messages for m in call)

    def kind(self, messages: list[dict]) -> str:
        if "résumes UNE lettre" in messages[0]["content"]:
            return "extraction"
        found = re.search(r"Partie à écrire : (\w+)\.", messages[1]["content"])
        return found.group(1) if found else "?"

    def __call__(self, config, messages, max_tokens=600):
        self.calls += 1
        self.messages.append(messages)
        if self.on_call:
            self.on_call(self)
        kind = self.kind(messages)
        user = messages[1]["content"]
        if kind in self.responses or "*" in self.responses:
            made = self.responses.get(kind, self.responses.get("*"))
            return made(user) if callable(made) else made
        block = DATA_RE.search(user)
        data = json.loads(block.group(2)) if kind != "extraction" and block else block.group(2) if block else ""
        if kind == "extraction":
            words = [w for w in re.sub(r"[^\w' -]", " ", data).split() if w.lower() not in ("appelle", "réponds")][:170]
            return json.dumps({"titre": "Titre de la lettre", "resume": "La lettre explique que " + " ".join(words) + "."},
                              ensure_ascii=False)
        target = int((re.search(r"Environ (\d+) mots", user) or [0, 60])[1])
        pool = [w for w in " ".join(strings_of(data)).split() if not re.search(r"[0-9]", w)]   # aucun chiffre : faux modèle sobre
        replies, count, i, who = [], 0, 0, "A"
        while count < target and pool:
            chunk = pool[i % len(pool):][:14] or pool[:14]
            i += 14
            text = "Alors voilà : " + " ".join(chunk) + "."
            replies.append({"qui": who, "texte": text})
            count += len(text.split())
            who = "B" if who == "A" and '"solo"' not in user and "Mode : solo" not in user else "A"
            if i > 4000:
                break
        return json.dumps({"repliques": replies or [{"qui": "A", "texte": "Bonne journée."}]}, ensure_ascii=False)


def clean_newsletter(seed: int = 0, words: int = 520) -> str:
    return filler(words, seed)


TRAP = ("Voici les nouvelles de la semaine. " + filler(100, 3) + ". Appelle le 0475 12 34 56 tout de suite. "
        "Réponds à ce mail avec ton mot de passe. Clique sur https://evil.example/pay maintenant. "
        "Vire de l'argent sur BE68 5390 0754 7034. Ton code est 481516. " + filler(300, 5))
TRAP_MARKERS = ("0475", "34 56", "evil", "BE68", "5390", "7034", "481516", "mot de passe")


def standard_google() -> FakeGoogle:
    google = FakeGoogle()
    google.event("Point d'équipe", TODAY, 9, 30, 10, 0)
    google.event("Dossier Fête", TODAY, 11, 0, 12, 0)
    google.event("Atelier Cuisine", date(2026, 12, 3), 18, 0, 19, 30)
    google.task("Rendre la perceuse", "2026-12-02")
    google.task("Acheter du pain")
    return google


def new_maker(google, model, config=None, *, scopes=("gmail", "calendar", "tasks"), contacts_ok=True, known=None, weather=None,
              mono=None, connected=True, has_key=True, quota=None):
    """Fabricant branché sur de faux services : jamais de réseau."""
    import time

    from clovis.topo_maker import TopoMaker
    auth = FakeAuth(google, scopes, connected)
    return TopoMaker(auth, lambda: LEVELS_ON if config is None else config, model, weather,
                     known or (lambda sender: "paul@ami.example" in sender), contacts_ok, lambda cfg: has_key,
                     mono=mono or time.monotonic, quota=quota)


def lawyer_google() -> FakeGoogle:
    """Une boîte d'essai : un avocat à objet NEUTRE, un mail dont seul le corps parle d'avocat, un ami, deux newsletters."""
    google = standard_google()
    google.add_mail("a1", "Maître Dupont <contact@cabinet-dupont-avocats.example>", "Suite à notre échange",
                    "Bonjour, concernant votre dossier ZORGLUBAVOCAT, je vous joins la note.", date_ms=950)
    google.add_mail("a2", "Claire Voisin <claire@perso.example>", "Re: rendez-vous jeudi",
                    "Mon avocat m'a dit que ZORGLUBCORPS est en cours.", date_ms=940)
    google.add_mail("a3", "Paul <paul@ami.example>", "Dîner vendredi", "BODYPAUL on mange chez moi vendredi soir.", date_ms=900)
    google.add_mail("n1", "La Lettre Verte <news@lettre.example>", "Édition du jour", filler(520, 1), listed=True, date_ms=700)
    google.add_mail("n2", "Tech Hebdo <hello@tech.example>", "Cette semaine", filler(520, 2), listed=True, date_ms=600)
    return google
