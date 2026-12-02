package app.jarvis.pocket;

import app.jarvis.pocket.ListenFakes.Rig;
import app.jarvis.pocket.ListenState.State;

import static app.jarvis.pocket.ListenFakes.reply;

import java.util.Arrays;

/**
 * Banc PC de {@link ListenLoop}, volet « pannes » : codes d'erreur du serveur (403, 409, 400, 404), réseau coupé puis
 * revenu, échec de stop, résultat lent ou absent, clôture qui attend la transcription en cours.
 */
public final class ListenLoopFaultCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        forbidden();
        closedByServer();
        badRequest();
        unknown();
        network();
        stopFailures();
        results();
        draining();
        pings();
        arming();
        staleWork();
        traced();
        System.out.println(failures == 0 ? "ListenLoopFaultCheck OK (" + cases + " cas)"
                : "ListenLoopFaultCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void forbidden() {
        Rig r = new Rig();
        r.server.textReplies.add(reply(403, "error", "ecoute_coupee"));
        r.startRoom();
        r.sentence(25);
        expect("403 ecoute_coupee : arrêt, séance perdue", r.loop.state() == State.IDLE && !r.loop.busy()
                && !r.loop.wantsAudio());
        expect("403 : ni stop, ni résultat, ni abort (le serveur a déjà tout effacé)", r.server.count("stop") == 0
                && r.server.count("result") == 0 && r.server.count("abort") == 0);
        expect("403 : l'utilisateur est prévenu", r.notes.messages.size() == 1 && r.notes.results.isEmpty());
        r.startRoom();
        expect("403 : une nouvelle séance reste possible", r.loop.state() == State.ROOM);
        Rig ping = new Rig();
        ping.server.pingReplies.add(reply(403, "error", "ecoute_coupee"));
        ping.startRoom();
        ping.speak(31);
        expect("ping 403 : séance perdue", ping.loop.state() == State.IDLE && ping.server.count("stop") == 0);
    }

    private static void closedByServer() {
        Rig r = new Rig();
        r.server.textReplies.add(reply(409, "error", "fermee"));
        r.startRoom();
        r.sentence(25);
        r.settle(30);
        expect("409 fermee : pas de stop, résultat lu", r.server.count("stop") == 0 && r.server.count("result") >= 1
                && r.notes.results.size() == 1 && r.loop.state() == State.IDLE);
        Rig ping = new Rig();
        ping.server.pingReplies.add(reply(409, "error", "fermee"));
        ping.startRoom();
        ping.speak(31);
        ping.settle(30);
        expect("ping 409 fermee : résultat lu aussi", ping.server.count("stop") == 0 && ping.notes.results.size() == 1);
    }

    private static void badRequest() {
        Rig r = new Rig();
        r.server.textReplies.add(reply(400, "error", "tranche invalide"));
        r.startRoom();
        r.sentence(25);
        expect("400 : tranche jetée, comptée, l'écoute continue", r.loop.state() == State.ROOM
                && r.loop.rejectedSlices() == 1 && r.server.texts.isEmpty());
        r.sentence(25);
        expect("400 : la tranche suivante part normalement", r.server.texts.size() == 1);
        expect("400 : pas de nouvel essai de la même tranche", r.server.count("text") == 2);
    }

    private static void unknown() {
        Rig r = new Rig();
        r.server.textReplies.add(reply(404, "error", "inconnue"));
        r.startRoom();
        r.sentence(25);
        expect("404 : séance inconnue du serveur, perdue", r.loop.state() == State.IDLE
                && r.server.count("stop") == 0 && r.notes.messages.size() == 1);
    }

    private static void network() {
        Rig r = new Rig();
        r.server.textReplies.add(ListenPorts.Reply.NETWORK);
        r.server.textReplies.add(ListenPorts.Reply.NETWORK);
        r.startRoom();
        r.sentence(25);
        expect("réseau coupé : pas de nouvel essai immédiat (pas de blocage)", r.server.count("text") == 1
                && r.loop.state() == State.ROOM);
        r.quiet(2);
        expect("réseau : deuxième essai après 1 s", r.server.count("text") == 2);
        r.quiet(4);
        expect("réseau revenu : troisième essai réussi, la tranche part", r.server.count("text") == 3
                && r.server.texts.size() == 1 && r.loop.state() == State.ROOM);
        Rig dead = new Rig();
        dead.server.textDefault = ListenPorts.Reply.NETWORK;
        dead.startRoom();
        dead.sentence(25);
        dead.quiet(10);
        expect("réseau coupé pour de bon : trois essais puis abandon", dead.server.count("text") == 3
                && dead.loop.state() == State.IDLE && !dead.loop.busy());
        expect("abandon : abort tenté une fois, ni stop ni résultat", dead.server.count("abort") == 1
                && dead.server.count("stop") == 0 && dead.server.count("result") == 0);
        expect("abandon : l'utilisateur est prévenu", dead.notes.messages.size() == 1 && dead.logHasNoSecret());
        Rig err = new Rig();
        err.server.textReplies.add(reply(500, "error", "interne"));
        err.startRoom();
        err.sentence(25);
        err.quiet(2);
        expect("500 : traité comme le réseau (nouvel essai)", err.server.count("text") == 2
                && err.server.texts.size() == 1);
        Rig denied = new Rig();
        denied.server.textReplies.add(reply(401, "error", "cle"));
        denied.startRoom();
        denied.sentence(25);
        expect("401 : abandon sans nouvel essai", denied.server.count("text") == 1 && denied.loop.state() == State.IDLE);
    }

    private static void stopFailures() {
        Rig r = new Rig();
        r.server.stopDefault = ListenPorts.Reply.NETWORK;
        r.startRoom();
        r.speak(5);
        r.loop.userStop();
        r.settle(80);
        expect("stop en échec : trois essais puis cancel", r.server.count("stop") == 3
                && r.loop.state() == State.IDLE && !r.loop.busy());
        expect("stop en échec : abort tenté, résultat jamais lu", r.server.count("abort") == 1
                && r.server.count("result") == 0 && r.notes.results.isEmpty() && r.notes.messages.size() == 1);
        Rig denied = new Rig();
        denied.server.stopDefault = reply(403, "error", "ecoute_coupee");
        denied.startRoom();
        denied.speak(5);
        denied.loop.userStop();
        denied.settle(30);
        expect("stop 403 : cancel sans nouvel essai", denied.server.count("stop") == 1
                && denied.loop.state() == State.IDLE);
        Rig flaky = new Rig();
        flaky.server.stopReplies.add(ListenPorts.Reply.NETWORK);
        flaky.startRoom();
        flaky.speak(5);
        flaky.loop.userStop();
        flaky.settle(80);
        expect("stop qui réussit au deuxième essai : résultat lu", flaky.server.count("stop") == 2
                && flaky.notes.results.size() == 1);
        Rig closed = new Rig();
        closed.server.stopDefault = reply(409, "error", "fermee");
        closed.startRoom();
        closed.speak(5);
        closed.loop.userStop();
        closed.settle(30);
        expect("stop 409 : déjà clos côté serveur, résultat lu", closed.notes.results.size() == 1);
    }

    private static void results() {
        Rig r = new Rig();
        r.server.resultReplies.add(reply(202, "state", "closing"));
        r.server.resultReplies.add(reply(202, "state", "closing"));
        r.startRoom();
        r.speak(5);
        r.loop.userStop();
        r.settle(80);
        expect("résultat 202 deux fois puis 200 : lu une seule fois", r.server.count("result") == 3
                && r.notes.results.size() == 1 && r.loop.state() == State.IDLE);
        Rig slow = new Rig();
        slow.server.resultDefault = reply(202, "state", "closing");
        slow.startRoom();
        slow.speak(5);
        slow.loop.userStop();
        for (int i = 0; i < 100 && slow.loop.busy(); i++) {
            slow.tick(1000);
        }
        expect("analyse qui n'arrive jamais : message, séance close", !slow.loop.busy() && slow.notes.results.isEmpty()
                && slow.notes.messages.size() == 1 && slow.loop.state() == State.IDLE);
        expect("analyse absente : le serveur est prié d'écarter l'analyse (abort), une fois",
                slow.server.count("abort") == 1);
        Rig gone = new Rig();
        gone.server.resultDefault = reply(404, "error", "inconnue");
        gone.startRoom();
        gone.speak(5);
        gone.loop.userStop();
        gone.settle(30);
        expect("résultat 404 : message, séance close", gone.notes.results.isEmpty() && gone.notes.messages.size() == 1
                && gone.loop.state() == State.IDLE);
    }

    private static void draining() {
        Rig r = new Rig();
        r.tx.manual = true;
        r.startRoom();
        r.sentence(25);
        r.loop.userStop();
        r.tick(500);
        expect("clôture : stop attend la transcription en cours", r.server.count("stop") == 0 && r.loop.busy());
        r.tx.release();
        r.settle(30);
        expect("transcription finie : le texte part, puis stop", r.server.texts.size() == 1
                && r.server.count("stop") == 1 && r.server.calls.lastIndexOf("text") < r.server.calls.indexOf("stop"));
        Rig stuck = new Rig();
        stuck.tx.manual = true;
        stuck.startRoom();
        stuck.sentence(25);
        stuck.loop.userStop();
        for (int i = 0; i < 60 && stuck.loop.busy(); i++) {
            stuck.tick(1000);
        }
        expect("transcription bloquée : stop après 30 s tout de même", stuck.server.count("stop") == 1
                && stuck.loop.state() == State.IDLE);
        expect("transcription bloquée : comptée non transcrite", stuck.loop.untranscribed() >= 1);
        Rig late = new Rig();
        late.server.textReplies.add(ListenPorts.Reply.NETWORK);
        late.startRoom();
        late.sentence(25);
        late.loop.userStop();
        late.settle(80);
        expect("envoi en nouvel essai pendant la clôture : parti avant stop", late.server.texts.size() == 1
                && late.server.calls.lastIndexOf("text") < late.server.calls.indexOf("stop"));
    }

    private static void pings() {
        Rig r = new Rig();
        r.server.pingReplies.add(ListenPorts.Reply.NETWORK);
        r.startRoom();
        r.speak(65);
        expect("ping sans réseau : sans conséquence, l'écoute continue", r.loop.state() == State.ROOM
                && r.server.count("ping") == 2);
        Rig lost = new Rig();
        lost.server.pingReplies.add(reply(404, "error", "inconnue"));
        lost.startRoom();
        lost.speak(31);
        expect("ping 404 : séance perdue", lost.loop.state() == State.IDLE);
    }

    /** Relecture 3a : rien d'une séance finie ne doit survivre dans le transcripteur ni dans la file. */
    private static void staleWork() {
        Rig r = new Rig();
        r.tx.strict = true;
        r.tx.manual = true;
        r.startRoom();
        r.sentence(25);
        expect("tranche en vol au moment de « tout effacer »", !r.tx.idle());
        r.loop.abort();
        expect("abandon : le calcul en cours est annulé", r.tx.idle() && r.tx.cancelled >= 1);
        r.startRoom();
        r.sentence(25);
        expect("séance suivante : sa première tranche est bien lancée", r.tx.ignored == 0 && r.tx.started.size() == 2);
        Rig l = new Rig();
        l.tx.manual = true;
        l.server.pingReplies.add(reply(403, "error", "ecoute_coupee"));
        l.startRoom();
        l.sentence(25);
        l.speak(31);
        expect("séance perdue (403) : calcul annulé", l.tx.idle());
        Rig c = new Rig();
        c.tx.manual = true;
        c.server.pingReplies.add(reply(409, "error", "fermee"));
        c.startRoom();
        c.sentence(25);
        c.speak(31);
        expect("409 avec une tranche en vol : calcul annulé", c.tx.idle());
        Rig q = new Rig();
        for (int i = 0; i < 40; i++) {
            q.server.textReplies.add(ListenPorts.Reply.NETWORK);
        }
        q.startRoom();
        q.sentence(25);
        q.sentence(25);
        q.sentence(25);
        int before = q.server.count("text");
        q.server.pingReplies.add(reply(409, "error", "fermee"));
        q.speak(31);
        q.settle(40);
        int afterClose = q.server.count("text");
        expect("409 avec des textes en file : plus aucun envoi après la clôture par le serveur",
                before >= 1 && afterClose <= before + 1 && q.loop.state() == State.IDLE);
    }

    /** 1.46 : ce que la trace durable écrit dans chaque panne (codes et nombres seulement). */
    private static void traced() {
        Rig bad = new Rig();
        bad.server.textReplies.add(reply(400, "error", "tranche invalide"));
        bad.startRoom();
        bad.sentence(25);
        expect("400 : ENVOI http=400", bad.trace.of("ENVOI").equals(Arrays.asList("ENVOI piece n=0 http=400")));
        Rig net = new Rig();
        net.server.textReplies.add(ListenPorts.Reply.NETWORK);
        net.server.textReplies.add(reply(500, "error", "interne"));
        net.startRoom();
        net.sentence(25);
        net.quiet(6);
        expect("réseau coupé, 500, puis 200 : un ENVOI par essai, avec son code", net.trace.of("ENVOI").equals(
                Arrays.asList("ENVOI piece n=0 http=0", "ENVOI piece n=0 http=500", "ENVOI piece n=0 http=200")));
        Rig lost = new Rig();
        lost.server.textReplies.add(reply(403, "error", "ecoute_coupee"));
        lost.startRoom();
        lost.sentence(25);
        expect("403 : ENVOI http=403 puis ARRET perdue (aucun stop)", lost.trace.of("ENVOI").get(0).endsWith("http=403")
                && lost.trace.of("ARRET").equals(Arrays.asList("ARRET perdue attente=0 http=-1")));
        Rig closed = new Rig();
        closed.server.pingReplies.add(reply(409, "error", "fermee"));
        closed.startRoom();
        closed.speak(31);
        closed.settle(30);
        expect("séance close par le serveur (409) : ARRET serveur, puis RESULTAT", closed.trace.of("ARRET").equals(
                Arrays.asList("ARRET serveur attente=0 http=-1")) && closed.trace.of("RESULTAT").size() == 1);
        Rig stopFail = new Rig();
        stopFail.server.stopDefault = ListenPorts.Reply.NETWORK;
        stopFail.startRoom();
        stopFail.speak(5);
        stopFail.loop.userStop();
        stopFail.settle(80);
        expect("stop sans réseau, trois essais : une ligne ARRET, à l'abandon, avec le dernier code (0)",
                stopFail.trace.of("ARRET").size() == 1 && stopFail.trace.of("ARRET").get(0).startsWith(
                        "ARRET utilisateur attente=") && stopFail.trace.of("ARRET").get(0).endsWith(" http=0"));
        Rig flaky = new Rig();
        flaky.server.stopReplies.add(ListenPorts.Reply.NETWORK);
        flaky.startRoom();
        flaky.speak(5);
        flaky.loop.userStop();
        flaky.settle(80);
        expect("stop accepté au deuxième essai : une ligne ARRET, http=202, attente d'au moins 1 s",
                flaky.trace.of("ARRET").size() == 1 && flaky.trace.of("ARRET").get(0).endsWith(" http=202")
                        && Integer.parseInt(flaky.trace.of("ARRET").get(0).replaceAll(".*attente=(\\d+).*", "$1")) >= 1000);
        Rig mic = new Rig();
        mic.startRoom();
        mic.speak(2);
        mic.env.micTaken = true;
        mic.speak(2);
        mic.settle(30);
        expect("micro pris : ARRET micro_pris", mic.trace.of("ARRET").get(0).startsWith("ARRET micro_pris "));
        Rig dead = new Rig();
        dead.server.textDefault = ListenPorts.Reply.NETWORK;
        dead.startRoom();
        dead.sentence(25);
        dead.quiet(10);
        expect("réseau coupé pour de bon : trois ENVOI http=0, puis ARRET abandon", dead.trace.of("ENVOI").equals(
                Arrays.asList("ENVOI piece n=0 http=0", "ENVOI piece n=0 http=0", "ENVOI piece n=0 http=0"))
                && dead.trace.of("ARRET").equals(Arrays.asList("ARRET abandon attente=0 http=-1")));
        Rig stuck = new Rig();
        stuck.tx.manual = true;
        stuck.startRoom();
        stuck.sentence(25);
        stuck.loop.userStop();
        for (int i = 0; i < 60 && stuck.loop.busy(); i++) {
            stuck.tick(1000);
        }
        expect("transcription bloquée : ARRET après 30 s d'attente, aucun TEXTE", stuck.trace.of("ARRET").equals(
                Arrays.asList("ARRET utilisateur attente=30000 http=202")) && stuck.trace.of("TEXTE").isEmpty());
        expect("pannes : aucune ligne de trace ne porte un texte, toutes au vocabulaire fermé", dead.logHasNoSecret()
                && stuck.logHasNoSecret() && lost.logHasNoSecret() && net.logHasNoSecret());
    }

    private static void arming() {
        Rig a = new Rig();
        a.env.parakeet = false;
        a.loop.request(ListenState.Origin.VOICE, false, true);
        expect("dictée non prête : refus, serveur non appelé", a.loop.state() == State.IDLE
                && a.server.calls.isEmpty() && a.notes.messages.size() == 1);
        Rig b = new Rig();
        b.server.startReply = ListenPorts.Reply.NETWORK;
        b.loop.request(ListenState.Origin.VOICE, false, true);
        expect("serveur injoignable : refus, rien à abandonner", b.loop.state() == State.IDLE
                && b.server.count("abort") == 0 && b.notes.messages.size() == 1);
        Rig c = new Rig();
        c.env.busy = true;
        c.loop.request(ListenState.Origin.VOICE, false, true);
        expect("Jarvis occupé : refus", c.loop.state() == State.IDLE && c.server.calls.isEmpty());
        Rig d = new Rig();
        d.server.startReply = reply(403, "error", "ecoute_coupee");
        d.loop.request(ListenState.Origin.VOICE, false, true);
        expect("start 403 : refus, aucune séance", d.loop.state() == State.IDLE && d.loop.session().isEmpty()
                && d.server.count("abort") == 0);
        Rig e = new Rig();
        e.server.startReply = reply(409, "error", "deja");
        e.loop.request(ListenState.Origin.VOICE, false, true);
        expect("start 409 deja : refus", e.loop.state() == State.IDLE && e.notes.messages.size() == 1);
        Rig f = new Rig();
        f.env.mode = 3;
        f.loop.request(ListenState.Origin.VOICE, false, true);
        expect("pièce pendant un appel : refus", f.loop.state() == State.IDLE && f.server.calls.isEmpty());
    }
}
