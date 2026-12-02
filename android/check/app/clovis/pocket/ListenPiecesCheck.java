package app.clovis.pocket;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Banc PC de {@link ListenBlockQueue}, {@link ListenSettings} et {@link ListenTranscriber}. 1.46 : choix du canal, du
 * titre et du texte du résultat ({@link ListenResults.Notice}), suite d'une décision ({@link ListenAction.Decided}),
 * étapes RESULTAT, AFFICHE et DECISION de la trace.
 */
public final class ListenPiecesCheck {
    private static int failures;
    private static int cases;

    static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    public static void main(String[] args) throws Exception {
        queue();
        settings();
        autoSetting();
        transcriber();
        results();
        grants();
        resultNotice();
        resultTrace();
        decision();
        decisionFailures();
        System.out.println(failures == 0 ? "ListenPiecesCheck OK (" + cases + " cas)"
                : "ListenPiecesCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void queue() throws Exception {
        ListenBlockQueue q = new ListenBlockQueue(2);
        short[] a = {1};
        expect("file : un bloc posé est copié", q.offer(a) && (a[0] = 9) == 9 && q.poll(0)[0] == 1);
        q.offer(new short[] {1});
        q.offer(new short[] {2});
        boolean third = q.offer(new short[] {3});
        expect("file pleine : le plus ancien est jeté et compté", !third && q.dropped() == 1 && q.size() == 2);
        expect("file : ordre conservé après perte", q.poll(0)[0] == 2 && q.poll(0)[0] == 3);
        long t0 = System.nanoTime();
        expect("file vide : poll rend null après le délai", q.poll(30) == null && System.nanoTime() - t0 >= 25_000_000L);
        q.offer(new short[] {5});
        q.clear();
        expect("file : clear vide", q.size() == 0 && q.poll(0) == null);
        boolean refused = false;
        try {
            new ListenBlockQueue(0);
        } catch (IllegalArgumentException e) {
            refused = true;
        }
        expect("file : capacité 0 refusée", refused);
        ListenBlockQueue waiting = new ListenBlockQueue(2);
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(30);
            } catch (InterruptedException ignored) {
                return;
            }
            waiting.offer(new short[] {7});
        });
        t.start();
        long w0 = System.nanoTime();
        short[] got = waiting.poll(2000);
        expect("file : poll est réveillé par un bloc posé", got != null && got[0] == 7);
        expect("file : le réveil est immédiat (pas tout le délai)", System.nanoTime() - w0 < 1_000_000_000L);
    }

    static Map<String, Object> state(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static void settings() {
        ListenSettings off = ListenSettings.off();
        expect("réglages : éteints par défaut", !off.enabled && off.apps.isEmpty() && !off.voiceStartAllowed());
        expect("réglages : null = éteint", !ListenSettings.fromState(null).enabled && !ListenSettings.enabledIn(null));
        Map<String, Object> view = state("settings", state("mute_listen", "on"));
        expect("réglages : /api/settings « on »", ListenSettings.enabledIn(view));
        expect("réglages : /api/settings « off » ou absent",
                !ListenSettings.enabledIn(state("settings", state("mute_listen", "off")))
                        && !ListenSettings.enabledIn(state("settings", state())) && !ListenSettings.enabledIn(state()));
        ListenSettings on = ListenSettings.fromState(state("enabled", true, "apps", Arrays.asList("com.whatsapp", " ", 3, "x.y"),
                "start", "bouton", "beep", false, "max_min", 30L, "silence_min", 3L));
        expect("réglages : lus", on.enabled && on.apps.equals(Arrays.asList("com.whatsapp", "x.y")) && !on.beep
                && on.maxMin == 30 && on.silenceMin == 3);
        expect("réglages : « bouton » seul refuse la voix", !on.voiceStartAllowed());
        ListenSettings bad = ListenSettings.fromState(state("enabled", true, "max_min", 9999L, "silence_min", "x", "start", "?"));
        expect("réglages : hors bornes = défaut", bad.maxMin == 90 && bad.silenceMin == 5 && bad.voiceStartAllowed()
                && bad.beep);
        expect("réglages : enabled faux = éteint même avec des applis",
                !ListenSettings.fromState(state("enabled", false, "apps", Arrays.asList("a"))).enabled);
        boolean immutable = false;
        try {
            on.apps.add("z");
        } catch (UnsupportedOperationException e) {
            immutable = true;
        }
        expect("réglages : liste d'applis immuable", immutable);
    }

    static void autoSetting() {
        expect("auto : éteint par défaut", !ListenSettings.off().auto && !ListenSettings.off().autoCall());
        expect("auto : null = faux", !ListenSettings.fromState(null).auto);
        ListenSettings yes = ListenSettings.fromState(state("enabled", true, "auto", true));
        expect("auto : lu (vrai)", yes.auto && yes.autoCall());
        expect("auto : absent = faux (serveur ancien)", !ListenSettings.fromState(state("enabled", true)).auto);
        expect("auto : autre type = faux", !ListenSettings.fromState(state("enabled", true, "auto", "on")).auto
                && !ListenSettings.fromState(state("enabled", true, "auto", 1L)).auto
                && !ListenSettings.fromState(state("enabled", true, "auto", "true")).auto);
        expect("auto : faux explicite = faux", !ListenSettings.fromState(state("enabled", true, "auto", false)).auto);
        expect("auto : sans écoute allumée, sans effet", !ListenSettings.fromState(state("enabled", false, "auto", true))
                .autoCall() && !ListenSettings.fromState(state("enabled", false, "auto", true)).auto);
    }

    /** Moteur factice : enregistre ce qu'on lui donne. */
    static final class Engine implements ListenTranscriber.Engine {
        int decoded;
        int calls;
        String text = "bonjour";
        boolean failDecode;
        boolean failIo;

        public String decode(short[] pcm) throws IOException {
            calls++;
            if (failIo) {
                throw new IOException("x");
            }
            if (failDecode) {
                throw new IllegalStateException("moteur");
            }
            decoded += pcm.length;
            return text;
        }
    }

    static ListenPorts.Slice slice(int samples) {
        return new ListenPorts.Slice(new short[samples], "piece", null, 0, 0L, samples / 16);
    }

    static void transcriber() {
        Engine e = new Engine();
        List<Runnable> jobs = new ArrayList<>();
        ListenTranscriber t = new ListenTranscriber(() -> e, jobs::add);
        expect("transcripteur : rien avant start", t.poll() == null);
        t.start(slice(3000));
        t.start(slice(10));
        expect("transcripteur : un seul calcul à la fois", jobs.size() == 1);
        expect("transcripteur : pas de résultat avant le calcul", t.poll() == null);
        jobs.get(0).run();
        ListenPorts.Done d = t.poll();
        expect("transcripteur : texte rendu, tranche entière décodée", d != null && d.ok && "bonjour".equals(d.text) && e.decoded == 3000);
        t.start(slice(100));
        expect("transcripteur : une nouvelle tranche repart", jobs.size() == 2);
        jobs.get(1).run();
        expect("transcripteur : deuxième tranche rendue", "bonjour".equals(t.poll().text));

        t.start(slice(100));
        t.cancel();
        jobs.get(2).run();
        expect("transcripteur : résultat annulé jamais rendu", t.poll() == null);
        int callsBefore = e.calls;
        t.start(slice(100));
        t.cancel();
        t.start(slice(100));
        jobs.get(3).run();
        jobs.get(4).run();
        expect("transcripteur : calcul lancé après annulation non exécuté", e.calls == callsBefore + 1);
        t.poll();
        t.start(slice(100));
        jobs.get(5).run();
        t.cancel();
        expect("transcripteur : résultat prêt puis annulé jamais rendu", t.poll() == null);
        t.start(slice(100));
        expect("transcripteur : repart après annulation", jobs.size() == 7);
        e.failDecode = true;
        jobs.get(6).run();
        ListenPorts.Done f = t.poll();
        expect("transcripteur : échec du moteur = non ok, sans texte", f != null && !f.ok && f.text.isEmpty());
        e.failDecode = false;
        e.failIo = true;
        t.start(slice(100));
        jobs.get(7).run();
        expect("transcripteur : échec d'entrée-sortie = non ok", !t.poll().ok);
        ListenTranscriber none = new ListenTranscriber(() -> null, Runnable::run);
        none.start(slice(100));
        ListenPorts.Done n = none.poll();
        expect("transcripteur : moteur absent = non ok", n != null && !n.ok);
        ListenTranscriber broken = new ListenTranscriber(() -> e, r -> { throw new java.util.concurrent.RejectedExecutionException(); });
        broken.start(slice(10));
        expect("transcripteur : exécuteur refusé = non ok", !broken.poll().ok);
        Engine blank = new Engine();
        blank.text = null;
        ListenTranscriber nullText = new ListenTranscriber(() -> blank, Runnable::run);
        nullText.start(slice(10));
        expect("transcripteur : texte null = vide", nullText.poll().text.isEmpty());
    }

    static void results() {
        ListenResults r = new ListenResults();
        expect("résultat : vide au départ", !r.has() && "{}".equals(r.toJson()) && r.session().isEmpty());
        Map<String, Object> body = state("session", "s1", "state", "done", "summary", "Résumé", "message", "", "call_note", "",
                "proposals", Arrays.asList(state("index", 0L), state("index", 1L)));
        r.put(ListenWire.resultOf(body), "Note d'appel");
        expect("résultat : deux propositions à décider", r.has() && r.proposals() == 2 && r.pending() == 2 && !r.allDecided());
        expect("résultat : mauvaise séance refusée", !r.claim("autre", 0));
        expect("résultat : index hors plage refusé", !r.claim("s1", 2) && !r.claim("s1", -1));
        expect("résultat : première décision acceptée", r.claim("s1", 0));
        expect("résultat : une proposition ne se décide qu'une fois", !r.claim("s1", 0));
        r.release(0);
        expect("résultat : décision rendue après échec réseau", r.claim("s1", 0));
        r.claim("s1", 1);
        expect("résultat : tout décidé", r.allDecided() && r.pending() == 0);
        expect("résultat : la page reçoit résumé et état des décisions",
                r.toJson().contains("\"summary\":\"Résumé\"") && r.toJson().contains("\"decided\":[true,true]"));
        r.clear();
        expect("résultat : effacé", !r.has() && !r.claim("s1", 0));
    }

    static void grants() {
        ListenGrants g = new ListenGrants();
        ListenAction a = ListenAction.parse(state("type", "timer", "minutes", 5L, "label", "x")).action;
        expect("action : l'action de test est valide", a != null);
        expect("action : rien d'accordé sans décision", g.take("s1", 0) == null);
        g.grant("s1", 0, a);
        expect("action : mauvaise séance ou index refusés", g.take("s2", 0) == null && g.take("s1", 1) == null);
        expect("action : accordée après « Accepter »", g.take("s1", 0) == a);
        expect("action : usage unique", g.take("s1", 0) == null);
        g.grant("", 0, a);
        g.grant(null, 0, a);
        g.grant("s1", -1, a);
        g.grant("s1", 0, null);
        expect("action : séance vide, index négatif ou action nulle ignorés", g.size() == 0);
        for (int i = 0; i < ListenGrants.MAX + 5; i++) {
            g.grant("s", i, a);
        }
        expect("action : mémoire bornée, les plus anciennes jetées",
                g.size() == ListenGrants.MAX && g.take("s", 0) == null && g.take("s", ListenGrants.MAX + 4) == a);
        g.clear();
        expect("action : « tout effacer » retire tout", g.size() == 0);
    }

    // ------------------------------------------------------------------ 1.46 : résultat montré, décision, trace

    /** Trace en mémoire : horloge fixe, lignes gardées. */
    static final class Probe implements ListenTrace.Clock, ListenTrace.Sink {
        final List<String> lines = new ArrayList<>();

        @Override
        public long wallMs() {
            return 1_795_000_000_000L;
        }

        @Override
        public int offsetMinutes(long wallMs) {
            return 60;
        }

        @Override
        public void line(String line) {
            lines.add(line);
        }

        String last() {
            return lines.isEmpty() ? "" : lines.get(lines.size() - 1);
        }
    }

    /** Résumé « entendu » des cas : il ne doit sortir ni à vide, ni sur l'écran verrouillé, ni dans la trace. */
    static final String HEARD = "Le plombier passe jeudi";
    static final String[] HEARD_WORDS = {"plombier", "jeudi", "passe", "Titre", "secret"};

    static ListenWire.ResultView view(String code, String summary, String message, int proposals) {
        List<Object> list = new ArrayList<>();
        for (int i = 0; i < proposals; i++) {
            list.add(state("index", (long) i, "kind", "rappel", "title", "Titre secret " + i));
        }
        Map<String, Object> body = state("session", "s1", "state", "done", "summary", summary, "message", message,
                "proposals", list);
        if (code != null) {
            body.put("code", code);
        }
        return ListenWire.resultOf(body);
    }

    static boolean silent(String text) {
        for (String word : HEARD_WORDS) {
            if (text.contains(word)) {
                return false;
            }
        }
        return true;
    }

    /** D2 : bandeau (canal neuf) seulement s'il y a une proposition ; à vide, une ligne sur le canal muet qui dit pourquoi. */
    static void resultNotice() {
        expect("canal neuf : identifiant et nom", "clovis_listen_result".equals(ListenResults.Notice.CHANNEL_RESULT)
                && "Résultat d'écoute".equals(ListenResults.Notice.CHANNEL_RESULT_NAME)
                && !ListenResults.Notice.CHANNEL_RESULT.equals(ListenResults.Notice.CHANNEL_MUTE));
        ListenResults.Notice one = ListenResults.Notice.of(view("", HEARD, "", 1), false);
        expect("1 proposition : canal neuf, bandeau", "clovis_listen_result".equals(one.channel) && one.banner
                && one.shown == ListenTrace.Channel.RESULTAT);
        expect("1 proposition : titre « 1 proposition »", "1 proposition".equals(one.title));
        expect("1 proposition : bouton « Accepter »", one.buttons == ListenResults.Notice.Buttons.ACCEPT);
        expect("1 proposition, déverrouillé : ce qui est proposé (code fermé), puis le résumé",
                ("Rappel proposé. " + HEARD).equals(one.text));
        resultLocked();
        resultKinds();
        ListenResults.Notice two = ListenResults.Notice.of(view("", HEARD, "", 2), false);
        expect("2 propositions : « 2 propositions », « Voir », pas d'« Accepter »", "2 propositions".equals(two.title)
                && two.buttons == ListenResults.Notice.Buttons.VIEW && two.banner);
        ListenResults.Notice three = ListenResults.Notice.of(view("", HEARD, "", 3), false);
        expect("3 propositions : titre « 3 propositions »", "3 propositions".equals(three.title));
        expect("3 propositions : canal neuf, « Voir », pas d'« Accepter »", "clovis_listen_result".equals(three.channel)
                && three.banner && three.buttons == ListenResults.Notice.Buttons.VIEW
                && three.shown == ListenTrace.Channel.RESULTAT);
        expect("écran verrouillé : phrase fixe, aucun texte entendu", "Clovis a fini d'écouter".equals(one.publicTitle)
                && one.publicTitle.equals(three.publicTitle) && silent(one.publicTitle) && silent(one.title)
                && silent(three.title));
        expect("un code de cas vide n'éteint pas le bandeau s'il y a une proposition",
                ListenResults.Notice.of(view("rien", HEARD, "Rien à proposer.", 1), false).banner
                        && ListenResults.Notice.of(view("rien", HEARD, "Rien à proposer.", 1), false).cause
                        == ListenTrace.Message.AUCUN);

        // code du serveur, phrase du serveur, texte attendu, code de trace attendu
        Object[][] empty = {
            {"trop_court", "Appel trop court : rien à proposer.", "Appel trop court", ListenTrace.Message.TROP_COURT},
            {"trop_court", "Conversation trop courte : rien à proposer.", "Conversation trop courte",
                ListenTrace.Message.TROP_COURT},
            {"rien", "Rien à proposer.", "Rien à proposer", ListenTrace.Message.RIEN},
            {"echec", "Analyse en échec : rien n'a été gardé.", "Analyse en échec", ListenTrace.Message.ECHEC},
            {"sans_cle", "Aucune clé pour DeepSeek : ajoutez-la dans Réglages → Modèle, ou choisissez un autre modèle"
                + " pour l'écoute.", "Aucune clé", ListenTrace.Message.SANS_CLE},
            {null, "L'analyse a échoué : rien n'a été gardé.", "Analyse en échec", ListenTrace.Message.ECHEC},
            {null, "Conversation trop courte : rien à proposer.", "Conversation trop courte",
                ListenTrace.Message.TROP_COURT},
            {null, "Aucune clé pour DeepSeek : ajoutez-la dans Réglages → Modèle, ou choisissez un autre modèle pour"
                + " l'écoute.", "Aucune clé", ListenTrace.Message.SANS_CLE},
            {null, "", "Rien à proposer", ListenTrace.Message.AUCUN},
            {"", "", "Rien à proposer", ListenTrace.Message.AUCUN},
            {"code_inconnu", "Phrase nouvelle du serveur.", "Rien à proposer", ListenTrace.Message.AUTRE},
            {"echec", "Appel trop court : rien à proposer.", "Analyse en échec", ListenTrace.Message.ECHEC},
        };
        for (Object[] c : empty) {
            ListenResults.Notice p = ListenResults.Notice.of(view((String) c[0], HEARD, (String) c[1], 0), false);
            String label = "à vide (" + (c[0] == null ? "sans code" : "code « " + c[0] + " »") + ") : « " + c[2] + " »";
            expect(label.length() > 72 ? label.substring(0, 72) : label, c[2].equals(p.text) && p.cause == c[3]);
            expect("  canal muet, pas de bandeau, pas de bouton, rien d'entendu", "clovis_listen".equals(p.channel)
                    && !p.banner && p.shown == ListenTrace.Channel.MUET && p.buttons == ListenResults.Notice.Buttons.NONE
                    && "Écoute terminée".equals(p.title) && silent(p.text) && silent(p.publicTitle));
        }
        expect("résultat nul : rien à proposer, canal muet", !ListenResults.Notice.of(null, false).banner
                && "Rien à proposer".equals(ListenResults.Notice.of(null, false).text));
    }

    /** Relecture 1.46 (M5) : téléphone verrouillé au moment du bandeau, aucun mot du résumé ni d'un titre dans le texte. */
    static void resultLocked() {
        ListenResults.Notice one = ListenResults.Notice.of(view("", HEARD, "", 1), true);
        expect("verrouillé, 1 proposition : texte fixe, aucun mot entendu", "Rappel proposé. Déverrouille pour voir."
                .equals(one.text) && silent(one.text) && silent(one.title) && silent(one.publicTitle));
        expect("verrouillé, 1 proposition : toujours le bandeau, « 1 proposition », « Accepter »", one.banner
                && "1 proposition".equals(one.title) && one.buttons == ListenResults.Notice.Buttons.ACCEPT
                && "clovis_listen_result".equals(one.channel));
        ListenResults.Notice three = ListenResults.Notice.of(view("", HEARD, "", 3), true);
        expect("verrouillé, 3 propositions : « Déverrouille pour voir. », rien d'entendu", "Déverrouille pour voir."
                .equals(three.text) && silent(three.text) && three.banner
                && three.buttons == ListenResults.Notice.Buttons.VIEW);
        ListenResults.Notice message = ListenResults.Notice.of(view("", "", "Le plombier a dit jeudi", 2), true);
        expect("verrouillé : la phrase du serveur ne sort pas non plus", "Déverrouille pour voir.".equals(message.text));
        expect("déverrouillé, 3 propositions : le résumé, comme avant", HEARD.equals(
                ListenResults.Notice.of(view("", HEARD, "", 3), false).text));
        ListenResults.Notice empty = ListenResults.Notice.of(view("rien", HEARD, "Rien à proposer.", 0), true);
        expect("verrouillé, à vide : la même phrase fixe, canal muet", "Rien à proposer".equals(empty.text)
                && !empty.banner && silent(empty.text));
    }

    static ListenWire.ResultView one(Object... proposal) {
        Map<String, Object> body = state("session", "s1", "state", "done", "summary", HEARD, "message", "",
                "proposals", Arrays.asList(state(proposal)));
        return ListenWire.resultOf(body);
    }

    /** Relecture 1.46 (m6) : avant « Accepter », le bandeau dit ce qui est proposé, par un code fermé (jamais le titre). */
    static void resultKinds() {
        Object[][] kinds = {
            {"Minuteur proposé.", one("kind", "rappel", "title", "Titre secret", "time", state("in_minutes", 10L))},
            {"Alarme proposée.", one("kind", "rappel", "title", "Titre secret", "time", state("at", "17:45"))},
            {"Rappel proposé.", one("kind", "rappel", "title", "Titre secret")},
            {"Note proposée.", one("kind", "note", "title", "Titre secret")},
            {"Liste proposée.", one("kind", "liste", "title", "Titre secret", "items", Arrays.asList("secret"))},
            {"Brouillon de mail proposé.", one("kind", "mail", "title", "Titre secret", "body", "secret")},
        };
        for (Object[] k : kinds) {
            ListenWire.ResultView v = (ListenWire.ResultView) k[1];
            expect("1 proposition : « " + k[0] + " » puis le résumé ; verrouillé, sans le résumé",
                    (k[0] + " " + HEARD).equals(ListenResults.Notice.of(v, false).text)
                            && (k[0] + " Déverrouille pour voir.").equals(ListenResults.Notice.of(v, true).text)
                            && silent(ListenResults.Notice.of(v, true).text));
        }
        expect("type inconnu ou absent : aucun mot inventé, le résumé seul", HEARD.equals(ListenResults.Notice.of(
                one("kind", "Titre secret"), false).text) && HEARD.equals(ListenResults.Notice.of(one("index", 0L),
                false).text) && "Déverrouille pour voir.".equals(ListenResults.Notice.of(one("kind", 5L), true).text));
        expect("2 propositions : pas de type (elles se lisent dans la page)", HEARD.equals(
                ListenResults.Notice.of(view("", HEARD, "", 2), false).text));
    }

    /** RESULTAT puis AFFICHE : des codes et des nombres, jamais le résumé ni un titre. */
    static void resultTrace() {
        Probe p = new Probe();
        ListenTrace t = new ListenTrace(p, p);
        t.seance();
        ListenResults.Notice.of(view("trop_court", HEARD, "Appel trop court : rien à proposer.", 0), false).trace(t, true);
        expect("trace à vide : RESULTAT trop_court puis AFFICHE muet", p.lines.size() == 2
                && p.lines.get(0).endsWith(" RESULTAT trop_court propositions=0") && p.last().endsWith(" AFFICHE muet"));
        int before = p.lines.size();
        t.resultat(0, ListenTrace.Message.AUTRE);
        expect("trace : le RESULTAT de la boucle, venu après, ne double pas la ligne", p.lines.size() == before);
        t.seance();
        ListenResults.Notice.of(view("", HEARD, "", 1), false).trace(t, true);
        expect("trace 1 proposition : RESULTAT aucun, AFFICHE resultat", p.lines.get(2).endsWith(
                " RESULTAT aucun propositions=1") && p.last().endsWith(" AFFICHE resultat"));
        t.seance();
        ListenResults.Notice.of(view("", HEARD, "", 3), false).trace(t, false);
        expect("trace : notification impossible = AFFICHE aucun", p.lines.get(4).endsWith(
                " RESULTAT aucun propositions=3") && p.last().endsWith(" AFFICHE aucun"));
        t.seance();
        ListenResults.Notice.of(view("sans_cle", HEARD, "Aucune clé pour DeepSeek.", 0), false).trace(t, true);
        expect("trace : aucune clé", p.lines.get(6).endsWith(" RESULTAT sans_cle propositions=0"));
        boolean clean = p.lines.size() == 8;
        for (String line : p.lines) {
            clean &= ListenTrace.wellFormed(line) && silent(line) && !line.contains("DeepSeek");
        }
        expect("trace : 8 lignes au format, aucun mot du résumé ni d'un titre", clean);
    }

    static ListenPorts.Reply reply(int status, Object... kv) {
        return new ListenPorts.Reply(status, state(kv));
    }

    /** Contrat du minuteur : « seconds » = durée ; « notice » = texte montré, aucune action ; trace DECISION. */
    static void decision() {
        Probe p = new Probe();
        ListenTrace t = new ListenTrace(p, p);
        t.seance();
        ListenGrants g = new ListenGrants();
        ListenAction.Decided timer = ListenAction.Decided.settle(reply(200, "action", state("type", "timer",
                "minutes", 9L, "seconds", 540L, "label", "Sortir le pain")), "s1", 0, true, g, t, 5000L);
        expect("décision : minuteur accepté, durée en secondes", timer.ok && timer.action != null
                && timer.action.seconds == 540 && timer.notice.isEmpty() && timer.error.isEmpty());
        expect("décision : DECISION accepte rang=1 type=minuteur secondes=540", p.last().endsWith(
                " DECISION accepte rang=1 type=minuteur secondes=540"));
        expect("décision : l'action accordée porte l'heure de l'accord (horloge monotone)", timer.action.grantedAtMs
                == 5000L);
        ListenAction byPage = timer.action.due(5000L + 60_000L);
        expect("par la page, lancé 60 s après l'accord : 480 s, pas 540 (relecture 1.46, M2)", byPage != null
                && byPage.seconds == 480 && timer.action.due(5000L + 540_000L) == null);
        expect("décision : l'action acceptée est accordée, une seule fois", g.take("s1", 0) == timer.action
                && g.take("s1", 0) == null);
        ListenAction.Decided old = ListenAction.Decided.settle(reply(200, "action", state("type", "timer",
                "minutes", 10L, "label", "x")), "s1", 1, true, g, t, 5000L);
        expect("décision : serveur sans seconds = minutes x 60", old.ok && old.action.seconds == 600
                && p.last().endsWith(" DECISION accepte rang=2 type=minuteur secondes=600"));
        ListenAction.Decided rest = ListenAction.Decided.settle(reply(200, "action", state("type", "timer",
                "minutes", 3L, "seconds", 187L, "label", "x")), "s1", 2, true, g, t, 5000L);
        expect("décision : accepté tard, le reste (187 s) et non 3 x 60", rest.ok && rest.action.seconds == 187
                && p.last().endsWith(" DECISION accepte rang=3 type=minuteur secondes=187"));
        g.clear();

        ListenAction.Decided late = ListenAction.Decided.settle(reply(200, "done", true, "notice",
                "Délai déjà passé."), "s1", 0, true, g, t, 5000L);
        expect("notice : texte à montrer à la place de « fait »", late.ok && "Délai déjà passé.".equals(late.notice));
        expect("notice : aucune action, rien d'accordé, rien à lancer", late.action == null && late.raw.isEmpty()
                && g.size() == 0 && g.take("s1", 0) == null);
        expect("notice : DECISION accepte rang=1 type=avis secondes=0", p.last().endsWith(
                " DECISION accepte rang=1 type=avis secondes=0") && !p.last().contains("Délai"));
        ListenAction.Decided both = ListenAction.Decided.settle(reply(200, "notice", "Délai déjà passé.", "action",
                state("type", "timer", "minutes", 9L, "seconds", 540L)), "s1", 0, true, g, t, 5000L);
        expect("notice ET action (hors contrat) : la notice gagne, rien n'est lancé", both.ok && both.action == null
                && both.raw.isEmpty() && !both.notice.isEmpty() && g.size() == 0 && p.last().contains("type=avis"));
        ListenAction.Decided odd = ListenAction.Decided.settle(reply(200, "done", true, "notice", 5L), "s1", 0, true, g, t, 5000L);
        expect("notice non texte : ignorée (réponse « fait » ordinaire)", odd.ok && odd.notice.isEmpty()
                && odd.action == null && p.last().endsWith(" DECISION accepte rang=1 type=aucune secondes=0"));

        ListenAction.Decided note = ListenAction.Decided.settle(reply(200, "done", true, "id", 3L), "s1", 2, true, g, t, 5000L);
        expect("note ou liste acceptée : fait, sans action ni notice", note.ok && note.action == null
                && note.notice.isEmpty() && p.last().endsWith(" DECISION accepte rang=3 type=aucune secondes=0"));
        ListenAction.Decided alarm = ListenAction.Decided.settle(reply(200, "action", state("type", "alarm", "hour",
                18L, "minute", 30L, "label", "Appeler")), "s1", 0, true, g, t, 5000L);
        expect("alarme à heure fixe : inchangée", alarm.ok && alarm.action.kind == ListenAction.Kind.ALARM
                && alarm.action.hour == 18 && p.last().endsWith(" DECISION accepte rang=1 type=alarme secondes=0"));
        ListenAction.Decided mail = ListenAction.Decided.settle(reply(200, "action", state("type", "mail", "subject",
                "Bilan")), "s1", 1, true, g, t, 5000L);
        expect("courriel : inchangé", mail.ok && mail.action.kind == ListenAction.Kind.MAIL
                && p.last().endsWith(" DECISION accepte rang=2 type=courriel secondes=0"));
        g.clear();
        ListenAction.Decided refused = ListenAction.Decided.settle(reply(200, "done", true, "notice", "x", "action",
                state("type", "timer", "minutes", 9L)), "s1", 1, false, g, t, 5000L);
        expect("refus : ni action ni notice, quoi que rende le serveur", refused.ok && refused.action == null
                && refused.notice.isEmpty() && g.size() == 0
                && p.last().endsWith(" DECISION refuse rang=2 type=aucune secondes=0"));
        boolean clean = true;
        for (String line : p.lines) {
            clean &= ListenTrace.wellFormed(line) && !line.contains("pain") && !line.contains("Bilan")
                    && !line.contains("Appeler") && !line.contains("Délai");
        }
        expect("DECISION : toutes les lignes au format, sans étiquette, objet ni notice", clean && p.lines.size() == 10);
    }

    static void decisionFailures() {
        Probe p = new Probe();
        ListenTrace t = new ListenTrace(p, p);
        t.seance();
        ListenGrants g = new ListenGrants();
        ListenAction.Decided bad = ListenAction.Decided.settle(reply(200, "action", state("type", "timer", "minutes",
                9L, "seconds", 0L)), "s1", 0, true, g, t, 5000L);
        expect("action hors bornes : refusée, rien d'accordé", !bad.ok && bad.action == null
                && ListenAction.Decided.MSG_BAD_ACTION.equals(bad.error) && g.size() == 0
                && p.last().endsWith(" DECISION accepte rang=1 type=echec secondes=0"));
        ListenAction.Decided stale = ListenAction.Decided.settle(reply(409, "error", "deja"), "s1", 0, true, g, t, 5000L);
        expect("409 : déjà décidée ou périmée", !stale.ok && ListenAction.Decided.MSG_STALE.equals(stale.error)
                && stale.action == null && p.last().endsWith(" DECISION accepte rang=1 type=echec secondes=0"));
        ListenAction.Decided net = ListenAction.Decided.settle(ListenPorts.Reply.NETWORK, "s1", 1, false, g, t, 5000L);
        expect("réseau coupé : réessaie", !net.ok && ListenAction.Decided.MSG_RETRY.equals(net.error)
                && p.last().endsWith(" DECISION refuse rang=2 type=echec secondes=0"));
        ListenAction.Decided ignored = ListenAction.Decided.settle(reply(500, "notice", "Délai déjà passé.", "action",
                state("type", "timer", "minutes", 9L)), "s1", 0, true, g, t, 5000L);
        expect("réponse en erreur : ni notice ni action lues", !ignored.ok && ignored.notice.isEmpty()
                && ignored.action == null && g.size() == 0);
    }
}
