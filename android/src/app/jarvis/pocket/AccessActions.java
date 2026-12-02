package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Accès du téléphone servis par le pont (lot 4, A1). Interface pure : le routeur et les bancs ne dépendent pas
 * d'Android ; {@code AndroidAccessActions} lit l'état réel et ouvre la page. Rien n'est jamais accordé ni coché à la
 * place de l'utilisateur : `open` ouvre la page Android exacte (ou poste une notification à toucher), rien de plus.
 */
interface AccessActions {

    /** Les 12 accès (ordre de {@link PhoneAccessState#IDS}). */
    List<PhoneAccessState.Item> items() throws PhoneActions.Failure;

    /** access_version : change à chaque modification d'un accès (jamais négatif). */
    long version();

    /**
     * Ouvre la page de l'accès `id` (déjà validé). Rend {opened: activity|notification, reason}. Rien n'a pu être fait :
     * Failure("locked") verrouillé, sinon Failure("post_notifications_off").
     */
    Map<String, Object> open(String id) throws PhoneActions.Failure;

    /** Bancs et routeurs sans Android : rien d'accordé, version 0, aucune page ouverte. */
    AccessActions NONE = new AccessActions() {
        @Override
        public List<PhoneAccessState.Item> items() {
            List<PhoneAccessState.Item> out = new ArrayList<>();
            for (String id : PhoneAccessState.IDS) {
                out.add(new PhoneAccessState.Item(id, false, false));
            }
            return out;
        }

        @Override
        public long version() {
            return 0;
        }

        @Override
        public Map<String, Object> open(String id) throws PhoneActions.Failure {
            throw new PhoneActions.Failure("internal", UiText.t("err_access_pages_unavailable", "Ouverture des pages d'accès indisponible."));
        }
    };
}
