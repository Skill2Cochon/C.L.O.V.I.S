package app.clovis.pocket;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Routes d'accès du pont (lot 4, A1 ; notes internes §3.2), java pur, appelées par {@link BridgeRouter}
 * pour une requête déjà bien signée. GET /v1/access : état des 12 accès et access_version. POST /v1/access/open {id} :
 * id du contrat seulement (sinon 400 unknown), puis ouverture de la page par {@link AccessActions} ; une réponse 200
 * ouvre la fenêtre de garde des Réglages ({@link ScreenRules.AccessWindow}) : Clovis n'y fait plus aucun geste
 * pendant 3 minutes. L'utilisateur accorde lui-même.
 */
final class AccessRoutes {
    static final String ACCESS = "/v1/access";
    static final String OPEN = "/v1/access/open";
    static final String UNKNOWN_TEXT = UiText.t("err_access_unknown", "Accès inconnu.");

    private final AccessActions access;
    private final ScreenRules.AccessWindow window;

    AccessRoutes(AccessActions access, ScreenRules.AccessWindow window) {
        this.access = access == null ? AccessActions.NONE : access;
        this.window = window == null ? ScreenRules.PROCESS_WINDOW : window;
    }

    long version() {
        return Math.max(0L, access.version());
    }

    BridgeRouter.Reply get(BridgeHttp.Head head) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.noQuery(head);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", PhoneAccessState.bridgeItems(access.items()));
        out.put("access_version", version());
        return BridgeRouter.Reply.ok(out);
    }

    BridgeRouter.Reply open(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "id");
        String id = BridgeRouter.string(body, "id");
        if (!PhoneAccessState.known(id)) {
            return BridgeRouter.Reply.error("unknown", UNKNOWN_TEXT);
        }
        Map<String, Object> opened = access.open(id);
        window.opened();
        return BridgeRouter.Reply.ok(opened);
    }
}
