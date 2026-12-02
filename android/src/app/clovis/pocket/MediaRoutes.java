package app.clovis.pocket;

import java.util.Map;

/**
 * Routes de la 1.52 (java pur), appelées par {@link BridgeRouter} pour une requête déjà signée : GET /v1/media,
 * POST /v1/media, POST /v1/media/search, GET /v1/volume (niveaux), POST /v1/clock, POST /v1/maps. Chaque corps est
 * validé contre un schéma exact (bornes du contrat, `v152.limits`). Verrouillé : la télécommande et la voie « session »
 * de la recherche sont permises (aucun écran) ; le guidage rend 423 `locked` ; le minuteur n'est permis que sans écran
 * (`skip_ui`), sinon 423.
 */
final class MediaRoutes {
    static final String MEDIA = "/v1/media";
    static final String MEDIA_SEARCH = "/v1/media/search";
    static final String MEDIA_KEY = "/v1/media/key";
    static final String CLOCK = "/v1/clock";
    static final String MAPS = "/v1/maps";
    static final String VOLUME = "/v1/volume";

    private final MediaActions media;

    MediaRoutes(MediaActions media) {
        this.media = media;
    }

    /** GET : /v1/media (état) et /v1/volume (niveaux). Aucun paramètre permis. */
    BridgeRouter.Reply get(BridgeHttp.Head head) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.noQuery(head);
        if (VOLUME.equals(head.path)) {
            return BridgeRouter.Reply.ok(media.volumeLevels());
        }
        return BridgeRouter.Reply.ok(media.state());
    }

    BridgeRouter.Reply post(String path, Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        switch (path) {
            case MEDIA:
                return control(body);
            case MEDIA_SEARCH:
                return search(body);
            case MEDIA_KEY:
                return key(body);
            case CLOCK:
                return clock(body);
            default:
                return maps(body);
        }
    }

    private BridgeRouter.Reply control(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "action");
        String action = BridgeRouter.string(body, "action");
        if (!MediaRules.actionAllowed(action)) {
            throw new BridgeRouter.BadField("action");
        }
        return BridgeRouter.Reply.ok(media.control(action));
    }

    /** 1.61 (D3) : corps {"action": "play"} seulement ; permis verrouillé (comme la télécommande). */
    private BridgeRouter.Reply key(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "action");
        if (!MediaRules.keyAllowed(BridgeRouter.string(body, "action"))) {
            throw new BridgeRouter.BadField("action");
        }
        return BridgeRouter.Reply.ok(media.mediaKey());
    }

    private BridgeRouter.Reply search(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "query", "package");
        String query = BridgeRouter.string(body, "query");
        String packageName = BridgeRouter.string(body, "package");
        if (!MediaRules.queryOk(query)) {
            throw new BridgeRouter.BadField("query");
        }
        if (!MediaRules.packageOk(packageName)) {
            throw new BridgeRouter.BadField("package");
        }
        return BridgeRouter.Reply.ok(media.search(query, packageName));
    }

    /**
     * `kind` obligatoire ; `seconds` (minuteur), `hour` et `minute` (alarme), `label` et `skip_ui` facultatifs
     * (défauts : 0, 0, 0, vide, vrai). Toute clé inconnue : 400. Un champ présent est borné même s'il ne sert pas.
     */
    private BridgeRouter.Reply clock(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        for (String key : body.keySet()) {
            if (!("kind".equals(key) || "seconds".equals(key) || "hour".equals(key) || "minute".equals(key)
                    || "label".equals(key) || "skip_ui".equals(key))) {
                throw new BridgeRouter.BadField("clé inconnue");
            }
        }
        String kind = BridgeRouter.string(body, "kind");
        long seconds = body.containsKey("seconds") ? BridgeRouter.integer(body, "seconds") : 0;
        long hour = body.containsKey("hour") ? BridgeRouter.integer(body, "hour") : 0;
        long minute = body.containsKey("minute") ? BridgeRouter.integer(body, "minute") : 0;
        String label = body.containsKey("label") ? BridgeRouter.string(body, "label") : "";
        boolean skipUi = !body.containsKey("skip_ui") || BridgeRouter.bool(body, "skip_ui");
        if (!ClockPlans.TIMER.equals(kind) && !ClockPlans.ALARM.equals(kind)) {
            throw new BridgeRouter.BadField("kind");
        }
        if (body.containsKey("seconds") && (seconds < 0 || seconds > ClockPlans.SECONDS_MAX)) {
            throw new BridgeRouter.BadField("seconds");
        }
        if (body.containsKey("hour") && (hour < 0 || hour > 23)) {
            throw new BridgeRouter.BadField("hour");
        }
        if (body.containsKey("minute") && (minute < 0 || minute > 59)) {
            throw new BridgeRouter.BadField("minute");
        }
        if (!MediaRules.labelOk(label)) {
            throw new BridgeRouter.BadField("label");
        }
        if (ClockPlans.TIMER.equals(kind) && !body.containsKey("seconds")) {
            throw new BridgeRouter.BadField("seconds");
        }
        if (ClockPlans.ALARM.equals(kind) && !(body.containsKey("hour") && body.containsKey("minute"))) {
            throw new BridgeRouter.BadField(body.containsKey("hour") ? "minute" : "hour");
        }
        ClockPlans.Plan plan = ClockPlans.plan(kind, seconds, hour, minute, label, skipUi);
        if (plan == null) {
            throw new BridgeRouter.BadField(ClockPlans.TIMER.equals(kind) ? "seconds" : "hour");
        }
        if (!skipUi && media.locked()) {
            throw new PhoneActions.Failure("locked", null);
        }
        return BridgeRouter.Reply.ok(media.clock(plan));
    }

    private BridgeRouter.Reply maps(Map<String, Object> body) throws BridgeRouter.BadField, PhoneActions.Failure {
        BridgeRouter.exactKeys(body, "query", "mode");
        String query = BridgeRouter.string(body, "query");
        String mode = BridgeRouter.string(body, "mode");
        if (!MediaRules.queryOk(query)) {
            throw new BridgeRouter.BadField("query");
        }
        if (!MediaIntents.modeOk(mode)) {
            throw new BridgeRouter.BadField("mode");
        }
        if (media.locked()) {
            throw new PhoneActions.Failure("locked", null);
        }
        return BridgeRouter.Reply.ok(media.maps(query, mode));
    }
}
