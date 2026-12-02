"""Topo autonome A : lecture Gmail de 24 h, GET seulement, classement, plafonds. Faux transport, aucun réseau."""
from __future__ import annotations

from jarvis import gmail, topo_mail
from tests.topo_auto_harness import FakeAuth, FakeGoogle, filler


def known(sender: str) -> bool:
    return "paul@ami.example" in sender


def build() -> tuple[FakeGoogle, FakeAuth]:
    google = FakeGoogle()
    google.add_mail("m1", "Paul <paul@ami.example>", "Dîner vendredi", "On mange chez moi vendredi soir.", date_ms=900)
    google.add_mail("m2", "Marie Curie <marie@labo.example>", "Rapport", "Le rapport est prêt.", date_ms=800)
    google.add_mail("m3", "La Lettre <news@lettre.example>", "Édition du jour", filler(200), listed=True, date_ms=700)
    google.add_mail("m4", "Paul <paul@ami.example>", "Lien de la liste", "Salut", listed=True, date_ms=600)   # carnet + List-Unsubscribe
    google.add_mail("m5", "Boutique <vente@shop.example>", "Votre facture 123", "Merci", date_ms=500)
    google.add_mail("m6", "Moi <moi@x.example>", "Envoyé", "x", labels=("SENT",), date_ms=400)
    google.add_mail("m7", "Promo <promo@shop.example>", "Soldes", "x", labels=("INBOX", "CATEGORY_PROMOTIONS"), date_ms=300)
    google.add_mail("m8", "Pub <pub@shop.example>", "Offre", filler(50), labels=("Label_pub",), listed=True, date_ms=200)
    google.add_mail("m9", "Notif <n@app.example>", "Alerte", "x", labels=("INBOX", "CATEGORY_UPDATES"), date_ms=100)
    return google, FakeAuth(google)


def test_only_get_is_ever_used_and_never_sync_or_modify():
    google, auth = build()
    batch = topo_mail.read_mails(auth, known, contacts_ok=True)
    assert batch.error == "" and google.calls
    assert {verb for verb, _ in google.calls} == {"GET"}
    assert not any(part in url for _, url in google.calls for part in ("/modify", "/history", "/labels", "/profile"))
    assert all(url.startswith("https://gmail.googleapis.com/gmail/v1/users/me/messages") for _, url in google.calls)


def test_module_source_has_no_other_verb():
    source = open(topo_mail.__file__, encoding="utf-8").read()
    for verb in ("POST", "PUT", "PATCH", "DELETE"):
        assert verb not in source
    assert "sync(" not in source and "gmail.sync" not in source.replace("jamais `gmail.sync`", "").replace("`gmail.sync`", "")


def test_classification_personal_newsletter_and_exclusions():
    google, auth = build()
    batch = topo_mail.read_mails(auth, known, contacts_ok=True)
    assert [m.id for m in batch.personal] == ["m1", "m2", "m4"]   # carnet + List-Unsubscribe : reste une personne
    assert [m.id for m in batch.newsletters] == ["m3", "m8"]      # INBOX et libellé « Jarvis/Publicité »
    # reçu, envoyé, promotion sans en-tête de liste, notification : écartés
    seen = {m.id for m in batch.personal + batch.newsletters}
    assert not seen & {"m5", "m6", "m7", "m9"}


def test_body_is_read_locally_for_the_kept_mails_only():
    google, auth = build()
    batch = topo_mail.read_mails(auth, known, contacts_ok=True)
    assert batch.personal[0].body == "On mange chez moi vendredi soir."
    full = [url for _, url in google.calls if "format=full" in url]
    assert len(full) == len(batch.personal) + len(batch.newsletters)
    assert not any("m5" in url or "m6" in url or "m7" in url for url in full)


def test_without_an_address_book_there_is_no_newsletter():
    google, auth = build()
    batch = topo_mail.read_mails(auth, lambda sender: False, contacts_ok=False)
    assert batch.newsletters == ()
    assert "m3" not in {m.id for m in batch.personal} and "m8" not in {m.id for m in batch.personal}


def test_html_only_mail_is_cleaned_to_text():
    google, auth = build()
    google.mails["m2"]["payload"]["parts"] = [{"mimeType": "text/html", "body": {
        "data": __import__("base64").urlsafe_b64encode("<p>Bonjour <b>Paul</b></p><script>x()</script>".encode()).decode()}}]
    batch = topo_mail.read_mails(auth, known, contacts_ok=True)
    body = next(m.body for m in batch.personal if m.id == "m2")
    assert body == "Bonjour Paul"


def test_plafonds_of_examined_mails_and_of_calls():
    google = FakeGoogle()
    for i in range(30):
        google.add_mail(f"p{i}", f"P{i} <p{i}@x.example>", f"Sujet {i}", "texte", date_ms=5000 - i)
    for i in range(12):
        google.add_mail(f"n{i}", f"N{i} <n{i}@y.example>", f"Lettre {i}", filler(40), listed=True, date_ms=3000 - i)
    batch = topo_mail.read_mails(FakeAuth(google), lambda s: False, contacts_ok=True)
    assert len(batch.personal) == topo_mail.PERSONAL_MAX == 10
    assert len(batch.newsletters) <= topo_mail.NEWSLETTER_MAX == 6
    assert batch.calls <= topo_mail.GET_MAX == 40 and len(google.calls) == batch.calls
    assert batch.personal[0].date_ms >= batch.personal[-1].date_ms   # les plus récents d'abord


def test_google_failure_is_a_code_not_an_exception():
    google, auth = build()
    google.fail.add("gmail")
    batch = topo_mail.read_mails(auth, known, contacts_ok=True)
    assert batch.personal == () and batch.newsletters == () and batch.error == "http_500"


def test_public_gmail_helpers_exist_and_sync_still_uses_the_same_functions():
    message = {"id": "x", "threadId": "t", "snippet": "extrait", "payload": {"headers": [
        {"name": "From", "value": "A <a@b.example>"}, {"name": "Subject", "value": "Objet"}, {"name": "List-Id", "value": "l"}]}}
    assert gmail.headers(message)["list-id"] == "l"
    assert gmail.item(message, "perso").subject == "Objet"
    assert gmail._headers is gmail.headers and gmail._item is gmail.item   # alias : `sync` n'a pas changé
