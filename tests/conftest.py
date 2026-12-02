import _page_fr  # noqa: F401  (page lue en français : voir tests/_page_fr.py)
import pytest

@pytest.fixture(autouse=True)
def _no_builtin_google_client(request, monkeypatch):
    """Les tests partent sans client Google intégré (comme avant le 28/11), sauf celui qui lit la valeur livrée.
    1.50 : le client livré est de type Android (mode de retour « scheme », sans secret) ; vider l'identifiant le retire,
    mais le mode de retour (`google_client.REDIRECT_MODE`, constante du module) n'est PAS touché : un test qui pose un client
    intégré factice passe donc par le chemin « scheme » (sans écouteur ni secret), sauf s'il fixe REDIRECT_MODE = "loopback"."""
    if "shipped" in request.node.name:
        return
    from clovis import google_client
    monkeypatch.setattr(google_client, "CLIENT_ID", "")
    monkeypatch.setattr(google_client, "CLIENT_SECRET", "")


@pytest.fixture(autouse=True)
def _restore_global_logging_state():
    """1.68 : `__main__.main` -> `lifecycle.configure_logging` change l'état GLOBAL du journal (niveau et gestionnaires
    de la racine, `sys.excepthook`, `threading.excepthook`, faulthandler). Chaque test le retrouve tel qu'il l'a reçu."""
    import faulthandler
    import logging
    import sys
    import threading
    root = logging.getLogger()
    level, handlers = root.level, list(root.handlers)
    hooks = (sys.excepthook, threading.excepthook)
    fault = faulthandler.is_enabled()
    yield
    for handler in list(root.handlers):
        if handler not in handlers:
            root.removeHandler(handler)
            handler.close()
    root.handlers[:] = handlers
    root.setLevel(level)
    sys.excepthook, threading.excepthook = hooks
    if not fault and faulthandler.is_enabled():
        faulthandler.disable()


# Les tests existants vérifient du français : sans réglage `ui_lang`, la langue du système est le français. Posé à
# l'import (et non par une fixture) pour que les fixtures de portée module le voient aussi. Un test de langue pose
# `ui_lang` explicitement (le réglage prime) ou remplace ce repli par monkeypatch.
from clovis import i18n as _i18n  # noqa: E402

_i18n.FALLBACK_SYSTEM_TAG = "fr"
