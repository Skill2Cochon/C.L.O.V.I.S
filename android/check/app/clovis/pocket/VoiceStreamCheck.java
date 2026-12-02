package app.clovis.pocket;

import app.clovis.pocket.VoiceStream.Decision;
import app.clovis.pocket.VoiceStream.Level;
import app.clovis.pocket.VoiceStream.State;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Banc Java pur (1.45) de {@link VoiceStream} : chaque choix et son flux, règles 4 à 8 du plan une par une puis
 * combinées, copilote spontané, {@code keep}, bip = voix sur tous les états, aucune clé de flux pour le multimédia,
 * ligne de journal au caractère près (sous une langue par défaut à chiffres arabes), compte par raison.
 * Compilé avec android.jar pour comparer les constantes recopiées à celles du SDK (constantes de compilation :
 * android.jar n'est jamais chargé). usage : VoiceStreamCheck
 */
public final class VoiceStreamCheck {
    private static final Pattern LINE = Pattern.compile(
            "^voix : choix (ring|notification|alarm|media), flux [2345], raison [a-z_]+, niveau \\d+ sur \\d+$");
    private static int failures;
    private static int total;

    private VoiceStreamCheck() {
    }

    public static void main(String[] args) {
        // Une langue par défaut à chiffres non latins : tout formatage qui oublierait Locale.ROOT casse le banc.
        Locale.setDefault(Locale.forLanguageTag("ar-SA-u-nu-arab"));
        constantCases();
        choiceCases();
        ringerCases();
        dndCases();
        alarmDndCases();
        zeroCases();
        callCases();
        headsetCases();
        combinedCases();
        spontaneousCases();
        keepCases();
        paramsCases();
        beepAndInvariantCases();
        logLineCases();
        tallyCases();
        reviewCases();
        System.out.println(failures == 0 ? "VoiceStreamCheck OK (" + total + " cas)"
                : "VoiceStreamCheck : " + failures + " échec(s) sur " + total);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        total++;
        if (!ok) {
            failures++;
            System.out.println("ECHEC : " + label);
        }
    }

    /** Téléphone d’essai à l'étape 0 : sonnerie normale, Ne pas déranger coupé, 7/7, 2/7, 1/7, multimédia 1/25. */
    private static State normal() {
        return new State(0, 2, 1, VoiceStream.ALARMS_UNKNOWN, false,
                Level.of(7, 7), Level.of(2, 7), Level.of(1, 7), Level.of(1, 25));
    }

    /** Vrai si la décision est : ce flux final, ce numéro de flux, cette raison. */
    private static boolean is(Decision d, String stream, int type, String reason) {
        return d != null && stream.equals(d.stream) && d.streamType == type && reason.equals(d.reason);
    }

    private static boolean isMedia(Decision d, String reason) {
        return is(d, "media", 3, reason) && !d.hasStreamKey() && d.params().isEmpty();
    }

    private static Decision voice(String choice, State state) {
        return VoiceStream.decide(choice, state, false);
    }

    // ------------------------------------------------------------------ constantes

    private static void constantCases() {
        expect("flux recopiés = SDK (sonnerie 2, multimédia 3, alarmes 4, notifications 5)",
                VoiceStream.STREAM_RING == android.media.AudioManager.STREAM_RING
                        && VoiceStream.STREAM_MUSIC == android.media.AudioManager.STREAM_MUSIC
                        && VoiceStream.STREAM_ALARM == android.media.AudioManager.STREAM_ALARM
                        && VoiceStream.STREAM_NOTIFICATION == android.media.AudioManager.STREAM_NOTIFICATION
                        && VoiceStream.STREAM_RING == 2 && VoiceStream.STREAM_MUSIC == 3
                        && VoiceStream.STREAM_ALARM == 4 && VoiceStream.STREAM_NOTIFICATION == 5);
        expect("multimédia = flux par défaut du moteur de synthèse (la 1.43)",
                VoiceStream.STREAM_MUSIC == android.speech.tts.TextToSpeech.Engine.DEFAULT_STREAM);
        expect("clé du flux = TextToSpeech.Engine.KEY_PARAM_STREAM",
                VoiceStream.PARAM_STREAM.equals(android.speech.tts.TextToSpeech.Engine.KEY_PARAM_STREAM)
                        && "streamType".equals(VoiceStream.PARAM_STREAM));
        expect("mode audio et mode de sonnerie recopiés = SDK",
                VoiceStream.MODE_NORMAL == android.media.AudioManager.MODE_NORMAL
                        && VoiceStream.RINGER_SILENT == android.media.AudioManager.RINGER_MODE_SILENT
                        && VoiceStream.RINGER_VIBRATE == android.media.AudioManager.RINGER_MODE_VIBRATE
                        && VoiceStream.RINGER_NORMAL == android.media.AudioManager.RINGER_MODE_NORMAL);
        expect("filtres Ne pas déranger recopiés = SDK",
                VoiceStream.FILTER_ALL == android.app.NotificationManager.INTERRUPTION_FILTER_ALL
                        && VoiceStream.FILTER_PRIORITY == android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        && VoiceStream.FILTER_NONE == android.app.NotificationManager.INTERRUPTION_FILTER_NONE
                        && VoiceStream.FILTER_ALARMS == android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS);
        expect("bit des alarmes de la politique = SDK (32)", VoiceStream.PRIORITY_CATEGORY_ALARMS
                == android.app.NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS
                && VoiceStream.PRIORITY_CATEGORY_ALARMS == 32);
        expect("mêmes constantes que CopilotQuiet (une seule lecture du téléphone)",
                VoiceStream.MODE_NORMAL == CopilotQuiet.MODE_NORMAL
                        && VoiceStream.RINGER_NORMAL == CopilotQuiet.RINGER_MODE_NORMAL
                        && VoiceStream.FILTER_ALL == CopilotQuiet.INTERRUPTION_FILTER_ALL);
        expect("raisons : liste fermée du plan, dans son ordre", VoiceStream.REASONS.equals(java.util.List.of(
                "choix", "silencieux", "vibreur", "npd", "npd_alarme", "appel", "casque", "zero", "media")));
        expect("choix : quatre valeurs, défaut ring", VoiceStream.CHOICES.equals(java.util.List.of(
                "ring", "notification", "alarm", "media")) && "ring".equals(VoiceStream.DEFAULT_CHOICE));
    }

    // ------------------------------------------------------------------ chaque choix -> flux

    private static void choiceCases() {
        State s = normal();
        Decision ring = voice("ring", s);
        expect("ring -> flux 2, raison choix, clé posée", is(ring, "ring", 2, "choix") && ring.hasStreamKey());
        expect("ring -> niveau du flux de sonnerie (7 sur 7)", ring.level == 7 && ring.max == 7);
        Decision notification = voice("notification", s);
        expect("notification -> flux 5, raison choix", is(notification, "notification", 5, "choix")
                && notification.hasStreamKey() && notification.level == 2 && notification.max == 7);
        Decision alarm = voice("alarm", s);
        expect("alarm -> flux 4, raison choix", is(alarm, "alarm", 4, "choix") && alarm.hasStreamKey()
                && alarm.level == 1 && alarm.max == 7);
        Decision media = voice("media", s);
        expect("media -> aucune clé de flux, raison media (la 1.43)", isMedia(media, "media")
                && media.level == 1 && media.max == 25);
        expect("le réglage choisi est rendu tel quel", "ring".equals(ring.choice)
                && "notification".equals(notification.choice) && "alarm".equals(alarm.choice)
                && "media".equals(media.choice));
        for (String bad : new String[] {"", " ring", "Ring", "RING", "voice_call", "music", "sonnerie", "2", "null"}) {
            Decision d = voice(bad, s);
            expect("valeur inconnue « " + bad + " » -> ring", is(d, "ring", 2, "choix") && "ring".equals(d.choice));
            expect("valeur inconnue « " + bad + " » refusée par parseChoice", VoiceStream.parseChoice(bad) == null);
        }
        expect("valeur absente (null) -> ring", is(voice(null, s), "ring", 2, "choix")
                && VoiceStream.parseChoice(null) == null && "ring".equals(VoiceStream.choiceOrDefault(null)));
        for (String ok : new String[] {"ring", "notification", "alarm", "media"}) {
            expect("parseChoice accepte " + ok, ok.equals(VoiceStream.parseChoice(ok))
                    && ok.equals(VoiceStream.choiceOrDefault(ok)));
        }
        expect("état illisible (null) : multimédia, raison zero, niveau 0 sur 0", isMedia(voice("ring", null), "zero")
                && voice("ring", null).level == 0 && voice("ring", null).max == 0);
        expect("état illisible (null) et choix media : raison media", isMedia(voice("media", null), "media"));
    }

    // ------------------------------------------------------------------ règle 4 : silencieux, vibreur

    private static void ringerCases() {
        State silent = normal().withRingerMode(0);
        State vibrate = normal().withRingerMode(1);
        expect("règle 4 : ring en silencieux -> multimédia, raison silencieux", isMedia(voice("ring", silent),
                "silencieux"));
        expect("règle 4 : ring en vibreur -> multimédia, raison vibreur", isMedia(voice("ring", vibrate), "vibreur"));
        expect("règle 4 : notification en silencieux -> multimédia", isMedia(voice("notification", silent),
                "silencieux"));
        expect("règle 4 : notification en vibreur -> multimédia", isMedia(voice("notification", vibrate), "vibreur"));
        expect("règle 4 : repli = niveau du multimédia (1 sur 25)", voice("ring", vibrate).level == 1
                && voice("ring", vibrate).max == 25);
        expect("règle 4 : alarm en silencieux reste sur les alarmes", is(voice("alarm", silent), "alarm", 4, "choix"));
        expect("règle 4 : alarm en vibreur reste sur les alarmes", is(voice("alarm", vibrate), "alarm", 4, "choix"));
        expect("règle 4 : media en vibreur -> raison media (pas un repli)", isMedia(voice("media", vibrate), "media"));
        expect("règle 4 : mode de sonnerie inconnu (7) -> multimédia, raison silencieux",
                isMedia(voice("ring", normal().withRingerMode(7)), "silencieux"));
        expect("règle 4 : mode de sonnerie normal -> choix gardé", is(voice("ring", normal().withRingerMode(2)),
                "ring", 2, "choix"));
    }

    // ------------------------------------------------------------------ règle 5 : Ne pas déranger

    private static void dndCases() {
        for (int filter : new int[] {0, 2, 3, 4, 9}) {
            State s = normal().withInterruptionFilter(filter).withAlarmPolicy(VoiceStream.ALARMS_ALLOWED);
            expect("règle 5 : ring, filtre " + filter + " -> multimédia, raison npd", isMedia(voice("ring", s), "npd"));
            expect("règle 5 : notification, filtre " + filter + " -> multimédia, raison npd",
                    isMedia(voice("notification", s), "npd"));
        }
        State all = normal().withInterruptionFilter(1);
        expect("règle 5 : filtre « tout » -> choix gardé", is(voice("ring", all), "ring", 2, "choix")
                && is(voice("notification", all), "notification", 5, "choix"));
        expect("règle 5 : media sous Ne pas déranger -> raison media", isMedia(voice("media",
                normal().withInterruptionFilter(2)), "media"));
    }

    // ------------------------------------------------------------------ règle 5 bis : alarmes et Ne pas déranger

    private static void alarmDndCases() {
        State priority = normal().withInterruptionFilter(2);
        expect("règle 5 bis : alarm, priorité, alarmes permises -> alarmes",
                is(voice("alarm", priority.withAlarmPolicy(VoiceStream.ALARMS_ALLOWED)), "alarm", 4, "choix"));
        expect("règle 5 bis : alarm, priorité, alarmes non permises -> multimédia, raison npd_alarme",
                isMedia(voice("alarm", priority.withAlarmPolicy(VoiceStream.ALARMS_BLOCKED)), "npd_alarme"));
        expect("règle 5 bis : alarm, priorité, lecture de la politique en échec -> multimédia",
                isMedia(voice("alarm", priority.withAlarmPolicy(VoiceStream.ALARMS_UNKNOWN)), "npd_alarme"));
        expect("règle 5 bis : alarm, priorité, politique à valeur imprévue (7) -> multimédia",
                isMedia(voice("alarm", priority.withAlarmPolicy(7)), "npd_alarme"));
        State none = normal().withInterruptionFilter(3);
        expect("règle 5 bis : alarm, silence total, même alarmes permises -> multimédia",
                isMedia(voice("alarm", none.withAlarmPolicy(VoiceStream.ALARMS_ALLOWED)), "npd_alarme"));
        State alarmsOnly = normal().withInterruptionFilter(4);
        expect("règle 5 bis : alarm, « alarmes seulement », alarmes permises -> alarmes",
                is(voice("alarm", alarmsOnly.withAlarmPolicy(VoiceStream.ALARMS_ALLOWED)), "alarm", 4, "choix"));
        expect("règle 5 bis : alarm, « alarmes seulement », lecture en échec -> multimédia",
                isMedia(voice("alarm", alarmsOnly.withAlarmPolicy(VoiceStream.ALARMS_UNKNOWN)), "npd_alarme"));
        expect("règle 5 bis : alarm, filtre inconnu (0), on ne peut pas savoir -> multimédia",
                isMedia(voice("alarm", normal().withInterruptionFilter(0).withAlarmPolicy(VoiceStream.ALARMS_ALLOWED)),
                        "npd_alarme"));
        expect("règle 5 bis : alarm, filtre « tout » : la politique ne compte pas",
                is(voice("alarm", normal().withAlarmPolicy(VoiceStream.ALARMS_BLOCKED)), "alarm", 4, "choix")
                        && is(voice("alarm", normal().withAlarmPolicy(VoiceStream.ALARMS_UNKNOWN)), "alarm", 4,
                        "choix"));
        expect("politique lue : bit des alarmes présent -> permises", VoiceStream.alarmPolicy(true, 32)
                == VoiceStream.ALARMS_ALLOWED && VoiceStream.alarmPolicy(true, 32 | 4 | 1) == VoiceStream.ALARMS_ALLOWED);
        expect("politique lue : bit des alarmes absent -> non permises", VoiceStream.alarmPolicy(true, 0)
                == VoiceStream.ALARMS_BLOCKED && VoiceStream.alarmPolicy(true, 64 | 16) == VoiceStream.ALARMS_BLOCKED);
        expect("politique illisible (exception, lecture refusée) -> inconnue, quel que soit le nombre",
                VoiceStream.alarmPolicy(false, 32) == VoiceStream.ALARMS_UNKNOWN
                        && VoiceStream.alarmPolicy(false, 0) == VoiceStream.ALARMS_UNKNOWN);
    }

    // ------------------------------------------------------------------ règle 6 : curseur à zéro ou coupé

    private static void zeroCases() {
        expect("règle 6 : sonnerie à 0 -> multimédia, raison zero", isMedia(voice("ring",
                normal().withLevel("ring", Level.of(0, 7))), "zero"));
        expect("règle 6 : sonnerie coupée (mute) -> multimédia, raison zero", isMedia(voice("ring",
                normal().withLevel("ring", new Level(5, 7, true))), "zero"));
        expect("règle 6 : notifications à 0 -> multimédia", isMedia(voice("notification",
                normal().withLevel("notification", Level.of(0, 7))), "zero"));
        expect("règle 6 : notifications coupées -> multimédia", isMedia(voice("notification",
                normal().withLevel("notification", new Level(2, 7, true))), "zero"));
        expect("règle 6 : alarmes à 0 -> multimédia", isMedia(voice("alarm",
                normal().withLevel("alarm", Level.of(0, 7))), "zero"));
        expect("règle 6 : alarmes coupées -> multimédia", isMedia(voice("alarm",
                normal().withLevel("alarm", new Level(3, 7, true))), "zero"));
        expect("règle 6 : niveau illisible (-1) compté comme zéro", isMedia(voice("ring",
                normal().withLevel("ring", Level.of(-1, 7))), "zero"));
        expect("règle 6 : niveau 1 sur 7 suffit", is(voice("ring", normal().withLevel("ring", Level.of(1, 7))),
                "ring", 2, "choix"));
        State others = normal().withLevel("notification", Level.of(0, 7)).withLevel("alarm", Level.of(0, 7))
                .withLevel("media", Level.of(0, 25));
        expect("règle 6 : seul le curseur CHOISI compte (les autres à 0 ne changent rien)",
                is(voice("ring", others), "ring", 2, "choix"));
        Decision mediaZero = voice("media", others);
        expect("multimédia à 0 : toujours le multimédia (Clovis ne monte aucun volume)", isMedia(mediaZero, "media")
                && mediaZero.level == 0 && mediaZero.max == 25);
        Level negative = new Level(-3, -9, false);
        expect("niveaux bornés à 0 (jamais de nombre négatif au journal)", negative.now == 0 && negative.max == 0
                && !negative.audible() && Level.of(3, 7).audible() && !new Level(3, 7, true).audible());
    }

    // ------------------------------------------------------------------ règle 7 : appel, sonnerie entrante

    private static void callCases() {
        for (int mode : new int[] {1, 2, 3, 4, 5, 6, -1, -2}) {
            State s = normal().withAudioMode(mode);
            expect("règle 7 : mode " + mode + ", ring -> multimédia, raison appel", isMedia(voice("ring", s), "appel"));
            expect("règle 7 : mode " + mode + ", notification -> multimédia", isMedia(voice("notification", s),
                    "appel"));
            expect("règle 7 : mode " + mode + ", alarm -> multimédia", isMedia(voice("alarm", s), "appel"));
            expect("règle 7 : mode " + mode + ", media -> raison media", isMedia(voice("media", s), "media"));
        }
    }

    // ------------------------------------------------------------------ règle 8 : casque

    private static void headsetCases() {
        State s = normal().withHeadset(true);
        expect("règle 8 : casque, ring -> multimédia, raison casque", isMedia(voice("ring", s), "casque"));
        expect("règle 8 : casque, notification -> multimédia", isMedia(voice("notification", s), "casque"));
        expect("règle 8 : casque, alarm -> multimédia", isMedia(voice("alarm", s), "casque"));
        expect("règle 8 : casque, media -> raison media", isMedia(voice("media", s), "media"));
        int[] headsets = {
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            android.media.AudioDeviceInfo.TYPE_USB_DEVICE, android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO, android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
            android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER, android.media.AudioDeviceInfo.TYPE_BLE_BROADCAST,
            android.media.AudioDeviceInfo.TYPE_HEARING_AID,
        };
        for (int type : headsets) {
            expect("règle 8 : type de sortie " + type + " = casque", VoiceStream.headsetType(type)
                    && VoiceStream.anyHeadset(new int[] {2, type}));
        }
        int[] builtIn = {
            android.media.AudioDeviceInfo.TYPE_UNKNOWN, android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
            android.media.AudioDeviceInfo.TYPE_TELEPHONY, android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX,
            android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC, android.media.AudioDeviceInfo.TYPE_BUS, -1, 999,
        };
        for (int type : builtIn) {
            expect("règle 8 : type de sortie " + type + " n'est pas un casque", !VoiceStream.headsetType(type));
        }
        expect("règle 8 : sorties d'un téléphone seul (écouteur, haut-parleur, téléphonie) -> pas de casque",
                !VoiceStream.anyHeadset(new int[] {1, 2, 24, 18}));
        expect("règle 8 : aucune sortie lue (liste vide ou null) -> pas de casque",
                !VoiceStream.anyHeadset(new int[0]) && !VoiceStream.anyHeadset(null));
    }

    // ------------------------------------------------------------------ règles combinées

    private static void combinedCases() {
        expect("silencieux + casque -> raison casque", isMedia(voice("ring",
                normal().withRingerMode(0).withHeadset(true)), "casque"));
        expect("appel + alarme -> raison appel", isMedia(voice("alarm", normal().withAudioMode(2)), "appel"));
        expect("appel + casque + silencieux + Ne pas déranger -> raison appel", isMedia(voice("ring",
                normal().withAudioMode(2).withHeadset(true).withRingerMode(0).withInterruptionFilter(3)), "appel"));
        expect("vibreur + Ne pas déranger -> raison vibreur", isMedia(voice("ring",
                normal().withRingerMode(1).withInterruptionFilter(2)), "vibreur"));
        expect("vibreur + sonnerie à 0 -> raison vibreur", isMedia(voice("ring",
                normal().withRingerMode(1).withLevel("ring", Level.of(0, 7))), "vibreur"));
        expect("Ne pas déranger + sonnerie à 0 -> raison npd", isMedia(voice("ring",
                normal().withInterruptionFilter(2).withLevel("ring", Level.of(0, 7))), "npd"));
        State dndAllowed = normal().withInterruptionFilter(2).withAlarmPolicy(VoiceStream.ALARMS_ALLOWED);
        expect("alarme + Ne pas déranger avec alarmes permises + silencieux -> alarmes",
                is(voice("alarm", dndAllowed.withRingerMode(0)), "alarm", 4, "choix"));
        expect("alarme + Ne pas déranger avec alarmes permises + alarmes à 0 -> raison zero",
                isMedia(voice("alarm", dndAllowed.withLevel("alarm", Level.of(0, 7))), "zero"));
        expect("alarme + Ne pas déranger sans alarmes permises + alarmes à 0 -> raison npd_alarme",
                isMedia(voice("alarm", normal().withInterruptionFilter(2).withAlarmPolicy(VoiceStream.ALARMS_BLOCKED)
                        .withLevel("alarm", Level.of(0, 7))), "npd_alarme"));
        expect("alarme + Ne pas déranger sans alarmes permises + casque -> raison casque",
                isMedia(voice("alarm", normal().withInterruptionFilter(2).withAlarmPolicy(VoiceStream.ALARMS_BLOCKED)
                        .withHeadset(true)), "casque"));
        expect("alarme + appel + lecture de politique en échec -> raison appel",
                isMedia(voice("alarm", normal().withAudioMode(1).withInterruptionFilter(2)), "appel"));
        expect("casque + sonnerie à 0 -> raison casque", isMedia(voice("ring",
                normal().withHeadset(true).withLevel("ring", Level.of(0, 7))), "casque"));
    }

    // ------------------------------------------------------------------ reprise après relecture (23/11)

    private static void reviewCases() {
        // Régression D2 : réglage « media » = la 1.43, sans lire l'état du téléphone (bip) ou avec le seul curseur (voix).
        expect("media sans état lu (bip) : flux 3, aucune clé", isMedia(VoiceStream.decide("media", null, false), "media")
                && VoiceStream.beepStream("media", null, false) == 3 && VoiceStream.beepStream("media", null, true) == 3);
        State only = State.mediaOnly(Level.of(1, 25));
        Decision d = VoiceStream.decide("media", only, false);
        expect("media avec le seul curseur du multimédia : même décision, niveau au journal", isMedia(d, "media")
                && "voix : choix media, flux 3, raison media, niveau 1 sur 25".equals(d.logLine()));
        expect("media, curseur seul = media, état complet (même ligne de journal)",
                d.logLine().equals(VoiceStream.decide("media", normal(), false).logLine()));
        for (String choice : new String[] {"ring", "notification", "alarm", "autre", null}) {
            for (int sp = 0; sp <= 1; sp++) {
                expect("curseur seul avec le choix " + choice + " : jamais de clé de flux (état partiel = multimédia)",
                        !VoiceStream.decide(choice, only, sp == 1).hasStreamKey());
            }
        }
        expect("curseur seul absent : niveau 0 sur 0, toujours le multimédia",
                isMedia(VoiceStream.decide("media", State.mediaOnly(null), false), "media"));
        // Son m2 : la page lit aussi une notification sans qu'on lui demande ; cette lecture est « spontanée ».
        expect("préfixe de la lecture d'une notification par la page", "Notification. ".equals(
                VoiceStream.PAGE_NOTIFICATION_PREFIX));
        expect("page : lecture d'une notification -> spontanée", VoiceStream.pageSpontaneous("Notification. Titre. Texte"));
        expect("page : réponse de Clovis -> pas spontanée", !VoiceStream.pageSpontaneous("Il est dix heures.")
                && !VoiceStream.pageSpontaneous("Notification reçue de la banque.")
                && !VoiceStream.pageSpontaneous("notification. en minuscules") && !VoiceStream.pageSpontaneous("Notification.")
                && !VoiceStream.pageSpontaneous("  Notification. après des espaces"));
        expect("page : texte vide ou absent -> pas spontané", !VoiceStream.pageSpontaneous("")
                && !VoiceStream.pageSpontaneous(null));
        expect("page : notification lue en alarm -> sonnerie, jamais les alarmes", is(VoiceStream.decide("alarm", normal(),
                VoiceStream.pageSpontaneous("Notification. Titre. Texte")), "ring", 2, "choix"));
        expect("page : réponse en alarm -> alarmes", is(VoiceStream.decide("alarm", normal(),
                VoiceStream.pageSpontaneous("Voici la réponse.")), "alarm", 4, "choix"));
    }

    // ------------------------------------------------------------------ copilote spontané

    private static void spontaneousCases() {
        State s = normal();
        Decision d = VoiceStream.decide("alarm", s, true);
        expect("spontané en alarm -> flux de sonnerie (jamais les alarmes)", is(d, "ring", 2, "choix")
                && d.level == 7 && d.max == 7);
        expect("spontané en alarm : le réglage rendu reste alarm", "alarm".equals(d.choice));
        expect("réponse à une demande en alarm -> alarmes", is(VoiceStream.decide("alarm", s, false), "alarm", 4,
                "choix"));
        expect("spontané en alarm, vibreur -> multimédia, raison vibreur (règles de ring)",
                isMedia(VoiceStream.decide("alarm", s.withRingerMode(1), true), "vibreur"));
        expect("spontané en alarm, silencieux -> multimédia, raison silencieux",
                isMedia(VoiceStream.decide("alarm", s.withRingerMode(0), true), "silencieux"));
        expect("spontané en alarm, Ne pas déranger avec alarmes permises -> multimédia, raison npd",
                isMedia(VoiceStream.decide("alarm", s.withInterruptionFilter(2)
                        .withAlarmPolicy(VoiceStream.ALARMS_ALLOWED), true), "npd"));
        expect("spontané en alarm, sonnerie à 0 (alarmes à 5) -> multimédia, raison zero",
                isMedia(VoiceStream.decide("alarm", s.withLevel("ring", Level.of(0, 7))
                        .withLevel("alarm", Level.of(5, 7)), true), "zero"));
        expect("spontané en alarm, alarmes à 0 (sonnerie à 7) -> sonnerie",
                is(VoiceStream.decide("alarm", s.withLevel("alarm", Level.of(0, 7)), true), "ring", 2, "choix"));
        expect("spontané en alarm, appel -> multimédia, raison appel",
                isMedia(VoiceStream.decide("alarm", s.withAudioMode(2), true), "appel"));
        expect("spontané en ring = réponse en ring", is(VoiceStream.decide("ring", s, true), "ring", 2, "choix"));
        expect("spontané en notification = réponse en notification",
                is(VoiceStream.decide("notification", s, true), "notification", 5, "choix"));
        expect("spontané en media -> multimédia, raison media", isMedia(VoiceStream.decide("media", s, true), "media"));
    }

    // ------------------------------------------------------------------ keep (règle 7 bis)

    private static void keepCases() {
        State s = normal();
        expect("keep : sonnerie, mode normal -> la voix continue", VoiceStream.keep("ring", s));
        expect("keep : sonnerie, le mode passe à 1 (sonnerie entrante) -> stop", !VoiceStream.keep("ring",
                s.withAudioMode(1)));
        expect("keep : notifications, mode 2 (appel) -> stop", !VoiceStream.keep("notification", s.withAudioMode(2)));
        expect("keep : alarmes, mode 3 (appel par Internet) -> stop", !VoiceStream.keep("alarm", s.withAudioMode(3)));
        expect("keep : alarmes, mode normal -> la voix continue", VoiceStream.keep("alarm", s)
                && VoiceStream.keep("notification", s));
        for (int mode : new int[] {0, 1, 2, 3, 4}) {
            expect("keep : multimédia, mode " + mode + " -> jamais coupé (la 1.43)", VoiceStream.keep("media",
                    s.withAudioMode(mode)) && VoiceStream.keep("media", mode));
        }
        expect("keep : seul le mode compte (vibreur, casque, Ne pas déranger en pleine phrase : la voix continue)",
                VoiceStream.keep("ring", s.withRingerMode(1).withHeadset(true).withInterruptionFilter(3)));
        expect("keep par le mode seul : mêmes réponses", VoiceStream.keep("ring", 0) && !VoiceStream.keep("ring", 1)
                && !VoiceStream.keep("alarm", 2) && VoiceStream.keep("notification", 0));
        expect("keep : état illisible sur un flux autre que le multimédia -> stop", !VoiceStream.keep("ring", null)
                && VoiceStream.keep("media", null));
        expect("keep : flux inconnu ou null, mode d'appel -> stop", !VoiceStream.keep("zzz", 2)
                && !VoiceStream.keep(null, 2) && VoiceStream.keep(null, 0));
        Decision d = voice("ring", s);
        expect("keep suit le flux final de la décision", VoiceStream.keep(d.stream, s)
                && !VoiceStream.keep(d.stream, s.withAudioMode(1)));
    }

    // ------------------------------------------------------------------ Bundle d'un morceau : la clé du flux

    private static void paramsCases() {
        State s = normal();
        expect("morceau ring : une seule clé, streamType = 2", voice("ring", s).params().equals(Map.of("streamType", 2)));
        expect("morceau notification : streamType = 5", voice("notification", s).params()
                .equals(Map.of("streamType", 5)));
        expect("morceau alarm : streamType = 4", voice("alarm", s).params().equals(Map.of("streamType", 4)));
        expect("morceau media : AUCUNE clé de flux", voice("media", s).params().isEmpty()
                && !voice("media", s).params().containsKey("streamType") && !voice("media", s).hasStreamKey());
        expect("repli (ring en vibreur) : AUCUNE clé de flux", voice("ring", s.withRingerMode(1)).params().isEmpty()
                && !voice("ring", s.withRingerMode(1)).hasStreamKey());
        Map<String, Integer> first = voice("ring", s).params();
        Map<String, Integer> second = voice("media", s).params();
        expect("une phrase ring puis un morceau media : le second n'a pas la clé (rien n'est gardé)",
                first.containsKey("streamType") && second.isEmpty());
        Map<String, Integer> third = voice("ring", s.withRingerMode(1)).params();
        Map<String, Integer> fourth = voice("ring", s).params();
        expect("ring, puis repli, puis ring : la clé revient, le repli n'en a pas", third.isEmpty()
                && fourth.equals(Map.of("streamType", 2)));
        boolean readOnly;
        try {
            first.put("streamType", 4);
            readOnly = false;
        } catch (UnsupportedOperationException e) {
            readOnly = true;
        }
        expect("paramètres d'un morceau non modifiables", readOnly);
        expect("jamais le flux 3 dans une clé (le multimédia passe par l'absence de clé)",
                !voice("media", s).params().containsValue(3) && !voice("ring", s.withHeadset(true)).params()
                        .containsValue(3));
    }

    // ------------------------------------------------------------------ bip = voix, et propriétés sur tous les états

    private static void beepAndInvariantCases() {
        String[] choices = {"ring", "notification", "alarm", "media", null, "zzz"};
        int[] modes = {0, 1, 2, 3, -2};
        int[] ringers = {0, 1, 2};
        int[] filters = {0, 1, 2, 3, 4};
        int[] policies = {VoiceStream.ALARMS_UNKNOWN, VoiceStream.ALARMS_BLOCKED, VoiceStream.ALARMS_ALLOWED};
        Level[] levels = {Level.of(0, 7), Level.of(5, 7), new Level(5, 7, true)};
        int states = 0;
        int beepDiffers = 0, badReason = 0, badLine = 0, louderThanAllowed = 0, missedChoice = 0, alarmSpontaneous = 0,
                keyMismatch = 0, mediaChanged = 0, reasonMismatch = 0, direct = 0;
        for (String choice : choices) {
            for (int mode : modes) {
                for (int ringer : ringers) {
                    for (int filter : filters) {
                        for (int policy : policies) {
                            for (int mask = 0; mask < 2 * 27; mask++) {
                                boolean headset = mask >= 27;
                                Level ring = levels[mask % 3];
                                Level notification = levels[(mask / 3) % 3];
                                Level alarm = levels[(mask / 9) % 3];
                                State s = new State(mode, ringer, filter, policy, headset, ring, notification, alarm,
                                        Level.of(1, 25));
                                for (int sp = 0; sp < 2; sp++) {
                                    boolean spontaneous = sp == 1;
                                    states++;
                                    Decision d = VoiceStream.decide(choice, s, spontaneous);
                                    String chosen = VoiceStream.choiceOrDefault(choice);
                                    String wanted = spontaneous && "alarm".equals(chosen) ? "ring" : chosen;
                                    boolean media = "media".equals(d.stream);
                                    beepDiffers += VoiceStream.beepStream(choice, s, spontaneous) == d.streamType ? 0 : 1;
                                    badReason += VoiceStream.REASONS.contains(d.reason)
                                            && VoiceStream.CHOICES.contains(d.stream) && chosen.equals(d.choice) ? 0 : 1;
                                    badLine += LINE.matcher(d.logLine()).matches() ? 0 : 1;
                                    keyMismatch += d.hasStreamKey() == !media && d.params().isEmpty() == media
                                            && (media ? d.streamType == 3 : d.params().get("streamType") == d.streamType)
                                            ? 0 : 1;
                                    alarmSpontaneous += spontaneous && "alarm".equals(d.stream) ? 1 : 0;
                                    mediaChanged += "media".equals(chosen) && !("media".equals(d.reason) && media) ? 1 : 0;
                                    reasonMismatch += "choix".equals(d.reason) == !media
                                            && "media".equals(d.reason) == "media".equals(chosen) ? 0 : 1;
                                    boolean free = mode == 0 && !headset && !"media".equals(wanted)
                                            && s.level(wanted).audible() && ("alarm".equals(wanted)
                                            ? filter == 1 || ((filter == 2 || filter == 4) && policy == 1)
                                            : ringer == 2 && filter == 1);
                                    if (!media) {
                                        direct++;
                                        louderThanAllowed += free && wanted.equals(d.stream) && d.level > 0 ? 0 : 1;
                                    } else {
                                        missedChoice += free ? 1 : 0;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        expect("tous les états couverts (" + states + ")", states == 6 * 5 * 3 * 5 * 3 * 54 * 2);
        expect("des états gardent le flux choisi et d'autres se replient (le banc voit les deux)",
                direct > 0 && direct < states);
        expect("bip et voix ont toujours le même flux final (tous les états)", beepDiffers == 0);
        expect("raison, flux final et réglage toujours dans les listes fermées", badReason == 0);
        expect("ligne de journal toujours au format fermé", badLine == 0);
        expect("clé de flux présente si et seulement si le flux final n'est pas le multimédia", keyMismatch == 0);
        expect("une phrase spontanée ne sort jamais sur les alarmes", alarmSpontaneous == 0);
        expect("choix media : toujours le multimédia, raison media, sans clé (la 1.43)", mediaChanged == 0);
        expect("raison choix <=> flux choisi gardé ; raison media <=> réglage media", reasonMismatch == 0);
        expect("jamais un autre flux que le multimédia en appel, casque, silence, Ne pas déranger ou à zéro",
                louderThanAllowed == 0);
        expect("jamais de repli quand rien ne l'impose", missedChoice == 0);
        State s = normal();
        expect("bip en ring : flux 2 ; en notification : 5 ; en alarm : 4", VoiceStream.beepStream("ring", s, false) == 2
                && VoiceStream.beepStream("notification", s, false) == 5
                && VoiceStream.beepStream("alarm", s, false) == 4);
        expect("bip en media : flux 3, comme le ToneGenerator de la 1.43", VoiceStream.beepStream("media", s, false) == 3
                && VoiceStream.beepStream("media", s, false) == android.media.AudioManager.STREAM_MUSIC);
        expect("bip en vibreur : flux 3 (même repli que la voix)",
                VoiceStream.beepStream("ring", s.withRingerMode(1), false) == 3);
        expect("bip d'une question spontanée en alarm : flux 2, comme la voix",
                VoiceStream.beepStream("alarm", s, true) == 2 && VoiceStream.beepStream("alarm", s, false) == 4);
        expect("bip, état illisible : flux 3", VoiceStream.beepStream("ring", null, false) == 3);
    }

    // ------------------------------------------------------------------ journal

    private static void logLineCases() {
        State s = normal().withLevel("ring", Level.of(5, 7));
        expect("journal, choix gardé, au caractère près", "voix : choix ring, flux 2, raison choix, niveau 5 sur 7"
                .equals(voice("ring", s).logLine()));
        expect("journal, repli en vibreur : flux 3 et niveau du multimédia",
                "voix : choix ring, flux 3, raison vibreur, niveau 1 sur 25"
                        .equals(voice("ring", s.withRingerMode(1)).logLine()));
        expect("journal, notification", "voix : choix notification, flux 5, raison choix, niveau 2 sur 7"
                .equals(voice("notification", s).logLine()));
        expect("journal, alarm sous Ne pas déranger sans alarmes",
                "voix : choix alarm, flux 3, raison npd_alarme, niveau 1 sur 25"
                        .equals(voice("alarm", s.withInterruptionFilter(3)).logLine()));
        expect("journal, media", "voix : choix media, flux 3, raison media, niveau 1 sur 25"
                .equals(voice("media", s).logLine()));
        expect("journal, spontané en alarm : le réglage et le flux réel",
                "voix : choix alarm, flux 2, raison choix, niveau 5 sur 7"
                        .equals(VoiceStream.decide("alarm", s, true).logLine()));
        expect("journal, niveaux à deux chiffres", "voix : choix media, flux 3, raison media, niveau 12 sur 25"
                .equals(voice("media", s.withLevel("media", Level.of(12, 25))).logLine()));
        String line = voice("ring", s).logLine();
        expect("journal : chiffres latins même sous une langue à chiffres arabes", line.matches("[ -~]+")
                && LINE.matcher(line).matches());
        String secret = "Dupont 0400 00 00 00";
        expect("journal : une valeur de réglage inconnue n'est jamais recopiée (ring à la place)",
                !voice(secret, s).logLine().contains("Dupont") && !voice(secret, s).logLine().contains("0400")
                        && voice(secret, s).logLine().startsWith("voix : choix ring, "));
        expect("journal, état illisible", "voix : choix ring, flux 3, raison zero, niveau 0 sur 0"
                .equals(voice("ring", null).logLine()));
    }

    // ------------------------------------------------------------------ compte par raison

    private static void tallyCases() {
        VoiceStream.Tally tally = new VoiceStream.Tally();
        expect("compte vide : rien à écrire à l'arrêt", tally.flush() == null);
        expect("premier ajout du jour : rien à écrire", tally.add(20415L, "casque") == null);
        tally.add(20415L, "casque");
        tally.add(20415L, "casque");
        for (int i = 0; i < 12; i++) {
            tally.add(20415L, "vibreur");
        }
        tally.add(20415L, "choix");
        tally.add(20415L, "bonjour clovis");
        tally.add(20415L, null);
        expect("compte : casque 3, vibreur 12, choix 1 ; une raison hors liste n'est pas comptée",
                tally.count("casque") == 3 && tally.count("vibreur") == 12 && tally.count("choix") == 1
                        && tally.count("appel") == 0 && tally.count("bonjour clovis") == 0 && tally.count(null) == 0);
        String day = "voix : replis du jour appel 0, casque 3, choix 1, media 0, npd 0, npd_alarme 0, silencieux 0,"
                + " vibreur 12, zero 0";
        expect("ligne du jour, au caractère près (les neuf raisons, ordre alphabétique)", day.equals(tally.line()));
        String next = tally.add(20416L, "appel");
        expect("changement de jour : la ligne de la veille est rendue une fois", day.equals(next));
        expect("changement de jour : le compte repart de zéro avec le nouvel ajout", tally.count("casque") == 0
                && tally.count("vibreur") == 0 && tally.count("appel") == 1);
        expect("même jour : plus rien à écrire", tally.add(20416L, "appel") == null);
        String stop = tally.flush();
        expect("arrêt du service : la ligne en cours est rendue",
                "voix : replis du jour appel 2, casque 0, choix 0, media 0, npd 0, npd_alarme 0, silencieux 0, vibreur 0, zero 0"
                        .equals(stop));
        expect("après l'arrêt : compte vide, rien à réécrire", tally.flush() == null && tally.count("appel") == 0);
        expect("jour qui recule (horloge changée) : la ligne en cours est rendue, le compte repart",
                tally.add(20416L, "zero") == null && tally.add(20410L, "zero") != null && tally.count("zero") == 1);
        VoiceStream.Tally all = new VoiceStream.Tally();
        for (String reason : VoiceStream.REASONS) {
            all.add(1L, reason);
        }
        expect("chaque raison de la liste fermée est comptée et écrite",
                "voix : replis du jour appel 1, casque 1, choix 1, media 1, npd 1, npd_alarme 1, silencieux 1, vibreur 1, zero 1"
                        .equals(all.line()));
        VoiceStream.Tally byDecision = new VoiceStream.Tally();
        byDecision.add(5L, voice("ring", normal().withRingerMode(1)).reason);
        expect("le compte prend la raison d'une décision", byDecision.count("vibreur") == 1);
        expect("ligne du jour : chiffres latins", byDecision.line().matches("[ -~]+"));
        expect("jour local : minuit de Bruxelles en hiver (UTC+1)", VoiceStream.localDay(0L, 0) == 0L
                && VoiceStream.localDay(86_399_999L, 0) == 0L && VoiceStream.localDay(86_400_000L, 0) == 1L
                && VoiceStream.localDay(82_800_000L, 3_600_000) == 1L && VoiceStream.localDay(82_799_999L, 3_600_000) == 0L);
        expect("jour local : avant 1970 arrondi vers le bas", VoiceStream.localDay(-1L, 0) == -1L);
    }
}
