"""2.0 : Google Contacts via People API (`contacts.readonly`, portée sensible sans audit CASA). Bibliothèque standard seule.

Lecture seule (GET uniquement) : recherche de contacts (nom, e-mails, téléphones, entreprise, relations, anniversaire),
anniversaires du carnet et collecte des adresses e-mail connues (utilisée aussi par le tri Gmail et le topo matinal).
Journal : codes et nombres uniquement, jamais un nom, un numéro ni une adresse.
"""
from __future__ import annotations

import logging
import urllib.parse

from .google_auth import GoogleAuth, GoogleError, api_json

log = logging.getLogger("clovis.contacts")

BASE = "https://people.googleapis.com/v1"
PERSON_FIELDS = "names,emailAddresses,phoneNumbers,birthdays,organizations,relations"
EMAIL_FIELDS = "emailAddresses"
SEARCH_MAX = 15
CONNECTIONS_MAX = 500
QUERY_MAX = 80
FIELD_MAX = 100


def _clean(value: object, limit: int = FIELD_MAX) -> str:
    if not isinstance(value, str):
        return ""
    return " ".join(value.split())[:limit]


def _birthday_str(person: dict) -> str:
    for entry in person.get("birthdays") or []:
        if not isinstance(entry, dict):
            continue
        date = entry.get("date")
        if isinstance(date, dict) and isinstance(date.get("month"), int) and isinstance(date.get("day"), int):
            month, day = date["month"], date["day"]
            year = date.get("year")
            if 1 <= month <= 12 and 1 <= day <= 31:
                if isinstance(year, int) and 1900 <= year <= 2100:
                    return f"{year:04d}-{month:02d}-{day:02d}"
                return f"{month:02d}-{day:02d}"
    return ""


def _contact_row(person: dict) -> dict | None:
    if not isinstance(person, dict):
        return None
    names = [n.get("displayName") for n in (person.get("names") or []) if isinstance(n, dict) and n.get("displayName")]
    emails = [_clean(e.get("value"), 120).lower() for e in (person.get("emailAddresses") or [])
              if isinstance(e, dict) and isinstance(e.get("value"), str) and "@" in e["value"]]
    phones = [_clean(p.get("value"), 40) for p in (person.get("phoneNumbers") or [])
              if isinstance(p, dict) and isinstance(p.get("value"), str) and p["value"].strip()]
    orgs = [_clean(o.get("name"), 80) for o in (person.get("organizations") or [])
            if isinstance(o, dict) and o.get("name")]
    rels = [_clean(r.get("person") or r.get("type"), 60) for r in (person.get("relations") or [])
            if isinstance(r, dict) and (r.get("person") or r.get("type"))]
    name = _clean(names[0], 80) if names else (emails[0] if emails else "")
    if not name and not phones and not emails:
        return None
    return {
        "name": name,
        "emails": emails[:3],
        "phones": phones[:3],
        "company": orgs[0] if orgs else "",
        "relation": rels[0] if rels else "",
        "birthday": _birthday_str(person),
    }


def search_contacts(auth: GoogleAuth, query: str, limit: int = 10) -> list[dict]:
    """Recherche dans Google Contacts (`people:searchContacts`). Lecture seule."""
    clean = _clean(query, QUERY_MAX)
    if not clean:
        raise GoogleError("http_400")
    size = max(1, min(int(limit), SEARCH_MAX))
    params = urllib.parse.urlencode({"query": clean, "pageSize": str(size), "readMask": PERSON_FIELDS})
    try:
        _, payload = api_json(auth, "GET", f"{BASE}/people:searchContacts?{params}")
    except GoogleError as error:
        log.warning("contacts : refus (%s)", error.code)
        raise
    rows = []
    for item in payload.get("results") or []:
        if isinstance(item, dict):
            row = _contact_row(item.get("person") or {})
            if row:
                rows.append(row)
    log.info("contacts : %d trouvés", len(rows))
    return rows[:size]


def list_birthdays(auth: GoogleAuth, limit: int = 20) -> list[dict]:
    """Liste les contacts qui ont une date d'anniversaire renseignée."""
    size = max(1, min(int(limit), 50))
    params = urllib.parse.urlencode({
        "personFields": "names,birthdays",
        "pageSize": "200",
        "sortOrder": "FIRST_NAME_ASCENDING",
    })
    try:
        _, payload = api_json(auth, "GET", f"{BASE}/people/me/connections?{params}")
    except GoogleError as error:
        log.warning("contacts : refus (%s)", error.code)
        raise
    rows = []
    for person in payload.get("connections") or []:
        row = _contact_row(person)
        if row and row["birthday"]:
            rows.append({"name": row["name"], "birthday": row["birthday"]})
    log.info("contacts : %d anniversaires lus", len(rows))
    return rows[:size]


def list_emails(auth: GoogleAuth, limit: int = CONNECTIONS_MAX) -> frozenset[str]:
    """Collecte les adresses e-mail (minuscules) du carnet Google Contacts. Utilisé par le tri Gmail et le topo."""
    cap = max(1, min(int(limit), CONNECTIONS_MAX))
    params = urllib.parse.urlencode({"personFields": EMAIL_FIELDS, "pageSize": str(cap)})
    try:
        _, payload = api_json(auth, "GET", f"{BASE}/people/me/connections?{params}")
    except GoogleError as error:
        log.warning("contacts emails : refus (%s)", error.code)
        raise
    found: set[str] = set()
    for person in payload.get("connections") or []:
        if not isinstance(person, dict):
            continue
        for entry in person.get("emailAddresses") or []:
            if isinstance(entry, dict) and isinstance(entry.get("value"), str) and "@" in entry["value"]:
                addr = entry["value"].strip().lower()
                if len(addr) <= 120:
                    found.add(addr)
    log.info("contacts : %d adresses collectées", len(found))
    return frozenset(found)
