package app.jarvis.pocket;

import app.jarvis.pocket.ListenFakes.Rig;
import app.jarvis.pocket.ListenState.CloseReason;
import app.jarvis.pocket.ListenState.Origin;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * Banc PC de {@link ListenTrace} (1.46) : format exact des onze étapes, lignes acceptées par {@link TraceFile}, fichier à
 * part ({@code trace/ecoute.log}, jamais {@code demandes.log}), vocabulaire fermé, et la garde de vie privée : aucun
 * mot d'un texte transcrit ne peut entrer dans une ligne (aucune étape ne prend de chaîne ; deux textes différents de
 * même longueur donnent les mêmes lignes à l'octet près). Compilé SANS android.jar, avec ListenFakes.
 */
public final class ListenTraceCheck {
    private static final long WALL = 1795428000000L;                  // 2026-11-23T11:00:00.000+01:00
    private static final String HEAD = "2026-11-23T11:00:00.000+01:00 #toy940-";
    private static int failures;
    private static int cases;

    /** Horloge et puits des cas unitaires. */
    static final class Probe implements ListenTrace.Clock, ListenTrace.Sink {
        long now = WALL;
        final List<String> lines = new ArrayList<>();

        public long wallMs() { return now; }
        public int offsetMinutes(long wallMs) { return 60; }
        public void line(String line) { lines.add(line); }

        String last() {
            return lines.isEmpty() ? "" : lines.get(lines.size() - 1);
        }
    }

    public static void main(String[] args) throws Exception {
        format();
        sessions();
        codes();
        closedSurface();
        off();
        loopLines();
        callTail();
        sameLinesForDifferentWords();
        workerOpening();
        fileApart();
        System.out.println(failures == 0 ? "ListenTraceCheck OK (" + cases + " cas)"
                : "ListenTraceCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-86s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static boolean line(Probe p, String want) {
        boolean ok = want.equals(p.last()) && TraceFile.timeOf(p.last()) >= 0 && ListenTrace.wellFormed(p.last());
        if (!ok) {
            System.out.println("    voulu : " + want);
            System.out.println("    lu    : " + p.last());
        }
        return ok;
    }

    /** Une ligne exacte par étape : {@code heure #processus-séance +Nms ETAPE étiquette clé=valeur …}. */
    private static void format() {
        Probe p = new Probe();
        ListenTrace t = new ListenTrace(p, p);
        t.seance();
        p.now = WALL + 120;
        String at = "2026-11-23T11:00:00.120+01:00 #toy940-1 +120ms ";
        t.ouverture(true, CallRoute.Output.EARPIECE, ListenTrace.Mic.HAUT);
        expect("OUVERTURE : appel, sortie, micro", line(p, at + "OUVERTURE appel sortie=earpiece micro=haut"));
        t.ouverture(false, CallRoute.Output.SPEAKER, ListenTrace.Mic.DEFAUT);
        expect("OUVERTURE : pièce", line(p, at + "OUVERTURE piece sortie=speaker micro=defaut"));
        t.route(CallRoute.Output.SPEAKER, CallRoute.Hearing.BOTH);
        expect("ROUTE : sortie et ce qui est entendu", line(p, at + "ROUTE speaker entendu=both"));
        t.tranche(ListenTrace.Cut.PAUSE, ListenTrace.Source.APPEL_MIXTE, 7760, 6560, 2000L, ListenTrace.Fate.GARDEE, 0);
        expect("TRANCHE gardée : raison, source, numéro, durée, parole, niveau max",
                line(p, at + "TRANCHE pause source=appel_mixte n=0 duree=7760 parole=6560 niveau=2000 sort=gardee"));
        t.tranche(ListenTrace.Cut.ARRET, ListenTrace.Source.APPEL_VOUS, 1680, 160, 420L, ListenTrace.Fate.JETEE, -1);
        expect("TRANCHE jetée : sans numéro (-1)",
                line(p, at + "TRANCHE arret source=appel_vous n=-1 duree=1680 parole=160 niveau=420 sort=jetee"));
        t.texte(ListenTrace.Text.OK, ListenTrace.Source.APPEL_MIXTE, 0, 560L, 71);
        expect("TEXTE : numéro, ms de calcul, caractères", line(p, at + "TEXTE ok source=appel_mixte n=0 ms=560 car=71"));
        t.texte(ListenTrace.Text.VIDE, ListenTrace.Source.PIECE, 3, 410L, 0);
        expect("TEXTE vide : 0 caractère écrit", line(p, at + "TEXTE vide source=piece n=3 ms=410 car=0"));
        t.texte(ListenTrace.Text.ECHEC, ListenTrace.Source.PIECE, 4, 12L, 0);
        expect("TEXTE en échec", line(p, at + "TEXTE echec source=piece n=4 ms=12 car=0"));
        t.envoi(ListenTrace.Source.APPEL_MIXTE, 0, 200);
        expect("ENVOI : source, numéro, code HTTP", line(p, at + "ENVOI appel_mixte n=0 http=200"));
        t.muet(true);
        expect("MUET oui", line(p, at + "MUET oui"));
        t.muet(false);
        expect("MUET non", line(p, at + "MUET non"));
        t.arret(ListenTrace.Stop.MODE_AUDIO, 560L, 202);
        expect("ARRET : cause, attente, code HTTP du stop", line(p, at + "ARRET mode_audio attente=560 http=202"));
        t.resultat(0, ListenTrace.Message.TROP_COURT);
        expect("RESULTAT : code du message, propositions", line(p, at + "RESULTAT trop_court propositions=0"));
        t.affiche(ListenTrace.Channel.MUET);
        expect("AFFICHE : canal", line(p, at + "AFFICHE muet"));
        t.decision(0, ListenTrace.Choice.ACCEPTE, ListenTrace.Action.MINUTEUR, 540);
        expect("DECISION : choix, rang, type, secondes", line(p, at + "DECISION accepte rang=0 type=minuteur secondes=540"));
        t.lance(ListenTrace.Action.MINUTEUR, ListenTrace.Launch.PARTI);
        expect("LANCE : parti", line(p, at + "LANCE parti type=minuteur"));
        t.lance(ListenTrace.Action.MINUTEUR, ListenTrace.Launch.REFUSE);
        expect("LANCE : refusé", line(p, at + "LANCE refuse type=minuteur"));
        t.lance(ListenTrace.Action.MINUTEUR, ListenTrace.Launch.TROP_TARD);
        expect("LANCE : trop tard (délai passé avant le lancement)", line(p, at + "LANCE trop_tard type=minuteur"));
        t.appel(CallPrompt.St.AUTO_WAIT, CallPrompt.Act.REFRESH, 1, 1, true, true, true, true, true, false,
                CallPrompt.Start.NONE);
        expect("APPEL (1.47) : état, acte et ce que la machine voyait, en codes et en nombres", line(p, at
                + "APPEL auto_wait acte=refresh mode=1 avis=1 coche=1 sonne=1 acces=1 verrou=1 auto=1 fenetre=0 depart=none"));
        t.refus(ListenTrace.Refus.of("mode-audio"), 2);
        expect("REFUS (1.47) : cause de ListenState et mode audio", line(p, at + "REFUS mode_audio mode=2"));
        boolean known = true;
        for (String cause : new String[] {"desactive", "paquet", "appel-notification", "appel-en-cours", "deja",
                "voix-coupee", "sans-proposition", "parakeet", "serveur", "occupe", "mode-audio", "accessibilite",
                "notification", "session", "sans-objet"}) {
            known &= ListenTrace.Refus.of(cause) != ListenTrace.Refus.AUTRE;
        }
        expect("REFUS : chaque cause de ListenState a son code ; une cause inconnue ou absente donne « autre »",
                known && ListenTrace.Refus.of("zorblax") == ListenTrace.Refus.AUTRE
                        && ListenTrace.Refus.of(null) == ListenTrace.Refus.AUTRE);
        Set<String> steps = new java.util.TreeSet<>();
        for (String l : p.lines) {
            steps.add(l.split(" ")[3]);
        }
        expect("les treize étapes (onze du plan, APPEL et REFUS en 1.47), en majuscules sans accent",
                steps.equals(new java.util.TreeSet<>(Arrays.asList("OUVERTURE", "ROUTE", "TRANCHE", "TEXTE", "ENVOI",
                        "MUET", "ARRET", "RESULTAT", "AFFICHE", "DECISION", "LANCE", "APPEL", "REFUS"))));
        boolean accepted = true;
        for (String l : p.lines) {
            accepted &= TraceFile.timeOf(l) >= 0 && ListenTrace.wellFormed(l);
        }
        expect("toutes les lignes passent le format de TraceFile et le vocabulaire fermé", accepted && p.lines.size() == 20);
        expect("une ligne au format de TraceFile mais hors vocabulaire est refusée par wellFormed",
                !ListenTrace.wellFormed(HEAD + "1 +0ms TEXTE ok source=bonjour n=0 ms=1 car=1")
                        && !ListenTrace.wellFormed(HEAD + "1 +0ms TEXTE bonjour")
                        && !ListenTrace.wellFormed(HEAD + "1 +0ms BONJOUR ok")
                        && !ListenTrace.wellFormed(HEAD + "1 +0ms TEXTE ok mot=1")
                        && !ListenTrace.wellFormed(HEAD + "1 +0ms TEXTE ok car=12 et un mot")
                        && !ListenTrace.wellFormed(null) && !ListenTrace.wellFormed(""));
    }

    private static void sessions() {
        Probe p = new Probe();
        ListenTrace t = new ListenTrace(p, p);
        t.affiche(ListenTrace.Channel.AUCUN);
        expect("avant toute séance : identifiant « processus-0 », +0 ms", line(p, HEAD + "0 +0ms AFFICHE aucun"));
        t.seance();
        t.muet(true);
        expect("première séance : numéro 1", p.last().contains(" #toy940-1 +0ms "));
        p.now = WALL + 30_000;
        t.seance();
        p.now = WALL + 30_250;
        t.muet(true);
        expect("séance suivante : numéro 2, délai compté depuis SON ouverture",
                p.last().equals("2026-11-23T11:00:30.250+01:00 #toy940-2 +250ms MUET oui"));
        p.now = WALL + 29_000;
        t.muet(false);
        expect("horloge reculée : délai borné à 0, jamais négatif", p.last().contains(" +0ms MUET non"));
        int before = p.lines.size();
        t.resultat(1, ListenTrace.Message.AUCUN);
        t.resultat(1, ListenTrace.Message.AUCUN);
        expect("RESULTAT : une seule ligne par séance (le second appel est ignoré)", p.lines.size() == before + 1);
        t.seance();
        t.resultat(0, ListenTrace.Message.RIEN);
        expect("RESULTAT : de nouveau permis à la séance suivante", p.lines.size() == before + 2
                && p.last().endsWith("#toy940-3 +0ms RESULTAT rien propositions=0"));
        t.decision(2, ListenTrace.Choice.REFUSE, ListenTrace.Action.AUCUNE, 0);
        t.lance(ListenTrace.Action.ALARME, ListenTrace.Launch.SANS_APPLI);
        expect("DECISION et LANCE portent l'identifiant de la dernière séance", p.lines.get(p.lines.size() - 2)
                .contains("#toy940-3 ") && p.last().endsWith("LANCE sans_appli type=alarme"));
    }

    /** Les traductions vers un code fermé : une chaîne inconnue (un mot entendu, par exemple) ne sort jamais telle quelle. */
    private static void codes() {
        String secret = ListenFakes.SECRET;
        expect("raison de coupe : pause, max, route, flush -> arret ; inconnue -> autre",
                ListenTrace.Cut.of("pause") == ListenTrace.Cut.PAUSE && ListenTrace.Cut.of("max") == ListenTrace.Cut.MAX
                        && ListenTrace.Cut.of("route") == ListenTrace.Cut.ROUTE
                        && ListenTrace.Cut.of("flush") == ListenTrace.Cut.ARRET
                        && ListenTrace.Cut.of(secret) == ListenTrace.Cut.AUTRE && ListenTrace.Cut.of(null) == ListenTrace.Cut.AUTRE);
        expect("source : les trois étiquettes ; inconnue -> piece (comme le numéro de tranche)",
                ListenTrace.Source.of(CallRoute.LABEL_ROOM) == ListenTrace.Source.PIECE
                        && ListenTrace.Source.of(CallRoute.LABEL_MIXED) == ListenTrace.Source.APPEL_MIXTE
                        && ListenTrace.Source.of(CallRoute.LABEL_SELF) == ListenTrace.Source.APPEL_VOUS
                        && ListenTrace.Source.of(secret) == ListenTrace.Source.PIECE);
        Set<ListenTrace.Stop> seen = EnumSet.noneOf(ListenTrace.Stop.class);
        for (CloseReason r : CloseReason.values()) {
            seen.add(ListenTrace.Stop.of(r));
        }
        expect("cause d'arrêt : chaque cause de la boucle a son code, aucune ne tombe dans « autre »",
                seen.size() == CloseReason.values().length && !seen.contains(ListenTrace.Stop.AUTRE)
                        && ListenTrace.Stop.of(CloseReason.AUDIO_MODE) == ListenTrace.Stop.MODE_AUDIO
                        && ListenTrace.Stop.of(CloseReason.USER) == ListenTrace.Stop.UTILISATEUR
                        && ListenTrace.Stop.of(null) == ListenTrace.Stop.AUTRE);
        expect("micro : celui du haut seulement en appel, sortie = écouteur",
                ListenTrace.Mic.of(true, CallRoute.Output.EARPIECE) == ListenTrace.Mic.HAUT
                        && ListenTrace.Mic.of(true, CallRoute.Output.SPEAKER) == ListenTrace.Mic.DEFAUT
                        && ListenTrace.Mic.of(false, CallRoute.Output.EARPIECE) == ListenTrace.Mic.DEFAUT
                        && ListenTrace.Mic.of(true, CallRoute.Output.BLUETOOTH) == ListenTrace.Mic.DEFAUT);
        expect("message du serveur (1.45) : trop court, échec, aucune clé",
                ListenTrace.Message.of("Conversation trop courte : rien à proposer.") == ListenTrace.Message.TROP_COURT
                        && ListenTrace.Message.of("L'analyse a échoué : rien n'a été gardé.") == ListenTrace.Message.ECHEC
                        && ListenTrace.Message.of("Aucune clé pour DeepSeek : ajoutez-la dans Réglages → Modèle.")
                        == ListenTrace.Message.SANS_CLE);
        expect("message du serveur (plan 1.46) : les quatre phrases des cas vides",
                ListenTrace.Message.of("Appel trop court") == ListenTrace.Message.TROP_COURT
                        && ListenTrace.Message.of("Rien à proposer") == ListenTrace.Message.RIEN
                        && ListenTrace.Message.of("Analyse en échec") == ListenTrace.Message.ECHEC
                        && ListenTrace.Message.of("Aucune clé") == ListenTrace.Message.SANS_CLE);
        expect("message du serveur (phrases du lot S lues le 23/11) : les mêmes codes, « trop court » avant « rien »",
                ListenTrace.Message.of("Appel trop court : rien à proposer.") == ListenTrace.Message.TROP_COURT
                        && ListenTrace.Message.of("Rien à proposer.") == ListenTrace.Message.RIEN
                        && ListenTrace.Message.of("Analyse en échec : rien n'a été gardé.") == ListenTrace.Message.ECHEC
                        && ListenTrace.Message.of("Aucune clé pour DeepSeek : ajoutez-la dans Réglages → Modèle, ou "
                        + "choisissez un autre modèle pour l'écoute.") == ListenTrace.Message.SANS_CLE);
        expect("message vide ou absent -> aucun ; phrase inconnue (ou mot entendu) -> autre",
                ListenTrace.Message.of("") == ListenTrace.Message.AUCUN && ListenTrace.Message.of(null) == ListenTrace.Message.AUCUN
                        && ListenTrace.Message.of("  ") == ListenTrace.Message.AUCUN
                        && ListenTrace.Message.of(secret) == ListenTrace.Message.AUTRE
                        && ListenTrace.Message.of("rien de neuf") == ListenTrace.Message.AUTRE);
    }

    /**
     * Garde de structure : aucune étape ne peut recevoir un texte. Toute méthode d'instance visible de ListenTrace ne
     * prend que des nombres, des booléens et des constantes d'enum ; toute méthode statique qui lit une chaîne rend une
     * constante d'enum (ou un booléen), jamais la chaîne.
     */
    private static void closedSurface() {
        List<String> bad = new ArrayList<>();
        int steps = 0;
        List<Class<?>> all = new ArrayList<>();
        all.add(ListenTrace.class);
        all.addAll(Arrays.asList(ListenTrace.class.getDeclaredClasses()));
        for (Class<?> c : all) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.isSynthetic() || Modifier.isPrivate(m.getModifiers())) {
                    continue;
                }
                boolean statik = Modifier.isStatic(m.getModifiers());
                boolean plumbing = statik && c == ListenTrace.class
                        && Arrays.asList("init", "dump", "shared", "wellFormed").contains(m.getName());
                for (Class<?> p : m.getParameterTypes()) {
                    boolean closed = p.isPrimitive() || p.isEnum();
                    if (!statik && c == ListenTrace.class && !closed) {
                        bad.add(m.getName() + " prend " + p.getSimpleName());
                    }
                    if (statik && !closed && !plumbing && !(m.getReturnType().isEnum() || m.getReturnType().isArray())) {
                        bad.add(c.getSimpleName() + "." + m.getName() + " lit " + p.getSimpleName() + " sans rendre un code");
                    }
                }
                steps += !statik && c == ListenTrace.class ? 1 : 0;
            }
        }
        if (!bad.isEmpty()) {
            System.out.println("    " + bad);
        }
        expect("aucune étape ne prend de chaîne, d'objet ni de tableau : des nombres, des booléens, des codes fermés",
                bad.isEmpty());
        expect("les quatorze méthodes d'instance attendues (seance + treize étapes), pas une de plus", steps == 14);
        boolean voidOnly = true;
        for (Method m : ListenTrace.class.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers()) && !Modifier.isPrivate(m.getModifiers()) && !m.isSynthetic()) {
                voidOnly &= m.getReturnType() == void.class;
            }
        }
        expect("les étapes ne rendent rien (aucune ligne ne ressort vers l'appelant)", voidOnly);
        for (Class<?> c : ListenTrace.class.getDeclaredClasses()) {
            if (c.isEnum()) {
                for (Object k : c.getEnumConstants()) {
                    if (!((Enum<?>) k).name().matches("[A-Z][A-Z_]*")) {
                        bad.add(c.getSimpleName() + "." + k);
                    }
                }
            }
        }
        expect("chaque code est un nom de constante en majuscules (écrit en minuscules, sans espace ni accent)",
                bad.isEmpty());
    }

    private static void off() {
        ListenTrace t = ListenTrace.OFF;
        t.seance();
        t.ouverture(true, CallRoute.Output.SPEAKER, ListenTrace.Mic.DEFAUT);
        t.texte(ListenTrace.Text.OK, ListenTrace.Source.PIECE, 0, 1L, 1);
        t.arret(ListenTrace.Stop.ABANDON, 0L, -1);
        expect("trace éteinte (par défaut, avant init) : aucune erreur, rien n'est écrit", true);
        Probe p = new Probe();
        ListenTrace broken = new ListenTrace(p, line -> {
            throw new IllegalStateException("disque");
        });
        int before = ListenTrace.writeFailures();
        boolean threw = false;
        try {
            broken.seance();
            broken.muet(true);
        } catch (RuntimeException e) {
            threw = true;
        }
        expect("puits en erreur : l'erreur ne remonte pas dans la boucle d'écoute, elle est comptée",
                !threw && ListenTrace.writeFailures() == before + 1);
    }

    /** Une séance de pièce de bout en bout : l'ordre des étapes et leurs nombres. */
    private static void loopLines() {
        Rig r = new Rig();
        r.tx.fixed = "douze mots pour faire un texte";          // 30 caractères
        r.startRoom();
        r.sentence(25);
        List<String> b = r.trace.bodies();
        expect("pièce : TRANCHE gardée, TEXTE, ENVOI, dans cet ordre", b.equals(Arrays.asList(
                "TRANCHE pause source=piece n=0 duree=25680 parole=24960 niveau=2000 sort=gardee",
                "TEXTE ok source=piece n=0 ms=0 car=30", "ENVOI piece n=0 http=200")));
        expect("la boucle seule n'écrit pas OUVERTURE (elle vient du fil qui ouvre le micro)",
                r.trace.of("OUVERTURE").isEmpty());
        r.feed(2000, 6);
        r.quiet(25);
        expect("pièce : tranche jetée (480 ms de parole), avec sa parole et son niveau max",
                r.trace.of("TRANCHE").get(1).equals(
                        "TRANCHE pause source=piece n=-1 duree=20000 parole=480 niveau=2000 sort=jetee"));
        r.tx.fixed = "   ";
        r.sentence(25);
        expect("texte blanc : TEXTE vide à 0 caractère, aucun ENVOI", r.trace.of("TEXTE").get(1).equals(
                "TEXTE vide source=piece n=1 ms=0 car=0") && r.trace.of("ENVOI").size() == 1);
        r.tx.fixed = null;
        r.tx.fail = true;
        r.sentence(25);
        expect("transcription en échec : TEXTE echec", r.trace.of("TEXTE").get(2).equals(
                "TEXTE echec source=piece n=2 ms=0 car=0"));
        r.tx.fail = false;
        r.tx.manual = true;
        r.speak(5);
        r.loop.userStop();
        r.tick(400);
        r.tick(200);
        expect("arrêt : TRANCHE arret gardée, et pas encore de ligne ARRET tant que le texte est en calcul",
                r.trace.of("TRANCHE").get(4).equals(
                        "TRANCHE arret source=piece n=3 duree=5200 parole=4960 niveau=2000 sort=gardee")
                        && r.trace.of("ARRET").isEmpty());
        r.tx.release();
        r.settle(30);
        List<String> end = r.trace.bodies();
        int n = end.size();
        expect("arrêt : TEXTE (800 ms de calcul), ENVOI, ARRET (800 ms d'attente, stop 202), RESULTAT",
                end.subList(n - 4, n).equals(Arrays.asList("TEXTE ok source=piece n=3 ms=800 car=20",
                        "ENVOI piece n=3 http=200", "ARRET utilisateur attente=800 http=202",
                        "RESULTAT aucun propositions=0")));
        String first = r.trace.lines.get(0);
        expect("identifiant de séance et délai depuis l'ouverture sur chaque ligne", first.startsWith(
                "2026-11-23T11:17:05.680+01:00 #toy9vs-1 +25680ms TRANCHE "));
        r.startRoom();
        r.speak(2);
        r.loop.abort();
        expect("séance suivante : numéro 2 ; « tout effacer » : ARRET abandon, sans stop (http -1)",
                r.trace.lines.get(r.trace.lines.size() - 1).contains(" #toy9vs-2 ")
                        && r.trace.of("ARRET").get(1).equals("ARRET abandon attente=0 http=-1"));
        Rig full = new Rig();
        full.tx.manual = true;
        full.startRoom();
        full.sentence(25);
        full.sentence(25);
        full.sentence(25);
        expect("file de calcul pleine : la tranche est tracée file_pleine, avec son numéro",
                full.trace.of("TRANCHE").size() == 3 && full.trace.of("TRANCHE").get(2).endsWith("sort=file_pleine")
                        && full.trace.of("TRANCHE").get(2).contains(" n=2 "));
        Rig msg = new Rig();
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>(ListenFakes.done("", "").body);
        body.put("message", "Conversation trop courte : rien à proposer.");
        msg.server.resultDefault = new ListenPorts.Reply(200, body);
        msg.startRoom();
        msg.speak(3);
        msg.loop.userStop();
        msg.settle(30);
        expect("RESULTAT : le message du serveur devient un code, jamais sa phrase",
                msg.trace.of("RESULTAT").equals(Arrays.asList("RESULTAT trop_court propositions=0")));
    }

    /** Appel : sortie qui change, queue courte gardée à l'arrêt, fin par le mode audio. */
    private static void callTail() {
        Rig r = new Rig();
        r.startCall();
        r.sentence(8);
        r.env.out = CallRoute.Output.EARPIECE;
        r.feed(2000, 4);
        r.feed(10, 6);
        expect("appel : le changement de sortie écrit ROUTE, puis la tranche d'avant (route, 320 ms : gardée)",
                r.trace.of("ROUTE").equals(Arrays.asList("ROUTE earpiece entendu=self_likely"))
                        && r.trace.of("TRANCHE").get(1).startsWith("TRANCHE route source=appel_mixte n=1 ")
                        && r.trace.of("TRANCHE").get(1).endsWith(" sort=gardee")
                        && r.trace.bodies().indexOf("ROUTE earpiece entendu=self_likely")
                        < r.trace.bodies().indexOf(r.trace.of("TRANCHE").get(1)));
        r.feed(2000, 3);
        r.env.mode = 0;
        r.feed(10, 10);
        r.settle(30);
        List<String> b = r.trace.bodies();
        int stop = b.indexOf("ARRET mode_audio attente=0 http=202");
        String tail = r.trace.of("TRANCHE").get(2);
        expect("fin d'appel : TRANCHE arret gardée dès 240 ms de parole, sous l'étiquette de la sortie du moment",
                tail.startsWith("TRANCHE arret source=appel_vous n=0 ") && tail.contains(" parole=240 ")
                        && tail.endsWith(" sort=gardee"));
        expect("fin d'appel : TEXTE et ENVOI de la queue avant ARRET (texte puis stop)", stop > 0
                && b.indexOf("ENVOI appel_vous n=0 http=200") > 0 && b.indexOf("ENVOI appel_vous n=0 http=200") < stop
                && b.get(b.size() - 1).startsWith("RESULTAT "));
        expect("une seule ligne ARRET par séance", r.trace.of("ARRET").size() == 1);
        Rig same = new Rig();
        same.startCall();
        same.speak(3);
        same.env.out = CallRoute.Output.SPEAKER;
        same.speak(3);
        expect("sortie inchangée : aucune ligne ROUTE", same.trace.of("ROUTE").isEmpty());
        Rig room = new Rig();
        room.startRoom();
        room.speak(3);
        room.env.out = CallRoute.Output.BLUETOOTH;
        room.speak(3);
        expect("pièce : la sortie ne compte pas, aucune ligne ROUTE", room.trace.of("ROUTE").isEmpty());
    }

    /**
     * La preuve de vie privée : la même séance d'appel jouée avec deux textes différents de même longueur rend les
     * mêmes lignes, à l'octet près. La trace ne dépend donc d'aucun mot ; seule la longueur y entre (clé car).
     */
    private static void sameLinesForDifferentWords() {
        String a = "rappelle moi dans dix minutes pour la commande zorglub";
        String b = "xxxxxxxx xxx xxxx xxx xxxxxxx xxxx xx xxxxxxxx yyyyyyy";
        List<String> la = scenario(a);
        List<String> lb = scenario(b);
        expect("deux textes de même longueur : les deux traces sont identiques à l'octet près (" + la.size()
                + " lignes)", a.length() == b.length() && !a.equals(b) && la.equals(lb) && la.size() >= 12);
        List<String> lc = scenario(a + " bis");
        int differing = 0;
        boolean onlyCar = la.size() == lc.size();
        for (int i = 0; onlyCar && i < la.size(); i++) {
            if (!la.get(i).equals(lc.get(i))) {
                differing++;
                onlyCar = la.get(i).replaceAll(" car=\\d+", "").equals(lc.get(i).replaceAll(" car=\\d+", ""));
            }
        }
        expect("un texte plus long : seules les valeurs « car » changent (" + differing + " lignes)", onlyCar
                && differing >= 2);
        boolean clean = true;
        for (String l : la) {
            clean &= ListenTrace.wellFormed(l) && TraceFile.timeOf(l) >= 0;
            for (String word : (a + " " + ListenFakes.SECRET).split("[ -]")) {
                clean &= word.length() < 3 || !l.contains(word);
            }
        }
        expect("aucun mot du texte transcrit dans aucune ligne ; toutes au vocabulaire fermé", clean);
        boolean numbersOnly = true;
        for (String l : la) {
            String[] parts = l.split(" ");
            for (int i = 5; i < parts.length; i++) {
                numbersOnly &= parts[i].matches("[a-z]+=(-?\\d+|[a-z_]+)");
            }
        }
        expect("après l'étiquette : seulement des « clé=nombre » ou « clé=code »", numbersOnly);
    }

    /** Appel : deux tranches, changement de sortie, texte vide, échec, phrase d'arrêt hors jeu, fin par le mode audio. */
    private static List<String> scenario(String text) {
        Rig r = new Rig();
        r.tx.fixed = text;
        r.startCall();
        r.sentence(8);
        r.sentence(9);
        r.env.out = CallRoute.Output.EARPIECE;
        r.speak(7);
        r.feed(10, 12);
        r.feed(2000, 5);
        r.env.mode = 0;
        r.feed(10, 10);
        r.settle(30);
        return new ArrayList<>(r.trace.lines);
    }

    /** OUVERTURE est écrite par le fil qui ouvre le micro, avec la sortie lue à CE moment (elle choisit le micro). */
    private static void workerOpening() throws Exception {
        final List<String> order = new ArrayList<>();
        final boolean[] micOk = {true};
        ListenWorker.Mic mic = new ListenWorker.Mic() {
            public boolean open(boolean inCall, CallRoute.Output output, ListenBlockQueue sink) {
                order.add("open " + inCall + " " + output);
                return micOk[0];
            }

            public void close() { }
        };
        ListenWorker.Hooks hooks = new ListenWorker.Hooks() {
            public void listeningChanged(boolean listening) { }
            public void micOpenFailed() { }
            public void log(String line) { }
            public void idle() { }
        };
        Executor manual = job -> { };
        Rig r = new Rig();
        r.env.mode = 3;
        r.env.out = CallRoute.Output.EARPIECE;
        ListenWorker w = new ListenWorker(r.loop, new ListenBlockQueue(ListenWorker.BLOCK_CAPACITY), mic, r.env, hooks,
                manual, 1L);
        w.post(l -> ListenCallStart.run(l, false, Origin.CALL_AUTO));
        w.cycle();
        expect("appel ouvert à l'écouteur : OUVERTURE appel, sortie earpiece, micro du haut",
                r.trace.of("OUVERTURE").equals(Arrays.asList("OUVERTURE appel sortie=earpiece micro=haut"))
                        && order.equals(Arrays.asList("open true EARPIECE")));
        expect("OUVERTURE porte l'identifiant de la séance, ouverte juste avant", r.trace.lines.get(0)
                .contains(" #toy9vs-1 +0ms OUVERTURE "));
        Rig room = new Rig();
        ListenWorker wr = new ListenWorker(room.loop, new ListenBlockQueue(ListenWorker.BLOCK_CAPACITY), mic, room.env,
                hooks, manual, 1L);
        wr.post(l -> l.request(Origin.VOICE, false, true));
        wr.cycle();
        expect("pièce : OUVERTURE piece, micro par défaut", room.trace.of("OUVERTURE").equals(
                Arrays.asList("OUVERTURE piece sortie=speaker micro=defaut")));
        Rig fail = new Rig();
        micOk[0] = false;
        ListenWorker wf = new ListenWorker(fail.loop, new ListenBlockQueue(ListenWorker.BLOCK_CAPACITY), mic, fail.env,
                hooks, manual, 1L);
        wf.post(l -> l.request(Origin.VOICE, false, true));
        wf.cycle();
        expect("micro non ouvert : OUVERTURE micro=echec, puis ARRET abandon", fail.trace.bodies().equals(
                Arrays.asList("OUVERTURE piece sortie=speaker micro=echec", "ARRET abandon attente=0 http=-1")));
    }

    /** Le vrai fichier : {@code <dossier>/trace/ecoute.log}, écrit par TraceFile, relu par dump ; jamais demandes.log. */
    private static void fileApart() throws Exception {
        File dir = Files.createTempDirectory("ecoutecheck").toFile();
        try {
            expect("avant init : la trace partagée est éteinte", ListenTrace.shared() == ListenTrace.OFF);
            ListenTrace.init(dir);
            ListenTrace shared = ListenTrace.shared();
            ListenTrace.init(dir);
            expect("init : une trace partagée, la même au second appel", shared != ListenTrace.OFF
                    && ListenTrace.shared() == shared);
            shared.seance();
            shared.ouverture(true, CallRoute.Output.SPEAKER, ListenTrace.Mic.DEFAUT);
            shared.tranche(ListenTrace.Cut.ARRET, ListenTrace.Source.APPEL_MIXTE, 11120, 800, 2000L,
                    ListenTrace.Fate.GARDEE, 2);
            shared.texte(ListenTrace.Text.OK, ListenTrace.Source.APPEL_MIXTE, 2, 560L, 10);
            File log = new File(dir, "trace/ecoute.log");
            List<String> read = new ArrayList<>();
            for (int i = 0; i < 100 && read.size() < 3; i++) {      // l'écriture passe par un fil à part
                Thread.sleep(20);
                read = new TraceFile(log, System::currentTimeMillis).read();
            }
            expect("le fichier est trace/ecoute.log, 3 lignes relues par TraceFile", ListenTrace.FILE.equals(
                    "trace/ecoute.log") && log.isFile() && read.size() == 3 && read.get(2).endsWith(
                    "TEXTE ok source=appel_mixte n=2 ms=560 car=10"));
            expect("rien n'est écrit dans demandes.log", !new File(dir, "trace/demandes.log").exists());
            boolean apart = false;
            for (Thread th : Thread.getAllStackTraces().keySet()) {
                apart |= "jarvis-trace-ecoute".equals(th.getName()) && th.isDaemon() && th != Thread.currentThread();
            }
            expect("l'écriture sur disque passe par le fil à part « jarvis-trace-ecoute » (démon), jamais par l'appelant",
                    apart);
            StringWriter text = new StringWriter();
            ListenTrace.dump(dir, new PrintWriter(text, true), new String[] {"ecoute"});
            String[] out = text.toString().split("\\r?\\n");
            expect("dump : une ligne de comptage puis les lignes", out.length == 4 && out[0].startsWith("ecoute : 3 lignes")
                    && out[3].endsWith("car=10"));
            Files.write(log.toPath(), ("2026-11-23T11:00:00.000+01:00 #toy940-1 +0ms TEXTE ok mot=bonjour\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.APPEND);
            StringWriter two = new StringWriter();
            ListenTrace.dump(dir, new PrintWriter(two, true), new String[] {"ecoute", "2"});
            String[] last = two.toString().split("\\r?\\n");
            expect("dump : N dernières lignes ; une ligne hors vocabulaire du fichier n'est jamais montrée",
                    last.length == 3 && !two.toString().contains("bonjour") && last[2].endsWith("car=10"));
            StringWriter none = new StringWriter();
            ListenTrace.dump(new File(dir, "absent"), new PrintWriter(none, true), null);
            expect("dump : fichier absent, 0 ligne, pas d'erreur", none.toString().startsWith("ecoute : 0 lignes"));
        } finally {
            File trace = new File(dir, "trace");
            File[] all = trace.listFiles();
            if (all != null) {
                for (File f : all) {
                    f.delete();
                }
            }
            trace.delete();
            dir.delete();
        }
    }
}
