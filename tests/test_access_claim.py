"""1.29, volet B : garde pure contre une réponse qui dit l'écran inaccessible alors que l'état dit le contraire."""
import pytest

from jarvis import access, access_claim, memory, policy

TRUE_CLAIMS = [
    "L'écran reste illisible pour moi depuis tout à l'heure.",
    "L'accès à l'écran et aux appels me manque toujours.",
    "Je n'ai pas accès à l'écran.",
    "Je n'ai toujours pas l'accès à la fenêtre.",
    "Je ne peux pas lire l'écran.",
    "Il me manque l'accès à l'écran.",
    "Je ne vois pas l'écran.",
    # relecture 2, défaut 3 : autres formes de la vieille croyance
    "Je n'ai pas accès aux appels ni à l'écran.",
    "L'écran n'est pas accessible pour moi.",
    "Je n'ai pas pu lire l'écran.",
    "Impossible de lire l'écran.",
    "Je n'ai toujours aucun accès à l'écran.",
    "Je ne peux toujours pas accéder à l'écran.",
    "Je n'arrive pas à voir ce qu'il y a sur l'écran.",
    "Je n'ai pas l'autorisation de lire l'écran.",
    "Je ne parviens pas à lire ce qui est affiché.",
    "Je n'ai plus accès à l'écran.",
    "Je ne peux pas lire l'écran de mon téléphone.",
]
FALSE_CLAIMS = [
    "J'ai lu l'écran.",
    "L'écran affiche Réglages.",
    "L'écran est lisible.",
    "Il manque la batterie.",
    "Je n'ai pas accès à tes SMS.",
    "L'accès aux contacts me manque.",
    "",
    # relecture 2, défaut 2 : prédicat nié
    "L'accès à l'écran n'est pas coupé, il est accordé.",
    "L'écran n'est plus illisible.",
    "Rien ne dit que l'écran est inaccessible.",
    "L'accès à l'écran ne me manque plus.",
    # relecture 2, défaut 4 : autre écran, autre fenêtre, explication du passé
    "Je ne vois pas la fenêtre de connexion.",
    "Je ne peux pas voir l'écran de ton ordinateur.",
    "Je ne vois pas d'écran de paiement.",
    "Tout à l'heure l'écran restait illisible car il était protégé.",
    "Plus besoin d'accès à l'écran, c'est fait.",
    "Je peux lire l'écran.",
]


def _state(missing=()):
    return access.AccessState(tuple((i, i not in missing) for i in access.ACCESS_IDS), 1, "access")


@pytest.mark.parametrize("text", TRUE_CLAIMS)
def test_claims_screen_missing_true(text):
    assert access_claim.claims_screen_missing(text)


@pytest.mark.parametrize("text", FALSE_CLAIMS)
def test_claims_screen_missing_false(text):
    assert not access_claim.claims_screen_missing(text)


CLAIM = "L'écran reste illisible pour moi."


@pytest.mark.parametrize("text,state,tools,copilot", [
    (CLAIM, _state(("accessibility",)), [], False),
    (CLAIM, None, [], False),
    (CLAIM, _state(), ["read_screen"], False),
    (CLAIM, _state(), ["find_contact"], False),
    (CLAIM, _state(), [], True),
    ("Il me manque l'accès à l'écran et aux contacts.", _state(("contacts",)), [], False),
])
def test_not_contradicted(text, state, tools, copilot):
    assert not access_claim.contradicted(text, state, tools, copilot)


def test_contradicted_battery_does_not_excuse():
    assert access_claim.contradicted("Il manque la batterie et l'écran reste illisible.", _state(("battery",)), [], False)


def test_negated_reply_not_contradicted_in_the_real_case():
    state = _state(("battery",))
    for text in ("L'accès à l'écran n'est pas coupé, il est accordé.", "L'écran n'est plus illisible.",
                 "Rien ne dit que l'écran est inaccessible."):
        assert not access_claim.contradicted(text, state, [], False)
    assert access_claim.contradicted("Je n'ai pas pu lire l'écran.", state, [], False)


def test_contradicted_with_estimation_only():
    assert access_claim.contradicted(CLAIM, _state(), [policy.ESTIMATE_TOOL], False)
    assert access_claim.contradicted(CLAIM, _state(), ["recall"], False)


def test_names_missing_access():
    assert access_claim.names_missing_access("Il me manque les contacts.", _state(("contacts",)))
    assert not access_claim.names_missing_access("Il me manque la batterie.", _state(("battery",)))
    assert not access_claim.names_missing_access("Il me manque les contacts.", _state())


def test_clean_reply_drops_server_notes():
    assert memory.clean_reply(memory.CONTEXT_NOTE % "Gestes faits : read_screen → erreur : x") == "C'est fait."
    assert memory.clean_reply("Bonjour. " + access_claim.RETRY_NOTE) == "Bonjour."


def test_fixed_texts():
    assert access_claim.FALLBACK_REPLY == "L'accès à l'écran est bien accordé. Pouvez-vous redire votre demande ?"
    assert access_claim.RETRY_NOTE.startswith("[Note du serveur") and access_claim.RETRY_NOTE.endswith("]")
    assert not access_claim.claims_screen_missing(access_claim.FALLBACK_REPLY)
