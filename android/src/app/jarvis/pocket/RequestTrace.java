package app.jarvis.pocket;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Vocabulaire FERMÉ et format de la trace durable des demandes (1.39, java pur, banc RequestTraceCheck). Structure
 * seule : heures, sources, étapes, codes, nombres nommés. Aucune chaîne libre n'y entre : un code est une constante
 * d'enum, une classe d'exception passe par {@link #classCode} (jamais son message), les nombres ont des clés fixes.
 */
final class RequestTrace {
    /** D'où vient la demande. */
    enum Source {
        MOT_EVEIL("mot_eveil"), BOUTON("bouton"), WIDGET("widget"), ASSISTANT("assistant"), SUITE("suite"),
        VEILLE("veille");

        final String text;

        Source(String text) {
            this.text = text;
        }
    }

    /** Étape atteinte. */
    enum Step { DEBUT, CAPTURE, TEXTE, GARDE, ROUTE, ETAT, ENVOI, HTTP, REPONSE, ERREUR, EVEIL, FIN }

    /** Codes (raisons fixes). */
    enum Code {
        PROCESSUS("processus"), OK("ok"), AUTRE("autre"),
        // causes de capture
        SILENCE("silence"), DUREE_MAXIMALE("duree_maximale"), AUCUNE_PAROLE("aucune_parole"),
        INTERROMPUE("interrompue"), ARRET_MANUEL("arret_manuel"),
        // moteur retenu
        PARAKEET("parakeet"), VOSK("vosk"), VOSK_SECOURS("vosk_secours"), VOSK_GARDE("vosk_garde"), PARLE("parle"),
        AUCUN("aucun"),
        // raisons de la garde de langue
        GARDE_OFF("off"), GARDE_VIDE("vide_garde"), GARDE_FRANCAIS("francais"),
        GARDE_PAS_DE_FRANCAIS_VOSK("pas_de_francais_vosk"), GARDE_BASCULE("bascule"),
        GARDE_VOSK_PEU_SUR("vosk_peu_sur"),
        // routes
        PAGE("page"), SANS_INTERFACE("sans_interface"),
        // sorties (FIN)
        JETEE("jetee"), CARTE_DISPARUE("carte_disparue"), RIEN_ENTENDU("rien_entendu"), ARRET("arret"),
        REJETE("rejete"), VERDICT("verdict"), COPILOTE("copilote"), VIDE("vide"), STOP("stop"), ECOUTE("ecoute"),
        FIL_AUDIO("fil_audio"), NON_APPAIRE("non_appaire"), SERVEUR_INJOIGNABLE("serveur_injoignable"),
        REFUS("refus"), RESEAU("reseau"), FINI("fini"), DELAI("delai"), ANNULE("annule"), SANS_SUITE("sans_suite"),
        // demandes rejetées avant toute capture
        ECOUTE_MUETTE("ecoute_muette"), DEMANDE_EXPIREE("demande_expiree"), ANNULEE("annulee"),
        VOIX_COUPEE("voix_coupee"), DICTEE_GOOGLE("dictee_google"), MODELES_PAS_PRETS("modeles_pas_prets"),
        IGNORE("ignore"),
        // 1.66 : sortie d'un ordre de silence (SILENCE est déjà la cause de capture « fin de parole »)
        ORDRE_SILENCE("ordre_silence"),
        // 1.81 : étape CAPTURE posée avant la capture neuve d'un rappel par le mot d'éveil (jamais une sortie)
        RAPPEL("rappel");

        final String text;

        Code(String text) {
            this.text = text;
        }
    }

    /** Clés fixes des nombres. */
    enum Key {
        N("n"), FR("fr"), EN("en"), AMB("amb"), VFR("vfr"), VFRS("vfrs"), VEN("ven"), V2("v2"), HTTP("http"),
        E1("e1"), E2("e2"), OK("ok");

        final String text;

        Key(String text) {
            this.text = text;
        }
    }

    /** Sorties qui ferment une tentative : seules valeurs permises pour un FIN. */
    static final Set<Code> TERMINAL = Collections.unmodifiableSet(EnumSet.of(Code.JETEE, Code.CARTE_DISPARUE,
            Code.RIEN_ENTENDU, Code.ARRET, Code.REJETE, Code.VERDICT, Code.COPILOTE, Code.VIDE, Code.STOP, Code.ECOUTE,
            Code.PAGE, Code.FIL_AUDIO, Code.NON_APPAIRE, Code.SERVEUR_INJOIGNABLE, Code.REFUS, Code.RESEAU, Code.FINI,
            Code.DELAI, Code.ANNULE, Code.SANS_SUITE, Code.ECOUTE_MUETTE, Code.DEMANDE_EXPIREE, Code.ANNULEE,
            Code.VOIX_COUPEE, Code.DICTEE_GOOGLE, Code.MODELES_PAS_PRETS, Code.IGNORE, Code.AUTRE, Code.ORDRE_SILENCE));

    private static final Pattern ID = Pattern.compile("[0-9a-z]{1,10}-[0-9]{1,9}");
    private static final Pattern CLASS_NAME = Pattern.compile("[A-Z][A-Za-z0-9_$]{0,59}");
    private static final String[] ALLOWED_PACKAGES = {"java.", "javax.", "android.", "org.json.", "app.jarvis."};
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx");

    private RequestTrace() {
    }

    /** Étiquette écrite après l'étape : un code fixe, une source, ou la classe d'une exception. Immuable. */
    static final class Label {
        private final String text;

        private Label(String text) {
            this.text = text;
        }

        static Label of(Code code) {
            return new Label(code.text);
        }

        static Label of(Source source) {
            return new Label(source.text);
        }

        /** Tentative rejetée d'une ligne : « source:code ». */
        static Label of(Source source, Code code) {
            return new Label(source.text + ":" + code.text);
        }

        String text() {
            return text;
        }
    }

    /** Nombre nommé (clé fixe). */
    static final class Num {
        final Key key;
        final long value;

        private Num(Key key, long value) {
            this.key = key;
            this.value = value;
        }

        static Num of(Key key, long value) {
            return new Num(key, value);
        }
    }

    /** Nom simple de la classe d'une exception, jamais son message ; « autre » hors paquets connus ou nom douteux. */
    static Label classCode(Throwable t) {
        if (t == null) {
            return Label.of(Code.AUTRE);
        }
        Class<?> type = t.getClass();
        String name = type.getSimpleName();
        boolean known = false;
        for (String prefix : ALLOWED_PACKAGES) {
            known |= type.getName().startsWith(prefix);
        }
        return known && CLASS_NAME.matcher(name).matches() ? new Label(name) : Label.of(Code.AUTRE);
    }

    /** Identifiant « processus-numéro » ; tout autre motif devient « ? ». */
    static String validId(String id) {
        return id != null && ID.matcher(id).matches() ? id : "?";
    }

    /** Une ligne : {@code heure #id +Nms étape étiquette [k=v …]}. */
    static String line(long wallMs, int offsetMinutes, String id, long sinceMs, Step step, Label label, Num... nums) {
        String time = OffsetDateTime.ofInstant(Instant.ofEpochMilli(wallMs), ZoneOffset.ofTotalSeconds(offsetMinutes * 60))
                .format(TIME);
        StringBuilder out = new StringBuilder(time).append(" #").append(validId(id)).append(" +")
                .append(Math.max(0, sinceMs)).append("ms ").append(step.name()).append(' ').append(label.text);
        for (Num num : nums) {
            out.append(' ').append(num.key.text).append('=').append(num.value);
        }
        return out.toString();
    }
}
