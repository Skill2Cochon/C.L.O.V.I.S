package app.jarvis.pocket;

import app.jarvis.pocket.ListenFakes.Rig;
import app.jarvis.pocket.ListenState.Origin;
import app.jarvis.pocket.ListenState.State;

import java.util.Arrays;
import java.util.function.LongPredicate;

/**
 * Banc PC de {@link ListenLoop}, volet « flux » : entrée, découpe, envoi, phrase d'arrêt, file, appels, changement de
 * sortie, arrêts automatiques, vie privée. Les cas d'erreur du serveur et du réseau sont dans ListenLoopFaultCheck.
 */
public final class ListenLoopCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        entering();
        room();
        slices();
        stopPhrase();
        calls();
        callQueue();
        measuredCall();
        callStarts();
        route();
        automatic();
        privacy();
        System.out.println(failures == 0 ? "ListenLoopCheck OK (" + cases + " cas)"
                : "ListenLoopCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-72s %s%n", label, ok ? "OK" : "ECHEC");
    }

    private static void entering() {
        Rig r = new Rig();
        expect("au repos : IDLE, aucun audio voulu", r.loop.state() == State.IDLE && !r.loop.wantsAudio());
        r.loop.request(Origin.BUTTON, false, true);
        expect("bouton : CONFIRM, serveur non appelé", r.loop.state() == State.CONFIRM && r.server.calls.isEmpty());
        r.loop.confirmRoom(true);
        expect("« j'ai prévenu » : ROOM, une séance ouverte", r.loop.state() == State.ROOM && r.loop.wantsAudio()
                && r.server.count("start") == 1 && "s1".equals(r.loop.session()));
        expect("deuxième demande refusée (deja)", !r.loop.request(Origin.BUTTON, false, true).accepted());
        Rig no = new Rig();
        no.loop.request(Origin.BUTTON, false, true);
        no.loop.confirmRoom(false);
        expect("confirmation refusée : IDLE sans séance", no.loop.state() == State.IDLE && no.server.calls.isEmpty());
        Rig timeout = new Rig();
        timeout.loop.request(Origin.BUTTON, false, true);
        timeout.tick(61000);
        expect("CONFIRM expire après 60 s", timeout.loop.state() == State.IDLE);
        Rig voice = new Rig();
        voice.loop.request(Origin.VOICE, false, true);
        expect("voix permise : ROOM directement", voice.loop.state() == State.ROOM);
        Rig voiceOff = new Rig();
        expect("voix coupée : refus", !voiceOff.loop.request(Origin.VOICE, false, false).accepted()
                && voiceOff.loop.state() == State.IDLE);
        Rig offered = new Rig();
        offered.env.mode = 3;
        offered.loop.offer(true);
        offered.env.mode = 0;
        offered.tick(100);
        expect("proposition d'appel : le retour au mode normal l'annule", offered.loop.state() == State.IDLE);
        Rig decline = new Rig();
        decline.env.mode = 3;
        decline.loop.offer(true);
        decline.loop.declineOffer();
        expect("« Non » à la proposition : IDLE", decline.loop.state() == State.IDLE);
    }

    private static void room() {
        Rig r = new Rig();
        r.startRoom();
        r.sentence(25);
        expect("tranche de pièce envoyée", r.server.texts.size() == 1 && "piece".equals(r.server.texts.get(0).source));
        expect("pièce : pas de hearing, seq 0", r.server.texts.get(0).hearing == null && r.server.texts.get(0).seq == 0);
        r.sentence(25);
        expect("seq croissant par source", r.server.texts.size() == 2 && r.server.texts.get(1).seq == 1);
        r.speak(25);
        r.loop.userStop();
        r.settle(30);
        expect("arrêt utilisateur : stop puis résultat, séance close", r.server.count("stop") == 1
                && r.server.count("result") >= 1 && r.loop.state() == State.IDLE && !r.loop.busy());
        expect("résultat montré une fois", r.notes.results.size() == 1 && "Résumé".equals(r.notes.results.get(0).summary));
        expect("tranche partielle vidée à la clôture", r.server.texts.size() == 3);
        expect("les textes partent dans l'ordre, stop après le dernier", r.server.calls.lastIndexOf("text")
                < r.server.calls.indexOf("stop"));
        Rig clip = new Rig();
        clip.tx.fixed = new String(new char[5000]).replace('\0', 'a');
        clip.startRoom();
        clip.sentence(25);
        expect("texte borné à 4 000 caractères", clip.server.texts.size() == 1
                && clip.server.texts.get(0).text.length() == ListenTuning.MAX_TEXT_CHARS);
        Rig blank = new Rig();
        blank.tx.fixed = "   ";
        blank.startRoom();
        blank.sentence(25);
        expect("texte vide jamais envoyé", blank.server.texts.isEmpty() && blank.server.count("text") == 0);
        Rig ping = new Rig();
        ping.startRoom();
        ping.speak(65);
        expect("ping toutes les 30 s", ping.server.count("ping") == 2);
    }

    private static void slices() {
        Rig brief = new Rig();
        brief.startRoom();
        brief.feed(2000, 6);
        brief.quiet(25);
        expect("tranche de moins de 1 s de parole : jetée, jamais transcrite", brief.tx.started.isEmpty()
                && brief.server.texts.isEmpty());
        Rig full = new Rig();
        full.tx.manual = true;
        full.startRoom();
        full.sentence(25);
        full.sentence(25);
        full.sentence(25);
        expect("file : une en calcul, une en attente", full.tx.started.size() == 1 && full.loop.pendingSlices() == 1);
        expect("file pleine : la suivante jetée et comptée", full.loop.untranscribed() == 1);
        full.tx.release();
        full.tick(100);
        full.tick(100);
        expect("la tranche en attente démarre après la première", full.tx.started.size() == 2);
        Rig fail = new Rig();
        fail.tx.fail = true;
        fail.startRoom();
        fail.sentence(25);
        expect("transcription en échec : comptée, rien envoyé, l'écoute continue", fail.loop.untranscribed() == 1
                && fail.server.texts.isEmpty() && fail.loop.state() == State.ROOM);
    }

    private static void stopPhrase() {
        Rig r = new Rig();
        r.tx.fixed = "Arrête l'écoute";
        r.startRoom();
        r.sentence(25);
        r.settle(30);
        expect("phrase d'arrêt : l'écoute se clôt", r.server.count("stop") == 1 && r.loop.state() == State.IDLE);
        expect("phrase d'arrêt : jamais envoyée au serveur", r.server.texts.isEmpty());
        Rig named = new Rig();
        named.startRoom();
        named.loop.heardStopCandidate("Jarvis, stop");
        named.settle(30);
        expect("fenêtre de phrase d'arrêt (3b) : « Jarvis stop » clôt", named.server.count("stop") == 1);
        Rig other = new Rig();
        other.startRoom();
        other.loop.heardStopCandidate("on arrête l'écoute demain");
        expect("phrase voisine : ne clôt pas (égalité stricte)", other.loop.state() == State.ROOM);
    }

    private static void calls() {
        Rig speaker = new Rig();
        speaker.startCall();
        expect("appel : état CALL", speaker.loop.state() == State.CALL && speaker.server.count("start") == 1);
        speaker.sentence(8);
        expect("haut-parleur : appel_mixte / both", speaker.server.texts.size() == 1
                && "appel_mixte".equals(speaker.server.texts.get(0).source)
                && "both".equals(speaker.server.texts.get(0).hearing));
        expect("haut-parleur : aucune aide", speaker.notes.hints.isEmpty());
        Rig ear = new Rig();
        ear.env.out = CallRoute.Output.EARPIECE;
        ear.startCall();
        expect("écouteur : l'aide dès le début, une fois", ear.notes.hints.size() == 1
                && ear.notes.hints.get(0).startsWith("Je n'entends que toi"));
        ear.sentence(8);
        ear.sentence(8);
        expect("écouteur : appel_vous / self_likely", ear.server.texts.size() == 2
                && "appel_vous".equals(ear.server.texts.get(0).source)
                && "self_likely".equals(ear.server.texts.get(0).hearing));
        expect("aide jamais répétée dans l'appel", ear.notes.hints.size() == 1);
        ear.env.mode = 0;
        ear.feed(10, 10);
        ear.settle(30);
        expect("fin de l'appel (mode normal) : clôture, stop, résultat", ear.server.count("stop") == 1
                && ear.loop.state() == State.IDLE && ear.notes.results.size() == 1);
        expect("carte de fin : « que ta voix » (seulement appel_vous)", ear.notes.callNotes.get(0) != null
                && ear.notes.callNotes.get(0).startsWith("Je n'ai entendu que ta voix"));
        ear.startCall();
        expect("nouvel appel : l'aide revient", ear.notes.hints.size() == 2);
        Rig mixed = new Rig();
        mixed.startCall();
        mixed.sentence(8);
        mixed.env.mode = 0;
        mixed.feed(10, 10);
        mixed.settle(30);
        expect("appel mixte : pas de note « que ta voix »", mixed.notes.callNotes.size() == 1
                && mixed.notes.callNotes.get(0) == null);
        Rig serverNote = new Rig();
        serverNote.server.resultDefault = ListenFakes.done("R", "Note du serveur");
        serverNote.startCall();
        serverNote.sentence(8);
        serverNote.loop.userStop();
        serverNote.settle(30);
        expect("la note du serveur prime", "Note du serveur".equals(serverNote.notes.callNotes.get(0)));
        Rig ringing = new Rig();
        ringing.startCall();
        ringing.sentence(8);
        ringing.env.mode = 1;
        ringing.feed(10, 10);
        ringing.settle(30);
        expect("mode audio 1 pendant CALL : clôture", ringing.server.count("stop") == 1
                && ringing.loop.state() == State.IDLE);
        Rig unsafe = new Rig();
        unsafe.env.packageSafe = false;
        unsafe.env.mode = 3;
        unsafe.loop.offer(true);
        unsafe.loop.request(Origin.OFFER_CONFIRM, true, true);
        expect("appli d'appel non sûre : refus avant tout appel au serveur", unsafe.loop.state() == State.IDLE
                && unsafe.server.calls.isEmpty() && !unsafe.notes.messages.isEmpty());
        Rig late = new Rig();
        late.server.onStart = () -> late.env.notification = false;
        late.loop.request(Origin.VOICE, false, true);
        expect("séance ouverte puis refus à l'armement : abort serveur", late.loop.state() == State.IDLE
                && late.server.count("start") == 1 && late.server.count("abort") == 1
                && !late.notes.messages.isEmpty());
    }

    /** 1.46, plan 2.1 c : en appel la queue est calculée dès 240 ms de parole ; la pièce et le plafond ne changent pas. */
    private static void callQueue() {
        Rig tail = new Rig();
        tail.startCall();
        tail.sentence(8);
        tail.feed(2000, 3);
        tail.loop.userStop();
        tail.settle(30);
        expect("appel, arrêt avec 240 ms de parole : la queue est calculée et envoyée", tail.server.texts.size() == 2
                && tail.server.texts.get(1).seq == 1 && tail.tx.started.get(1).durationMs == 6 * 80);
        expect("appel : le texte de la queue part avant le stop (ordre inchangé)", tail.server.count("stop") == 1
                && tail.server.calls.lastIndexOf("text") < tail.server.calls.indexOf("stop"));
        Rig tiny = new Rig();
        tiny.startCall();
        tiny.sentence(8);
        tiny.feed(2000, 2);
        tiny.loop.userStop();
        tiny.settle(30);
        expect("appel, arrêt avec 160 ms de parole : jetée, jamais transcrite", tiny.server.texts.size() == 1
                && tiny.tx.started.size() == 1 && tiny.log.contains("tranche jetée (flush, parole 160 ms)"));
        Rig room = new Rig();
        room.startRoom();
        room.feed(2000, 6);
        room.loop.userStop();
        room.settle(30);
        expect("pièce, arrêt avec 480 ms de parole : jetée comme avant (la règle ne vaut qu'en appel)",
                room.tx.started.isEmpty() && room.server.texts.isEmpty() && room.server.count("stop") == 1);
        Rig roomPause = new Rig();
        roomPause.startRoom();
        roomPause.feed(2000, 6);
        roomPause.quiet(25);
        roomPause.sentence(25);
        expect("pièce, 480 ms de parole puis du calme : la coupe « pause » à 20 s jette toujours (inchangé)",
                roomPause.log.contains("tranche jetée (pause, parole 480 ms)") && roomPause.tx.started.size() == 1
                        && roomPause.tx.started.get(0).tMs == 20000);
        Rig hold = new Rig();
        hold.startCall();
        hold.feed(2000, 6);
        hold.quiet(60);
        expect("appel, 480 ms de parole puis 60 s de calme : coupée après 20 s de calme, jetée, jamais calculée",
                hold.tx.started.isEmpty() && hold.log.contains("tranche jetée (pause, parole 480 ms)")
                        && !hold.log.contains("tranche jetée (max") && hold.trace.of("TRANCHE").get(0).equals(
                        "TRANCHE pause source=appel_mixte n=-1 duree=20480 parole=480 niveau=2000 sort=jetee"));
        hold.loop.userStop();
        hold.settle(30);
        expect("appel, arrêt après ce calme : rien à calculer avant le stop (avant : 59 s de son gardées)",
                hold.tx.started.isEmpty() && hold.server.texts.isEmpty() && hold.server.count("stop") == 1);
        Rig lateTalk = new Rig();
        lateTalk.startCall();
        lateTalk.quiet(55);
        lateTalk.sentence(10);
        expect("appel, 55 s de silence puis une phrase de 10 s : UNE tranche calculée, partie à +40 s (pas de coupe à 60 s)",
                lateTalk.tx.started.size() == 1 && lateTalk.tx.started.get(0).tMs == 40000
                        && lateTalk.tx.started.get(0).durationMs == (187 + 125 + 9) * 80
                        && lateTalk.server.texts.size() == 1 && !lateTalk.log.contains("tranche jetée (max"));
        Rig late = new Rig();
        late.startCall();
        late.feed(2000, 6);
        late.quiet(10);
        late.feed(2000, 8);
        late.feed(10, 12);
        expect("appel, parole en deux temps : une seule tranche, qui porte le début (avant : 10 s jetées)",
                late.tx.started.size() == 1 && late.tx.started.get(0).tMs == 0
                        && late.tx.started.get(0).durationMs == (6 + 125 + 8 + 9) * 80 && late.server.texts.size() == 1);
    }

    private static final long SPEAKER_ON = 740;
    private static final long CALL_ACTIVE = 8420;
    private static final long CALL_END = 26670;
    private static final int STRONG = 2000;
    private static final int WEAK = 250;

    /** Niveau du micro pendant un appel (scénario) : seule la queue (après +15,9 s) est une hypothèse, donnée par le scénario. */
    private static int levelAt(long t, LongPredicate strongInTail) {
        if (t < 2300) {
            return 30;
        }
        if (t < CALL_ACTIVE) {
            return (t - 2300) % 4000 < 1000 ? 3000 : 30;      // sonnerie : 1 s de tonalité, 3 s de calme
        }
        if (t < 15000) {
            return STRONG;                                     // début de l'appel
        }
        if (t < 15900 || t >= CALL_END) {
            return 30;
        }
        return strongInTail.test(t) ? STRONG : WEAK;           // la queue : voix de l'autre sous le plancher de 350
    }

    /** Rejoue un appel mesuré (scénario) dans la vraie boucle (heures en ms depuis l'ouverture de la séance). */
    private static Rig replay(LongPredicate strongInTail) {
        Rig r = new Rig();
        r.tx.strict = true;
        r.env.mode = 2;
        r.env.out = CallRoute.Output.EARPIECE;
        ListenCallStart.run(r.loop, false, Origin.CALL_AUTO);
        long base = r.env.now;
        r.env.now += 500;
        short[] block = new short[ListenTuning.BLOCK_SAMPLES];
        while (r.loop.busy() && r.env.now - base < 120000) {
            r.env.now += ListenTuning.BLOCK_MS;
            long t = r.env.now - base;
            r.env.out = t >= SPEAKER_ON && t < CALL_END + 200 ? CallRoute.Output.SPEAKER : CallRoute.Output.EARPIECE;
            r.env.mode = t >= CALL_END + 1900 ? 0 : 2;
            if (r.loop.wantsAudio()) {
                Arrays.fill(block, (short) levelAt(t, strongInTail));
                r.loop.step(block);
            } else {
                r.loop.tick();
            }
        }
        return r;
    }

    private static int strongBlocks(ListenPorts.Slice s) {
        int n = 0;
        for (int i = 0; i < s.pcm.length; i += ListenTuning.BLOCK_SAMPLES) {
            n += s.pcm[i] == STRONG ? 1 : 0;
        }
        return n;
    }

    /**
     * 1.46 : les scénarios B1, B2, B3 du banc de vérification d146 (queue = voix de l'autre à 250, sous le plancher, et
     * un peu de voix forte). Avant : de +15,7 à +21,7 s jeté par une coupe « pause », le reste jeté à l'arrêt. Attendu :
     * la queue part au calcul en une tranche, et son texte arrive au serveur avant le stop.
     */
    private static void measuredCall() {
        Object[][] scenarios = {
            {"B1 (0,8 s de voix forte à +24,6 s)", (LongPredicate) t -> t >= 24600 && t < 25400, 10, 11120, CALL_END},
            {"B2 (0,8 s de voix forte à +18,0 s)", (LongPredicate) t -> t >= 18000 && t < 18800, 10, 11120, CALL_END},
            {"B3 (0,8 s à +18,0 s et 0,32 s à +25,0 s)", (LongPredicate) t -> (t >= 18000 && t < 18800)
                    || (t >= 25000 && t < 25320), 14, 10320, 26020L},
        };
        for (Object[] sc : scenarios) {
            Rig r = replay((LongPredicate) sc[1]);
            int n = r.tx.started.size();
            ListenPorts.Slice tail = n == 0 ? null : r.tx.started.get(n - 1);
            expect(sc[0] + " : trois tranches calculées (sonnerie, début, queue), aucun calcul refusé",
                    n == 3 && r.tx.ignored == 0);
            expect(sc[0] + " : la queue part en une tranche, de +15,8 s au plus jusqu'à +" + sc[4] + " ms au moins",
                    tail != null && tail.tMs <= 15800 && tail.tMs + tail.durationMs >= (Long) sc[4]
                            && tail.durationMs == (Integer) sc[3]);
            expect(sc[0] + " : toute la voix forte de la queue est dans cette tranche", tail != null
                    && strongBlocks(tail) == (Integer) sc[2]);
            expect(sc[0] + " : son texte arrive au serveur, avant le stop", r.server.texts.size() == 3
                    && tail != null && r.server.texts.get(2).seq == tail.seq && r.server.count("stop") == 1
                    && r.server.calls.lastIndexOf("text") < r.server.calls.indexOf("stop"));
            expect(sc[0] + " : plus aucune tranche jetée par une coupe « pause »", !r.log.contains("tranche jetée (pause"));
        }
        Rig b3 = replay(t -> (t >= 18000 && t < 18800) || (t >= 25000 && t < 25320));
        expect("B3, limite connue : après la coupe, 800 ms sans parole comptée (voix à 250) restent jetés",
                b3.trace.of("TRANCHE").contains("TRANCHE route source=appel_mixte n=-1 duree=800 parole=0 niveau=250 sort=jetee"));
        Rig silent = replay(t -> false);
        expect("queue entièrement sous le plancher (0 ms de parole) : toujours jetée, deux tranches calculées seulement",
                silent.tx.started.size() == 2 && silent.server.texts.size() == 2 && silent.server.count("stop") == 1
                        && !silent.log.contains("tranche jetée (pause"));
    }

    /** Lot 4 : « Transcrire » et la case cochée mènent à CALL ; la pièce est fermée pendant un appel. */
    private static void callStarts() {
        for (Origin o : new Origin[] {Origin.CALL_PROMPT, Origin.CALL_AUTO}) {
            Rig r = new Rig();
            r.env.mode = 3;
            r.loop.offer(true);
            r.loop.request(o, true, false);
            expect(o + " : l'appel décroché mène à CALL, une séance ouverte", r.loop.state() == State.CALL
                    && r.server.count("start") == 1 && r.loop.state.call());
            Rig noOffer = new Rig();
            noOffer.env.mode = 3;
            noOffer.loop.request(o, true, false);
            expect(o + " : sans proposition préalable, rien n'est ouvert", noOffer.loop.state() == State.IDLE
                    && noOffer.server.calls.isEmpty());
        }
        Rig st = new Rig();
        st.env.mode = 3;
        expect("démarrage d'appel : depuis IDLE, proposition puis écoute -> OK", ListenCallStart.run(st.loop, false,
                Origin.CALL_PROMPT) == CallPrompt.Start.OK && st.loop.state() == State.CALL);
        Rig stProbe = new Rig();
        stProbe.env.mode = 3;
        expect("démarrage d'appel : une mesure de micro tient le micro -> refus", ListenCallStart.run(stProbe.loop, true,
                Origin.CALL_AUTO) == CallPrompt.Start.REFUSED && stProbe.server.calls.isEmpty());
        Rig stRoom = new Rig();
        stRoom.startRoom();
        stRoom.env.mode = 1;
        expect("démarrage d'appel : écoute de pièce en cours -> nouvel essai", ListenCallStart.run(stRoom.loop, false,
                Origin.CALL_PROMPT) == CallPrompt.Start.RETRY);
        Rig stFail = new Rig();
        stFail.env.mode = 3;
        stFail.env.parakeet = false;
        expect("démarrage d'appel : armement refusé -> REFUSED, rien d'ouvert", ListenCallStart.run(stFail.loop, false,
                Origin.CALL_AUTO) == CallPrompt.Start.REFUSED && stFail.loop.state() == State.IDLE
                && stFail.server.calls.isEmpty());
        expect("vue : écoute d'appel -> CALL", ListenCallStart.kind(new ListenView("CALL", true, 5, 0, 0, 0, 0))
                == CallPrompt.Listen.CALL);
        expect("vue : écoute de pièce -> OTHER", ListenCallStart.kind(new ListenView("ROOM", false, 5, 0, 0, 0, 0))
                == CallPrompt.Listen.OTHER);
        expect("vue : CLOSING et CANCELLED -> CLOSING", ListenCallStart.kind(new ListenView("CLOSING", true, 5, 0, 0, 0, 0))
                == CallPrompt.Listen.CLOSING && ListenCallStart.kind(new ListenView("CANCELLED", false, 0, 0, 0, 0, 0))
                == CallPrompt.Listen.CLOSING);
        expect("vue : repos -> IDLE", ListenCallStart.kind(ListenView.IDLE) == CallPrompt.Listen.IDLE);
        Rig noA11y = new Rig();
        noA11y.env.mode = 3;
        noA11y.env.packageSafe = false;
        noA11y.env.accessibility = false;
        noA11y.loop.offer(true);
        noA11y.loop.request(Origin.CALL_PROMPT, true, false);
        expect("appel sans accessibilité : refus avant tout appel au serveur", noA11y.loop.state() == State.IDLE
                && noA11y.server.calls.isEmpty() && !noA11y.notes.messages.isEmpty()
                && noA11y.notes.messages.get(0).contains("accessibilité"));
        Rig blocked = new Rig();
        blocked.env.roomBlocked = true;
        blocked.loop.request(Origin.BUTTON, false, true);
        expect("pièce refusée quand un avis d'appel est présent : aucun appel au serveur", blocked.loop.state() == State.IDLE
                && blocked.server.calls.isEmpty() && !blocked.notes.messages.isEmpty());
        Rig blockedVoice = new Rig();
        blockedVoice.env.roomBlocked = true;
        expect("pièce à la voix refusée aussi", !blockedVoice.loop.request(Origin.VOICE, false, true).accepted()
                && blockedVoice.server.calls.isEmpty());
        Rig open = new Rig();
        open.startRoom();
        open.sentence(8);
        open.env.roomBlocked = true;
        open.feed(10, 10);
        open.settle(30);
        expect("pièce en cours : un avis d'appel apparaît -> clôture", open.server.count("stop") == 1
                && open.loop.state() == State.IDLE);
        Rig armBlocked = new Rig();
        armBlocked.server.onStart = () -> armBlocked.env.roomBlocked = true;
        armBlocked.loop.request(Origin.VOICE, false, true);
        expect("pièce : avis d'appel apparu pendant l'armement -> séance abandonnée", armBlocked.loop.state() == State.IDLE
                && armBlocked.server.count("abort") == 1);
    }

    private static void route() {
        Rig r = new Rig();
        r.startCall();
        r.speak(8);
        r.env.out = CallRoute.Output.BLUETOOTH;
        r.speak(8);
        r.feed(10, 12);
        expect("changement de sortie : deux tranches", r.server.texts.size() == 2);
        expect("avant : appel_mixte / both", "appel_mixte".equals(r.server.texts.get(0).source)
                && "both".equals(r.server.texts.get(0).hearing));
        expect("après : appel_vous / self_only", "appel_vous".equals(r.server.texts.get(1).source)
                && "self_only".equals(r.server.texts.get(1).hearing));
        expect("l'aide s'affiche au changement, une fois", r.notes.hints.size() == 1);
        r.env.out = CallRoute.Output.SPEAKER;
        r.speak(8);
        r.feed(10, 12);
        expect("retour au haut-parleur : la fin sous l'ancienne sortie (320 ms de parole) part aussi (1.46)",
                r.server.texts.size() == 4 && "appel_vous".equals(r.server.texts.get(2).source)
                        && "self_only".equals(r.server.texts.get(2).hearing));
        expect("retour au haut-parleur : de nouveau appel_mixte", "appel_mixte".equals(r.server.texts.get(3).source));
        expect("seq propre à chaque source", r.server.texts.get(0).seq == 0 && r.server.texts.get(1).seq == 0
                && r.server.texts.get(2).seq == 1 && r.server.texts.get(3).seq == 1);
    }

    private static void automatic() {
        Rig mic = new Rig();
        mic.startRoom();
        mic.speak(2);
        mic.env.micTaken = true;
        mic.speak(2);
        mic.settle(30);
        expect("micro pris : clôture", mic.server.count("stop") == 1 && mic.loop.state() == State.IDLE);
        Rig read = new Rig();
        read.startRoom();
        read.speak(2);
        ListenPorts.AudioSource dead = new ListenPorts.AudioSource() {
            public boolean read(short[] block) { return false; }
            public void close() { }
        };
        expect("lecture impossible : pump rend faux", !read.loop.pump(dead));
        read.settle(30);
        expect("lecture impossible : clôture", read.server.count("stop") == 1 && read.loop.state() == State.IDLE);
        Rig battery = new Rig();
        battery.startRoom();
        battery.env.battery = 10;
        battery.speak(2);
        battery.settle(30);
        expect("batterie à 10 % : clôture", battery.server.count("stop") == 1);
        Rig charging = new Rig();
        charging.startRoom();
        charging.env.battery = 10;
        charging.env.charging = true;
        charging.speak(2);
        expect("batterie basse mais en charge : on continue", charging.loop.state() == State.ROOM);
        Rig heat = new Rig();
        heat.startRoom();
        heat.env.thermal = 3;
        heat.speak(2);
        heat.settle(30);
        expect("chaleur sévère : clôture", heat.server.count("stop") == 1);
        Rig hidden = new Rig();
        hidden.startRoom();
        hidden.env.notification = false;
        hidden.speak(2);
        hidden.settle(30);
        expect("notification masquée : clôture", hidden.server.count("stop") == 1);
        Rig silence = new Rig();
        silence.startRoom();
        silence.quiet(5 * 60 + 2);
        silence.settle(30);
        expect("5 minutes de silence : clôture", silence.server.count("stop") == 1 && silence.loop.state() == State.IDLE);
        Rig max = new Rig();
        max.env.maxMin = 1;
        max.startRoom();
        max.speak(62);
        max.settle(30);
        expect("durée maximale : clôture", max.server.count("stop") == 1);
        Rig off = new Rig();
        off.startRoom();
        off.speak(2);
        off.loop.setEnabled(false);
        off.settle(30);
        expect("réglage coupé en écoute : clôture puis OFF", off.server.count("stop") == 1
                && off.loop.state() == State.OFF);
        Rig abort = new Rig();
        abort.startRoom();
        abort.speak(2);
        abort.loop.abort();
        expect("abandon : abort serveur, pas de stop, IDLE", abort.server.count("abort") == 1
                && abort.server.count("stop") == 0 && abort.loop.state() == State.IDLE && !abort.loop.busy());
    }

    private static void privacy() {
        Rig r = new Rig();
        r.startRoom();
        r.sentence(25);
        r.sentence(25);
        r.loop.userStop();
        r.settle(30);
        expect("journal : aucun texte entendu", r.logHasNoSecret() && !r.log.lines.isEmpty());
        expect("journal : des nombres et des causes", r.log.contains("USER"));
        expect("trace durable (1.46) : des lignes, aucune ne porte le texte, toutes au vocabulaire fermé",
                r.trace.lines.size() == 9 && r.trace.of("TEXTE").size() == 2 && r.trace.of("ARRET").size() == 1);
        Rig lost = new Rig();
        lost.server.textReplies.add(ListenFakes.reply(403, "error", "ecoute_coupee"));
        lost.startRoom();
        lost.sentence(25);
        expect("séance perdue : ni journal ni message ne portent le texte", lost.logHasNoSecret());
    }
}
