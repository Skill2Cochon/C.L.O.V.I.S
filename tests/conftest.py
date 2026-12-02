import pytest

@pytest.fixture(autouse=True)
def _no_builtin_google_client(request, monkeypatch):
    """Les tests partent sans client Google intégré (comme avant le 28/11), sauf celui qui lit la valeur livrée.
    1.50 : le client livré est de type Android (mode de retour « scheme », sans secret) ; vider l'identifiant le retire,
    mais le mode de retour (`google_client.REDIRECT_MODE`, constante du module) n'est PAS touché : un test qui pose un client
    intégré factice passe donc par le chemin « scheme » (sans écouteur ni secret), sauf s'il fixe REDIRECT_MODE = "loopback"."""
    if "shipped" in request.node.name:
        return
    from jarvis import google_client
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
