package app.jarvis.pocket;

import app.jarvis.pocket.ListenState.CloseReason;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Banc d'essai PC de {@link ListenRules} : liste d'applis, proposition d'appel, tranche gardée, arrêts automatiques. */
public final class ListenRulesCheck {
    private static final long MIN = 60000L;
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        apps();
        offers();
        slices();
        text();
        autoClose();
        System.out.println(failures == 0 ? "ListenRulesCheck OK (" + cases + " cas)"
                : "ListenRulesCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static ListenRules rules() {
        return ListenRules.none().withApps(Arrays.asList("com.whatsapp", "com.discord"));
    }

    private static void apps() {
        expect("liste vide par défaut : rien d'écouté", !ListenRules.none().isListed("com.whatsapp"));
        expect("appli listée", rules().isListed("com.whatsapp") && rules().isListed("com.discord"));
        expect("appli non listée", !rules().isListed("com.google.android.dialer"));
        expect("null et vide : jamais listés", !rules().isListed(null) && !rules().isListed(""));
        expect("liste vide donnée : vide, pas de défaut", !ListenRules.none().withApps(Collections.<String>emptyList())
                .isListed("com.whatsapp"));
        expect("liste null : vide", !ListenRules.none().withApps(null).isListed("com.whatsapp"));
        expect("espaces et éléments vides ignorés", ListenRules.none().withApps(Arrays.asList(" com.whatsapp ", "", null))
                .isListed("com.whatsapp"));
        ListenRules base = rules();
        base.withApps(Collections.<String>emptyList());
        expect("withApps ne modifie pas l'original", base.isListed("com.whatsapp"));
        List<String> src = new java.util.ArrayList<>(Arrays.asList("com.whatsapp"));
        ListenRules copy = ListenRules.none().withApps(src);
        src.clear();
        expect("copie immuable : la liste source n'agit plus", copy.isListed("com.whatsapp"));
    }

    private static void offers() {
        expect("appel (mode 2), appli listée, première fois : proposer", rules().shouldOffer(2, "com.whatsapp", false));
        expect("VoIP (mode 3) : proposer", rules().shouldOffer(3, "com.discord", false));
        expect("mode normal : rien", !rules().shouldOffer(0, "com.whatsapp", false));
        expect("sonnerie (mode 1) : rien", !rules().shouldOffer(1, "com.whatsapp", false));
        expect("appli non listée : rien", !rules().shouldOffer(2, "com.google.android.dialer", false));
        expect("paquet inconnu : rien", !rules().shouldOffer(2, null, false) && !rules().shouldOffer(2, "", false));
        expect("déjà proposée pour cet appel : rien", !rules().shouldOffer(2, "com.whatsapp", true));
        expect("liste vide : jamais", !ListenRules.none().shouldOffer(2, "com.whatsapp", false));
        expect("isCallMode : 2 et 3 seulement", ListenRules.isCallMode(2) && ListenRules.isCallMode(3)
                && !ListenRules.isCallMode(0) && !ListenRules.isCallMode(1) && !ListenRules.isCallMode(4));
    }

    private static void slices() {
        expect("999 ms de parole : jetée", !ListenRules.keepSlice(999));
        expect("1 000 ms de parole : gardée", ListenRules.keepSlice(1000));
        expect("keepSlice ne regarde que la durée de parole (aucune langue)", ListenRules.keepSlice(5000));
        // 1.46, plan 2.1 c : la queue d'un appel
        expect("appel, arrêt (flush) : 239 ms jetée, 240 ms gardée", !ListenRules.keepSlice(239, true, "flush")
                && ListenRules.keepSlice(240, true, "flush"));
        expect("appel, changement de sortie (route) : 239 ms jetée, 240 ms gardée", !ListenRules.keepSlice(239, true, "route")
                && ListenRules.keepSlice(240, true, "route"));
        expect("appel, coupes « pause » et « max » : 1 000 ms comme avant", !ListenRules.keepSlice(999, true, "pause")
                && ListenRules.keepSlice(1000, true, "pause") && !ListenRules.keepSlice(999, true, "max")
                && ListenRules.keepSlice(1000, true, "max"));
        boolean roomSame = true;
        for (String reason : new String[] {"pause", "max", "route", "flush", "autre", null}) {
            roomSame &= !ListenRules.keepSlice(999, false, reason) && ListenRules.keepSlice(1000, false, reason);
        }
        expect("pièce : 1 000 ms quelle que soit la raison (inchangé)", roomSame);
        expect("appel, raison inconnue ou absente : 1 000 ms", !ListenRules.keepSlice(999, true, "autre")
                && !ListenRules.keepSlice(999, true, null) && ListenRules.keepSlice(1000, true, null));
        expect("appel : pas de coupe « pause » sous 1 000 ms de parole", !ListenRules.pauseCuts(true, 0, 700)
                && !ListenRules.pauseCuts(true, 999, 700) && ListenRules.pauseCuts(true, 1000, 700));
        expect("appel, sous 1 000 ms de parole : la pause coupe quand même après 20 s de calme d'affilée",
                !ListenRules.pauseCuts(true, 0, 19920) && ListenRules.pauseCuts(true, 0, 20000)
                        && !ListenRules.pauseCuts(true, 999, 19920) && ListenRules.pauseCuts(true, 999, 20000)
                        && ListenRules.pauseCuts(true, 480, 60000));
        expect("pièce : la pause coupe toujours (inchangé)", ListenRules.pauseCuts(false, 0, 700)
                && ListenRules.pauseCuts(false, 999, 700) && ListenRules.pauseCuts(false, 1000, 700));
    }

    private static void text() {
        expect("texte arabe : envoyé, pas jeté pour sa langue", ListenRules.sendable("مرحبا كيف حالك"));
        expect("texte anglais : envoyé", ListenRules.sendable("hello, how are you doing today"));
        expect("texte mêlé : envoyé", ListenRules.sendable("on se voit demain, see you at noon"));
        expect("texte néerlandais : envoyé", ListenRules.sendable("goedemorgen, hoe gaat het"));
        expect("vide, espaces, null : pas envoyé", !ListenRules.sendable("") && !ListenRules.sendable("   \n")
                && !ListenRules.sendable(null));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            sb.append('a');
        }
        expect("texte de 5 000 caractères : coupé à 4 000", ListenRules.clip(sb.toString()).length() == 4000);
        expect("texte court : intact", "bonjour".equals(ListenRules.clip("bonjour")));
        StringBuilder emoji = new StringBuilder();
        for (int i = 0; i < 3999; i++) {
            emoji.append('a');
        }
        emoji.append("😀");
        String clipped = ListenRules.clip(emoji.toString());
        expect("coupe sans casser une paire de substitution", clipped.length() == 3999
                && !Character.isHighSurrogate(clipped.charAt(clipped.length() - 1)));
        expect("clip null -> vide", "".equals(ListenRules.clip(null)));
    }

    private static CloseReason close(long elapsed, long silent, int maxMin, int silMin, int bat, boolean chg, int therm,
            boolean notif) {
        return ListenRules.autoClose(elapsed, silent, maxMin, silMin, bat, chg, therm, notif);
    }

    private static void autoClose() {
        expect("tout va bien : rien", close(10 * MIN, MIN, 90, 5, 80, false, 0, true) == null);
        expect("durée maximale atteinte", close(90 * MIN, 0, 90, 5, 80, false, 0, true) == CloseReason.MAX_DURATION);
        expect("juste avant la durée maximale : rien", close(90 * MIN - 1, 0, 90, 5, 80, false, 0, true) == null);
        expect("silence de 5 min", close(10 * MIN, 5 * MIN, 90, 5, 80, false, 0, true) == CloseReason.SILENCE);
        expect("silence de 4 min 59 : rien", close(10 * MIN, 5 * MIN - 1, 90, 5, 80, false, 0, true) == null);
        expect("batterie 15 % hors charge", close(MIN, 0, 90, 5, 15, false, 0, true) == CloseReason.BATTERY);
        expect("batterie 16 % : rien", close(MIN, 0, 90, 5, 16, false, 0, true) == null);
        expect("batterie 10 % en charge : rien", close(MIN, 0, 90, 5, 10, true, 0, true) == null);
        expect("batterie inconnue (-1) : rien", close(MIN, 0, 90, 5, -1, false, 0, true) == null);
        expect("chaleur SEVERE (3)", close(MIN, 0, 90, 5, 80, false, 3, true) == CloseReason.HEAT);
        expect("chaleur 4 et plus", close(MIN, 0, 90, 5, 80, false, 5, true) == CloseReason.HEAT);
        expect("chaleur MODERATE (2) : rien", close(MIN, 0, 90, 5, 80, false, 2, true) == null);
        expect("notification devenue invisible", close(MIN, 0, 90, 5, 80, false, 0, false)
                == CloseReason.NOTIFICATION_HIDDEN);
        expect("ordre : notification avant tout", close(100 * MIN, 9 * MIN, 90, 5, 5, false, 4, false)
                == CloseReason.NOTIFICATION_HIDDEN);
        expect("ordre : batterie avant chaleur", close(MIN, 0, 90, 5, 5, false, 4, true) == CloseReason.BATTERY);
        expect("ordre : chaleur avant durée", close(100 * MIN, 0, 90, 5, 80, false, 3, true) == CloseReason.HEAT);
        expect("ordre : durée avant silence", close(100 * MIN, 9 * MIN, 90, 5, 80, false, 0, true)
                == CloseReason.MAX_DURATION);
    }
}
