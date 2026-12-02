package app.jarvis.pocket;

import java.util.Map;

/**
 * Télécommande média, recherche musicale, niveaux de volume, minuteur / alarme et guidage servis par le pont (1.52).
 * Interface pure : le routeur et les bancs ne dépendent pas d'Android ; {@code AndroidMediaActions} est
 * l'implémentation réelle. Arguments déjà validés par {@link MediaRoutes}. Refus : {@link PhoneActions.Failure}
 * (`listener_off`, `no_media`, `a11y_off`, `locked`, `no_app`, `permission`, `blocked`, `internal`).
 */
interface MediaActions {

    /** Écran de verrouillage affiché (état inconnu : verrouillé). */
    boolean locked();

    /** GET /v1/media : {active, state, package, app, title, artist, position_s, duration_s}. Rien ne joue : active faux, state none. */
    Map<String, Object> state() throws PhoneActions.Failure;

    /** POST /v1/media : action déjà dans MediaRules.ACTIONS ; rend {state, package}. Aucune session : `no_media`. */
    Map<String, Object> control(String action) throws PhoneActions.Failure;

    /** POST /v1/media/search : `packageName` vide = défaut ; rend {via, package}. */
    Map<String, Object> search(String query, String packageName) throws PhoneActions.Failure;

    /** POST /v1/media/key (1.61) : envoie la touche Lecture à la dernière app de musique. Rend {via: "key"}. */
    Map<String, Object> mediaKey() throws PhoneActions.Failure;

    /** GET /v1/volume : {music, ring, alarm}, chacun {level, max}. */
    Map<String, Object> volumeLevels() throws PhoneActions.Failure;

    /** POST /v1/clock : le plan est déjà validé. Rend {kind}. */
    Map<String, Object> clock(ClockPlans.Plan plan) throws PhoneActions.Failure;

    /** POST /v1/maps : `mode` dans MediaIntents.MODES. Rend {via}. */
    Map<String, Object> maps(String query, String mode) throws PhoneActions.Failure;

    /** Version sans média (bancs, ponts sans la 1.52) : tout est introuvable. */
    MediaActions OFF = new MediaActions() {
        private PhoneActions.Failure off() {
            return new PhoneActions.Failure("not_found", null);
        }

        @Override
        public boolean locked() {
            return false;       // le refus vient de la route elle-même (404), pas du verrou
        }

        @Override
        public Map<String, Object> state() throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public Map<String, Object> control(String action) throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public Map<String, Object> search(String query, String packageName) throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public Map<String, Object> mediaKey() throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public Map<String, Object> volumeLevels() throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public Map<String, Object> clock(ClockPlans.Plan plan) throws PhoneActions.Failure {
            throw off();
        }

        @Override
        public Map<String, Object> maps(String query, String mode) throws PhoneActions.Failure {
            throw off();
        }
    };
}
