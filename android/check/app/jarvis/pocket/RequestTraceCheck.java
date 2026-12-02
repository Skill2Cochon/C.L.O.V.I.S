package app.jarvis.pocket;

import app.jarvis.pocket.RequestTrace.Code;
import app.jarvis.pocket.RequestTrace.Key;
import app.jarvis.pocket.RequestTrace.Label;
import app.jarvis.pocket.RequestTrace.Num;
import app.jarvis.pocket.RequestTrace.Source;
import app.jarvis.pocket.RequestTrace.Step;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Banc PC (java pur) de {@link RequestTrace} (1.39, trace durable des demandes) : format exact d'une ligne, codes en
 * vocabulaire fermé, {@code classCode} sans message, aucune méthode d'écriture qui accepte une chaîne libre. Sortie 0 = tout est bon.
 */
public final class RequestTraceCheck {
    private static int failures;

    public static void main(String[] args) throws Exception {
        // 11. format exact : heure fixe, décalage +01:00, durée relative, nombres nommés
        long at = 1795428000000L; // 2026-11-23T10:00:00.000Z
        String line = RequestTrace.line(at, 60, "abc-3", 840, Step.ENVOI, Label.of(Code.OK), Num.of(Key.N, 12));
        expect("11. format exact : " + line, "2026-11-23T11:00:00.000+01:00 #abc-3 +840ms ENVOI ok n=12".equals(line));
        String two = RequestTrace.line(at + 7, 60, "abc-3", 0, Step.HTTP, Label.of(Code.OK), Num.of(Key.HTTP, 202),
                Num.of(Key.FR, 3));
        expect("11. deux nombres, millisecondes", "2026-11-23T11:00:00.007+01:00 #abc-3 +0ms HTTP ok http=202 fr=3".equals(two));
        expect("11. sans nombre : pas d'espace en fin",
                !RequestTrace.line(at, 60, "abc-3", 1, Step.FIN, Label.of(Code.FINI)).endsWith(" "));
        expect("11. identifiant illégal remplacé", RequestTrace.line(at, 60, "a b\n", 1, Step.FIN, Label.of(Code.FINI))
                .contains(" #? "));
        expect("11. source en étiquette", RequestTrace.line(at, 0, "a-1", 0, Step.DEBUT, Label.of(Source.MOT_EVEIL))
                .endsWith("DEBUT mot_eveil") && RequestTrace.line(at, -330, "a-1", 0, Step.DEBUT, Label.of(Source.BOUTON))
                .startsWith("2026-11-23T04:30:00.000-05:30"));

        // 12. classCode
        expect("12. java.io.IOException -> IOException", "IOException".equals(RequestTrace.classCode(new IOException("secret")).text()));
        expect("12. le message n'entre jamais", !RequestTrace.classCode(new IOException("secret")).text().contains("secret"));
        expect("12. classe anonyme -> autre", "autre".equals(RequestTrace.classCode(new RuntimeException("x") { }).text()));
        expect("12. paquet non permis -> autre",
                "autre".equals(RequestTrace.classCode(new org.xml.sax.SAXException("x")).text()));
        expect("12. paquet app.jarvis. permis", "BadClass".equals(RequestTrace.classCode(new BadClass()).text()));
        expect("12. null -> autre", "autre".equals(RequestTrace.classCode(null).text()));
        expect("12. nom minuscule -> autre", "autre".equals(RequestTrace.classCode(new lowercase()).text()));

        // 13. par réflexion : aucune méthode d'écriture n'accepte de chaîne libre (au plus l'identifiant, en tête)
        boolean noFree = true;
        List<String> offenders = new ArrayList<>();
        for (Class<?> c : new Class<?>[] {RequestTrace.class, AttemptBook.class, Label.class, Num.class, WakeTally.class}) {
            for (Method m : c.getDeclaredMethods()) {
                if (java.lang.reflect.Modifier.isPrivate(m.getModifiers()) || m.isSynthetic()) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                for (int i = 0; i < p.length; i++) {
                    boolean idSlot = i == 0 && (m.getName().equals("step") || m.getName().equals("end"))
                            || i == 2 && m.getName().equals("line") && p[1] == int.class;
                    if (p[i] == String.class && !idSlot && !m.getName().equals("validId")) {
                        noFree = false;
                        offenders.add(c.getSimpleName() + "." + m.getName());
                    }
                    if (p[i] == CharSequence.class || p[i] == Object.class) {
                        noFree = false;
                        offenders.add(c.getSimpleName() + "." + m.getName());
                    }
                }
            }
        }
        expect("13. aucune méthode n'accepte de String à écrire " + offenders, noFree);
        expect("13. validId", "p-3".equals(RequestTrace.validId("p-3")) && "?".equals(RequestTrace.validId("a b"))
                && "?".equals(RequestTrace.validId(null)) && "?".equals(RequestTrace.validId("")));

        // 19 (partie pure) : table TERMINAL
        String[] exits = {"jetee", "carte_disparue", "rien_entendu", "arret", "rejete", "verdict", "copilote", "vide",
            "stop", "ecoute", "page", "fil_audio", "non_appaire", "serveur_injoignable", "refus", "reseau", "fini",
            "delai", "annule", "sans_suite", "ecoute_muette", "demande_expiree", "annulee", "voix_coupee",
            "dictee_google", "modeles_pas_prets", "ignore", "ordre_silence"};
        boolean all = true;
        for (String exit : exits) {
            boolean found = false;
            for (Code code : RequestTrace.TERMINAL) {
                found |= code.text.equals(exit);
            }
            all &= found;
            if (!found) {
                System.out.println("  TERMINAL manque : " + exit);
            }
        }
        expect("19. TERMINAL couvre chaque sortie de 2.B", all);
        expect("19. sans_interface et ok ne ferment pas", !RequestTrace.TERMINAL.contains(Code.SANS_INTERFACE)
                && !RequestTrace.TERMINAL.contains(Code.OK));
        expect("19. rappel : code fermé « rappel », étape de capture, pas une sortie", "rappel".equals(Code.RAPPEL.text)
                && !RequestTrace.TERMINAL.contains(Code.RAPPEL)
                && RequestTrace.line(at, 60, "abc-3", 5, Step.CAPTURE, Label.of(Code.RAPPEL)).endsWith("CAPTURE rappel"));
        boolean unique = true;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Code code : Code.values()) {
            unique &= seen.add(code.text) && code.text.matches("[a-z0-9_]{1,24}");
        }
        expect("vocabulaire : textes uniques, [a-z0-9_]{1,24}", unique);
        boolean keys = true;
        for (Key k : Key.values()) {
            keys &= k.text.matches("[a-z0-9]{1,4}");
        }
        expect("clés de nombres fixes (12)", keys && Key.values().length == 12);

        System.out.println(failures == 0 ? "RequestTraceCheck OK" : "RequestTraceCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** Classe de test dans app.jarvis. (nom permis). */
    static final class BadClass extends RuntimeException {
    }

    /** Nom minuscule : refusé. */
    @SuppressWarnings("checkstyle:TypeName")
    static final class lowercase extends RuntimeException {
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-100s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
