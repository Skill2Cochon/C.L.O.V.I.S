package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Banc PC (java pur) de {@link PhoneAccessState} : contrat app -> page de getPhoneAccess (clés, types, ordre),
 * refus définitif, et décision de requestPhoneAccess (jamais rien depuis l'arrière-plan, jamais rien pour un
 * identifiant inconnu, fiche de l'app si le refus est définitif). Sortie 0 = tout est bon.
 */
public final class PhoneAccessStateCheck {
    private static int failures;

    public static void main(String[] args) throws Exception {
        expect("identifiants (lot 4, A1) : les 12 du contrat, dans son ordre (dont les 7 de L3 à L5)",
                PhoneAccessState.IDS.equals(Arrays.asList("mic", "post_notifications", "notifications", "accessibility",
                        "restricted", "contacts", "assistant_role", "call_log", "sms_read", "sms_send", "call",
                        "battery"))
                        && PhoneAccessState.IDS.containsAll(Arrays.asList("contacts", "call_log", "sms_read",
                        "sms_send", "call", "notifications", "accessibility")));
        lot4();
        expect("appel (L5) : CALL_PHONE, demande Android au premier plan",
                "android.permission.CALL_PHONE".equals(PhoneAccessState.permissionOf("call"))
                        && "runtime".equals(PhoneAccessState.kindOf("call"))
                        && PhoneAccessState.action("call", false, false, true) == PhoneAccessState.Action.ASK);
        expect("accessibilité (L5) : accès spécial, aucune permission d'exécution, écran Réglages > Accessibilité",
                PhoneAccessState.permissionOf("accessibility") == null
                        && "special".equals(PhoneAccessState.kindOf("accessibility"))
                        && PhoneAccessState.action("accessibility", false, false, true)
                        == PhoneAccessState.Action.OPEN_ACCESSIBILITY_SETTINGS);
        expect("accessibilité : jamais ouverte depuis l'arrière-plan, rien si déjà active",
                PhoneAccessState.action("accessibility", false, false, false) == PhoneAccessState.Action.REFUSED
                        && PhoneAccessState.action("accessibility", true, false, true) == PhoneAccessState.Action.NONE);
        expect("permissions d'exécution : READ_CONTACTS, READ_CALL_LOG, READ_SMS ; aucune pour les notifications",
                "android.permission.READ_CONTACTS".equals(PhoneAccessState.permissionOf("contacts"))
                        && "android.permission.READ_CALL_LOG".equals(PhoneAccessState.permissionOf("call_log"))
                        && "android.permission.READ_SMS".equals(PhoneAccessState.permissionOf("sms_read"))
                        && "android.permission.SEND_SMS".equals(PhoneAccessState.permissionOf("sms_send"))
                        && PhoneAccessState.permissionOf("notifications") == null
                        && PhoneAccessState.permissionOf("send_sms") == null);
        expect("types : runtime pour les quatre, special pour les notifications",
                "runtime".equals(PhoneAccessState.kindOf("contacts")) && "runtime".equals(PhoneAccessState.kindOf("sms_read"))
                        && "runtime".equals(PhoneAccessState.kindOf("sms_send"))
                        && "special".equals(PhoneAccessState.kindOf("notifications")));

        expect("refus définitif : demandé, refusé, plus de justification", PhoneAccessState.runtimeBlocked(false, true, false));
        expect("pas bloqué : jamais demandé", !PhoneAccessState.runtimeBlocked(false, false, false));
        expect("pas bloqué : Android propose encore la demande", !PhoneAccessState.runtimeBlocked(false, true, true));
        expect("pas bloqué : accordé", !PhoneAccessState.runtimeBlocked(true, true, false));
        expect("accessibilité : accordée seulement si le service est relié",
                PhoneAccessState.accessibilityGranted(true) && !PhoneAccessState.accessibilityGranted(false));
        expect("ligne accordée jamais marquée bloquée", !new PhoneAccessState.Item("contacts", true, true).blocked);

        for (String id : PhoneAccessState.IDS) {
            expect("arrière-plan : " + id + " -> rien", PhoneAccessState.action(id, false, false, false)
                    == PhoneAccessState.Action.REFUSED && PhoneAccessState.action(id, false, true, false)
                    == PhoneAccessState.Action.REFUSED);
            expect("déjà accordé : " + id + " -> rien à ouvrir", PhoneAccessState.action(id, true, false, true)
                    == PhoneAccessState.Action.NONE);
            expect("refus définitif : " + id + " -> fiche de l'app", PhoneAccessState.action(id, false, true, true)
                    == PhoneAccessState.Action.OPEN_APP_DETAILS);
        }
        expect("contacts au premier plan -> demande Android", PhoneAccessState.action("contacts", false, false, true)
                == PhoneAccessState.Action.ASK);
        expect("call_log et sms_read -> demande Android", PhoneAccessState.action("call_log", false, false, true)
                == PhoneAccessState.Action.ASK && PhoneAccessState.action("sms_read", false, false, true)
                == PhoneAccessState.Action.ASK);
        expect("sms_send au premier plan -> demande Android (L4)", PhoneAccessState.action("sms_send", false, false,
                true) == PhoneAccessState.Action.ASK);
        expect("notifications -> écran de réglage de l'accès", PhoneAccessState.action("notifications", false, false,
                true) == PhoneAccessState.Action.OPEN_LISTENER_SETTINGS);
        String[] unknown = {null, "", "send_sms", "a11y", "Accessibility", "accessibility ", "CALL", "call_phone",
            "CONTACTS", "contacts ", "SMS_SEND", "sms_send "};
        for (String id : unknown) {
            expect("identifiant inconnu « " + id + " » -> rien", PhoneAccessState.action(id, false, false, true)
                    == PhoneAccessState.Action.REFUSED);
        }

        List<PhoneAccessState.Item> items = new ArrayList<>();
        items.add(new PhoneAccessState.Item("contacts", true, false));
        items.add(new PhoneAccessState.Item("call_log", false, true));
        items.add(new PhoneAccessState.Item("sms_read", false, false));
        items.add(new PhoneAccessState.Item("sms_send", false, false));
        items.add(new PhoneAccessState.Item("notifications", false, false));
        String json = PhoneAccessState.toJson(items);
        expect("JSON exact du contrat", ("{\"items\":["
                + "{\"id\":\"contacts\",\"granted\":true,\"kind\":\"runtime\",\"blocked\":false},"
                + "{\"id\":\"call_log\",\"granted\":false,\"kind\":\"runtime\",\"blocked\":true},"
                + "{\"id\":\"sms_read\",\"granted\":false,\"kind\":\"runtime\",\"blocked\":false},"
                + "{\"id\":\"sms_send\",\"granted\":false,\"kind\":\"runtime\",\"blocked\":false},"
                + "{\"id\":\"notifications\",\"granted\":false,\"kind\":\"special\",\"blocked\":false}]}").equals(json));
        Map<?, ?> parsed = (Map<?, ?>) BridgeJson.parse(json);
        boolean typed = parsed.keySet().equals(java.util.Collections.singleton("items"));
        for (Object row : (List<?>) parsed.get("items")) {
            Map<?, ?> item = (Map<?, ?>) row;
            typed &= item.get("id") instanceof String && item.get("granted") instanceof Boolean
                    && item.get("kind") instanceof String && item.get("blocked") instanceof Boolean
                    && item.size() == 4;
        }
        expect("JSON : types (id str, granted bool, kind str, blocked bool), rien d'autre", typed);

        System.out.println(failures == 0 ? "PhoneAccessStateCheck OK" : "PhoneAccessStateCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** Lot 4, A1 : nouveaux accès, pages, lignes de /v1/access, version, paramètres restreints, ouverture. */
    private static void lot4() throws Exception {
        expect("micro et notifications de Clovis : demandes d'exécution, obligatoires",
                "android.permission.RECORD_AUDIO".equals(PhoneAccessState.permissionOf("mic"))
                        && "android.permission.POST_NOTIFICATIONS".equals(PhoneAccessState.permissionOf(
                        "post_notifications"))
                        && PhoneAccessState.required("mic") && PhoneAccessState.required("post_notifications")
                        && !PhoneAccessState.required("contacts") && !PhoneAccessState.required("battery")
                        && PhoneAccessState.action("mic", false, false, true) == PhoneAccessState.Action.ASK);
        expect("rôle d'assistant : page des applis par défaut, jamais une demande",
                PhoneAccessState.permissionOf("assistant_role") == null
                        && PhoneAccessState.action("assistant_role", false, false, true)
                        == PhoneAccessState.Action.OPEN_ROLE_SETTINGS);
        expect("batterie : boîte Android Autoriser / Refuser", PhoneAccessState.action("battery", false, false, true)
                == PhoneAccessState.Action.OPEN_BATTERY_SETTINGS && "special".equals(PhoneAccessState.kindOf("battery")));
        expect("paramètres restreints : fiche de l'app, jamais contournés", PhoneAccessState.action("restricted",
                false, false, true) == PhoneAccessState.Action.OPEN_APP_DETAILS
                && PhoneAccessState.action("restricted", false, false, false) == PhoneAccessState.Action.REFUSED);
        expect("pages : une par accès, au mot près du contrat", PhoneAccessState.PAGES.keySet().equals(
                new java.util.LinkedHashSet<>(PhoneAccessState.IDS))
                && "ACTION_ACCESSIBILITY_SETTINGS".equals(PhoneAccessState.PAGES.get("accessibility"))
                && "runtime".equals(PhoneAccessState.PAGES.get("mic"))
                && PhoneAccessState.LABELS.keySet().equals(PhoneAccessState.PAGES.keySet()));
        expect("paramètres restreints déduits : page visitée, accès toujours absent",
                PhoneAccessState.restrictedSuspected(true, false, false, false)
                        && PhoneAccessState.restrictedSuspected(false, false, true, false)
                        && !PhoneAccessState.restrictedSuspected(true, true, false, false)
                        && !PhoneAccessState.restrictedSuspected(false, false, false, false)
                        && !PhoneAccessState.restrictedSuspected(true, true, true, true));

        List<PhoneAccessState.Item> items = new ArrayList<>();
        for (String id : PhoneAccessState.IDS) {
            items.add(new PhoneAccessState.Item(id, "mic".equals(id), "contacts".equals(id)));
        }
        List<Object> rows = PhoneAccessState.bridgeItems(items);
        boolean shaped = rows.size() == 12;
        for (int i = 0; shaped && i < rows.size(); i++) {
            Map<?, ?> row = (Map<?, ?>) rows.get(i);
            shaped = row.keySet().equals(new java.util.LinkedHashSet<>(Arrays.asList("id", "granted", "blocked",
                    "required", "page"))) && PhoneAccessState.IDS.get(i).equals(row.get("id"))
                    && row.get("granted") instanceof Boolean && row.get("blocked") instanceof Boolean
                    && row.get("required") instanceof Boolean && row.get("page") instanceof String;
        }
        expect("/v1/access : 12 lignes {id, granted, blocked, required, page}, ordre du contrat", shaped
                && Boolean.TRUE.equals(((Map<?, ?>) rows.get(0)).get("granted"))
                && Boolean.TRUE.equals(((Map<?, ?>) rows.get(5)).get("blocked"))
                && Boolean.TRUE.equals(((Map<?, ?>) rows.get(1)).get("required")));

        long before = PhoneAccessState.fingerprint(items);
        List<PhoneAccessState.Item> changed = new ArrayList<>(items);
        changed.set(5, new PhoneAccessState.Item("contacts", true, false));
        long after = PhoneAccessState.fingerprint(changed);
        expect("empreinte : change quand un accès change, stable sinon", before != after
                && before == PhoneAccessState.fingerprint(new ArrayList<>(items)));
        expect("access_version : +1 à chaque changement, inchangé sinon, jamais négatif",
                PhoneAccessState.nextVersion(before, 4, after) == 5 && PhoneAccessState.nextVersion(after, 5, after) == 5
                        && PhoneAccessState.nextVersion(-1, -3, 0) == 1);

        expect("ouverture : verrouillé -> notification « locked » (le verrou n'est jamais contourné)",
                "locked".equals(PhoneAccessState.notificationReason(true, true))
                        && "locked".equals(PhoneAccessState.notificationReason(true, false)));
        expect("ouverture : déverrouillé sans accessibilité -> notification « no_a11y » ; avec -> activité",
                "no_a11y".equals(PhoneAccessState.notificationReason(false, false))
                        && "".equals(PhoneAccessState.notificationReason(false, true)));
        expect("rien de fait : 423 locked si verrouillé, sinon notifications coupées",
                "locked".equals(PhoneAccessState.nothingDoneCode(true))
                        && "post_notifications_off".equals(PhoneAccessState.nothingDoneCode(false)));
        expect("réponse 200 : {opened, reason}", PhoneAccessState.opened("notification", "locked").keySet().equals(
                new java.util.LinkedHashSet<>(Arrays.asList("opened", "reason")))
                && "".equals(PhoneAccessState.opened("activity", null).get("reason")));
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-80s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
