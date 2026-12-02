package app.clovis.pocket;

import app.clovis.pocket.VoiceStream.Decision;
import app.clovis.pocket.VoiceStream.Level;
import app.clovis.pocket.VoiceStream.State;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Banc Java pur (1.45) des parties pures de {@link VoiceRoute} : clé de flux d'un morceau (2, 4 ou 5 seulement, rien
 * pour le multimédia), JSON du contrat de {@code ClovisNative.getVoiceVolumes()} au caractère près, suivi d'une phrase
 * (une ligne de journal au plus, sondage de la règle 7 bis seulement hors multimédia). Seules les classes imbriquées
 * {@code VoiceRoute.Pure} et {@code VoiceRoute.Phrase} sont chargées : android.jar ne sert qu'à compiler.
 * usage : VoiceRouteCheck
 */
public final class VoiceRouteCheck {
    private static final String CONTRACT = "{\"choice\":\"ring\",\"final\":\"media\",\"reason\":\"vibreur\",\"levels\":{"
            + "\"ring\":{\"now\":5,\"max\":7},\"notification\":{\"now\":2,\"max\":7},"
            + "\"alarm\":{\"now\":1,\"max\":7},\"media\":{\"now\":1,\"max\":25}}}";
    private static final Pattern SHAPE = Pattern.compile("^\\{\"choice\":\"(ring|notification|alarm|media)\","
            + "\"final\":\"(ring|notification|alarm|media)\","
            + "\"reason\":\"(choix|silencieux|vibreur|npd|npd_alarme|appel|casque|zero|media)\",\"levels\":\\{"
            + "\"ring\":\\{\"now\":\\d+,\"max\":\\d+\\},\"notification\":\\{\"now\":\\d+,\"max\":\\d+\\},"
            + "\"alarm\":\\{\"now\":\\d+,\"max\":\\d+\\},\"media\":\\{\"now\":\\d+,\"max\":\\d+\\}\\}\\}$");
    private static int failures;
    private static int total;

    private VoiceRouteCheck() {
    }

    public static void main(String[] args) {
        // Une langue par défaut à chiffres non latins : tout formatage qui en dépendrait casse le banc.
        Locale.setDefault(Locale.forLanguageTag("ar-SA-u-nu-arab"));
        constantCases();
        streamKeyCases();
        volumesCases();
        phraseCases();
        sessionCases();
        System.out.println(failures == 0 ? "VoiceRouteCheck OK (" + total + " cas)"
                : "VoiceRouteCheck : " + failures + " échec(s) sur " + total);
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

    /** L'exemple du contrat : en vibreur, sonnerie 5 sur 7. */
    private static State contractState() {
        return new State(0, 1, 1, VoiceStream.ALARMS_UNKNOWN, false,
                Level.of(5, 7), Level.of(2, 7), Level.of(1, 7), Level.of(1, 25));
    }

    private static void constantCases() {
        expect("sondage de la règle 7 bis : 500 ms", VoiceRoute.POLL_MS == 500L);
        expect("étiquette du journal : ClovisVoice", "ClovisVoice".equals(VoiceRoute.TAG));
    }

    private static void streamKeyCases() {
        State s = normal();
        expect("ring -> clé 2", Integer.valueOf(2).equals(VoiceRoute.Pure.streamKey(VoiceStream.decide("ring", s, false))));
        expect("notification -> clé 5",
                Integer.valueOf(5).equals(VoiceRoute.Pure.streamKey(VoiceStream.decide("notification", s, false))));
        expect("alarm -> clé 4", Integer.valueOf(4).equals(VoiceRoute.Pure.streamKey(VoiceStream.decide("alarm", s, false))));
        expect("media -> aucune clé", VoiceRoute.Pure.streamKey(VoiceStream.decide("media", s, false)) == null);
        expect("ring en vibreur (repli) -> aucune clé",
                VoiceRoute.Pure.streamKey(VoiceStream.decide("ring", s.withRingerMode(1), false)) == null);
        expect("ring pendant un appel -> aucune clé",
                VoiceRoute.Pure.streamKey(VoiceStream.decide("ring", s.withAudioMode(2), false)) == null);
        expect("état illisible -> aucune clé", VoiceRoute.Pure.streamKey(VoiceStream.decide("ring", null, false)) == null);
        expect("décision absente -> aucune clé", VoiceRoute.Pure.streamKey(null) == null);
        expect("copilote spontané en alarm -> clé 2, jamais 4",
                Integer.valueOf(2).equals(VoiceRoute.Pure.streamKey(VoiceStream.decide("alarm", s, true))));
        // Décisions forgées : même si une décision portait un autre numéro, seuls 2, 4 et 5 passent.
        for (int forged : new int[] {-1, 0, 1, 3, 6, 7, 8, 9, 10, 11}) {
            expect("numéro de flux " + forged + " -> aucune clé (le multimédia 3 n'est jamais posé)",
                    VoiceRoute.Pure.streamKey(new Decision("ring", "ring", "choix", forged, 5, 7)) == null);
        }
        expect("décision multimédia qui porterait le numéro 2 -> aucune clé",
                VoiceRoute.Pure.streamKey(new Decision("ring", "media", "vibreur", 2, 1, 25)) == null);
        // Une phrase sur la sonnerie puis un morceau multimédia : rien ne reste du premier.
        Integer first = VoiceRoute.Pure.streamKey(VoiceStream.decide("ring", s, false));
        Integer second = VoiceRoute.Pure.streamKey(VoiceStream.decide("ring", s.withRingerMode(0), false));
        expect("ring puis repli : le second morceau n'a pas de clé", Integer.valueOf(2).equals(first) && second == null);
    }

    private static void volumesCases() {
        expect("exemple du contrat, au caractère près", CONTRACT.equals(VoiceRoute.Pure.volumesJson("ring", contractState())));
        expect("téléphone d’essai : parle sur la sonnerie",
                ("{\"choice\":\"ring\",\"final\":\"ring\",\"reason\":\"choix\",\"levels\":{"
                        + "\"ring\":{\"now\":7,\"max\":7},\"notification\":{\"now\":2,\"max\":7},"
                        + "\"alarm\":{\"now\":1,\"max\":7},\"media\":{\"now\":1,\"max\":25}}}")
                        .equals(VoiceRoute.Pure.volumesJson("ring", normal())));
        expect("réglage media : final media, raison media",
                VoiceRoute.Pure.volumesJson("media", normal()).startsWith(
                        "{\"choice\":\"media\",\"final\":\"media\",\"reason\":\"media\","));
        expect("réglage alarm : la réponse à une demande parle sur les alarmes (pas le cas spontané)",
                VoiceRoute.Pure.volumesJson("alarm", normal()).startsWith(
                        "{\"choice\":\"alarm\",\"final\":\"alarm\",\"reason\":\"choix\","));
        expect("réglage notification : final notification",
                VoiceRoute.Pure.volumesJson("notification", normal()).startsWith(
                        "{\"choice\":\"notification\",\"final\":\"notification\",\"reason\":\"choix\","));
        expect("réglage inconnu : jamais recopié, devient ring",
                VoiceRoute.Pure.volumesJson("voice_call\",\"x\":\"", normal()).startsWith("{\"choice\":\"ring\","));
        expect("réglage absent : ring", VoiceRoute.Pure.volumesJson(null, normal()).startsWith("{\"choice\":\"ring\","));
        expect("état illisible : chaîne vide (la page n'affiche pas la ligne)",
                "".equals(VoiceRoute.Pure.volumesJson("ring", null)));
        expect("casque : final media, raison casque",
                VoiceRoute.Pure.volumesJson("ring", normal().withHeadset(true)).startsWith(
                        "{\"choice\":\"ring\",\"final\":\"media\",\"reason\":\"casque\","));
        expect("appel : final media, raison appel",
                VoiceRoute.Pure.volumesJson("alarm", normal().withAudioMode(1)).startsWith(
                        "{\"choice\":\"alarm\",\"final\":\"media\",\"reason\":\"appel\","));
        // Forme fermée sur un balayage d'états : codes de la liste, nombres entiers en chiffres latins.
        int shaped = 0;
        int swept = 0;
        for (String choice : new String[] {"ring", "notification", "alarm", "media", "autre", null}) {
            for (int mode = 0; mode <= 3; mode++) {
                for (int ringer = 0; ringer <= 2; ringer++) {
                    for (int filter = 0; filter <= 4; filter++) {
                        for (int headset = 0; headset <= 1; headset++) {
                            State st = new State(mode, ringer, filter, VoiceStream.ALARMS_ALLOWED, headset == 1,
                                    Level.of(ringer == 2 ? 5 : 0, 7), new Level(2, 7, filter == 3), Level.of(1, 7),
                                    Level.of(12, 25));
                            swept++;
                            if (SHAPE.matcher(VoiceRoute.Pure.volumesJson(choice, st)).matches()) {
                                shaped++;
                            }
                        }
                    }
                }
            }
        }
        expect("forme fermée sur " + swept + " états (" + shaped + " conformes)", swept == 720 && shaped == swept);
    }

    /**
     * Son M2 (relecture du 23/11) : une session audio ne porte jamais deux flux. AudioFlinger refuse une piste dont la
     * session a déjà une piste d'une autre stratégie de routage : chaque flux a donc sa case de session, le multimédia
     * garde la case 0 (la session de la 1.43).
     */
    private static void sessionCases() {
        State s = normal();
        expect("sessions : quatre cases (multimédia, sonnerie, alarmes, notifications)", VoiceRoute.Pure.SESSION_SLOTS == 4);
        expect("session du multimédia : case 0 (celle de la 1.43)", VoiceRoute.Pure.sessionSlot(null) == 0
                && VoiceRoute.Pure.sessionSlot(VoiceRoute.Pure.streamKey(VoiceStream.decide("media", s, false))) == 0
                && VoiceRoute.Pure.sessionSlot(VoiceRoute.Pure.streamKey(VoiceStream.decide("ring", s.withRingerMode(1),
                        false))) == 0);
        int ring = VoiceRoute.Pure.sessionSlot(2);
        int alarm = VoiceRoute.Pure.sessionSlot(4);
        int note = VoiceRoute.Pure.sessionSlot(5);
        expect("sessions : sonnerie, alarmes et notifications ont chacune leur case, hors de la case 0",
                ring != 0 && alarm != 0 && note != 0 && ring != alarm && ring != note && alarm != note);
        for (int forged : new int[] {-1, 0, 1, 3, 6, 7, 10}) {
            expect("session : numéro de flux " + forged + " sans clé -> case 0", VoiceRoute.Pure.sessionSlot(forged) == 0);
        }
        // Balayage : deux décisions partagent une case si et seulement si elles sortent sur le même flux.
        java.util.Map<Integer, Integer> streamOfSlot = new java.util.HashMap<>();
        int clash = 0;
        int outOfRange = 0;
        int swept = 0;
        for (String choice : new String[] {"ring", "notification", "alarm", "media", "autre", null}) {
            for (int mode = 0; mode <= 2; mode++) {
                for (int ringer = 0; ringer <= 2; ringer++) {
                    for (int filter = 1; filter <= 4; filter++) {
                        for (int flags = 0; flags < 4; flags++) {
                            State st = new State(mode, ringer, filter, VoiceStream.ALARMS_ALLOWED, (flags & 1) == 1,
                                    Level.of(5, 7), Level.of(2, 7), Level.of(1, 7), Level.of(12, 25));
                            Decision d = VoiceStream.decide(choice, st, (flags & 2) == 2);
                            int slot = VoiceRoute.Pure.sessionSlot(VoiceRoute.Pure.streamKey(d));
                            swept++;
                            outOfRange += slot < 0 || slot >= VoiceRoute.Pure.SESSION_SLOTS ? 1 : 0;
                            Integer before = streamOfSlot.putIfAbsent(slot, d.streamType);
                            clash += before != null && before != d.streamType ? 1 : 0;
                        }
                    }
                }
            }
        }
        expect("sessions : sur " + swept + " décisions, jamais deux flux dans la même case", swept == 864 && clash == 0
                && outOfRange == 0 && streamOfSlot.size() == 4);
    }

    private static void phraseCases() {
        State s = normal();
        Decision ring = VoiceStream.decide("ring", s, false);
        Decision media = VoiceStream.decide("ring", s.withRingerMode(1), false);

        VoiceRoute.Phrase one = new VoiceRoute.Phrase();
        expect("phrase neuve : pas de sondage", !one.watching());
        expect("phrase neuve : rien à couper", one.keep(1));
        String line = one.onChunk(ring);
        expect("premier morceau : la ligne du journal", ring.logLine().equals(line)
                && "voix : choix ring, flux 2, raison choix, niveau 7 sur 7".equals(line));
        expect("morceaux suivants : aucune ligne (une par phrase au plus)",
                one.onChunk(ring) == null && one.onChunk(ring) == null);
        expect("phrase sur la sonnerie : sondage armé", one.watching());
        expect("mode normal : la voix continue", one.keep(0));
        for (int mode : new int[] {1, 2, 3, 4, 5, 6, -1}) {
            expect("mode audio " + mode + " : la voix s'arrête", !one.keep(mode));
        }

        VoiceRoute.Phrase quiet = new VoiceRoute.Phrase();
        expect("phrase multimédia : sa ligne", "voix : choix ring, flux 3, raison vibreur, niveau 1 sur 25"
                .equals(quiet.onChunk(media)));
        expect("phrase multimédia : aucun sondage", !quiet.watching());
        for (int mode : new int[] {0, 1, 2, 3, -1}) {
            expect("phrase multimédia, mode " + mode + " : jamais coupée (la 1.43)", quiet.keep(mode));
        }

        VoiceRoute.Phrase mixed = new VoiceRoute.Phrase();
        mixed.onChunk(ring);
        expect("sonnerie puis multimédia : pas de seconde ligne", mixed.onChunk(media) == null);
        expect("sonnerie puis multimédia : le morceau en sonnerie reste surveillé", mixed.watching() && !mixed.keep(2));

        VoiceRoute.Phrase late = new VoiceRoute.Phrase();
        expect("multimédia puis sonnerie : la ligne est celle du premier morceau",
                media.logLine().equals(late.onChunk(media)) && late.onChunk(ring) == null);
        expect("multimédia puis sonnerie : sondage armé", late.watching() && late.keep(0) && !late.keep(1));

        VoiceRoute.Phrase alarm = new VoiceRoute.Phrase();
        alarm.onChunk(VoiceStream.decide("alarm", s, false));
        expect("phrase sur les alarmes : coupée par un appel", alarm.watching() && !alarm.keep(2));
        VoiceRoute.Phrase note = new VoiceRoute.Phrase();
        note.onChunk(VoiceStream.decide("notification", s, false));
        expect("phrase sur les notifications : coupée par une sonnerie entrante", note.watching() && !note.keep(1));

        VoiceRoute.Phrase empty = new VoiceRoute.Phrase();
        expect("morceau sans décision : ni ligne ni sondage", empty.onChunk(null) == null && !empty.watching());
    }
}
