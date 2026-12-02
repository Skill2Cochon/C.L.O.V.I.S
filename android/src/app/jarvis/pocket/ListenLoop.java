package app.jarvis.pocket;

import java.util.Arrays;

import app.jarvis.pocket.ListenState.CloseReason;
import app.jarvis.pocket.ListenState.Origin;
import app.jarvis.pocket.ListenState.Transition;

/**
 * Boucle d'écoute muette (1.36, lot 3a) : orchestration d'une séance, en Java pur, derrière les interfaces de
 * {@link ListenPorts}. NON BRANCHÉE (lot 3b). Aucun fil caché : le pilote appelle {@link #step} par bloc audio de 80 ms
 * (ou {@link #pump}) et {@link #tick} quand il n'a pas d'audio (attentes, clôture). Chaque appel fait au plus une requête
 * serveur d'envoi et une de ping. Journal : nombres, types et causes, jamais un mot entendu ; aucun message d'erreur.
 */
final class ListenLoop extends ListenBase {
    static final long CHECK_MS = 500L;
    static final String MSG_LOST = UiText.t("listen_lost", "L'écoute a été interrompue : rien n'a été gardé.");
    static final String MSG_ABANDON = UiText.t("listen_abandon", "Le serveur ne répond plus : l'écoute est abandonnée, rien n'a été gardé.");
    static final String MSG_STOP_FAILED = UiText.t("listen_stop_failed", "L'écoute n'a pas pu être terminée : rien n'a été gardé.");
    static final String MSG_NO_ANALYSIS = UiText.t("listen_no_analysis", "L'analyse n'est pas arrivée : rien n'a été gardé.");

    ListenLoop(ListenPorts.Server server, ListenPorts.Transcriber transcriber, ListenPorts.Env env,
            ListenPorts.Notifier notes, ListenPorts.Log log) {
        super(server, transcriber, env, notes, log);
    }

    /** Réglage {@code mute_listen} : coupé en pleine écoute, on clôt ; la séance finie mène à OFF. */
    void setEnabled(boolean enabled) {
        Transition t = state.setEnabled(enabled);
        state = t.state;
        if (!enabled && phase == Phase.LISTENING && state.state() == ListenState.State.CLOSING) {
            beginFinishing(CloseReason.USER);
        } else if (state.state() == ListenState.State.CANCELLED && phase == Phase.NONE) {
            state = state.finish().state;
        }
    }

    // ------------------------------------------------------------------ audio

    /** Lit un bloc et le traite. Faux si le micro est perdu (la séance se clôt alors comme « micro pris »). */
    boolean pump(ListenPorts.AudioSource source) {
        if (!wantsAudio()) {
            return false;
        }
        if (!source.read(block)) {
            log.line("écoute : lecture du micro impossible");
            beginFinishing(CloseReason.MIC_TAKEN);
            return false;
        }
        step(block);
        return true;
    }

    /** Un bloc d'audio de 80 ms. Sans effet sur l'audio hors écoute, mais continue de servir la clôture. */
    void step(short[] audio) {
        long now = env.nowMs();
        if (wantsAudio()) {
            checks(now);
        }
        if (wantsAudio()) {
            append(audio);
            SliceCutter.Step s = cutter.push(rmsOf(audio));
            cutter = s.next;
            if (s.voiced) {
                lastSpeechMs = now;
            }
            if (s.cut != null) {
                cutOut(s.cut);
            }
        }
        service(now);
    }

    /** Pas d'audio : attentes de la proposition ou de la confirmation, minuteries, clôture. */
    void tick() {
        long now = env.nowMs();
        waiting(now);
        if (wantsAudio()) {
            checks(now);
        }
        service(now);
    }

    private void waiting(long now) {
        ListenState.State s = state.state();
        if (s != ListenState.State.OFFERED && s != ListenState.State.CONFIRM) {
            return;
        }
        Transition t = state.audioModeChanged(env.audioMode());
        if (t.accepted()) {
            state = t.state;
        } else if (s == ListenState.State.CONFIRM) {
            Transition e = state.expire(now - confirmSinceMs);
            if (e.accepted()) {
                state = e.state;
            }
        }
    }

    // ------------------------------------------------------------------ contrôles de l'environnement

    private void checks(long now) {
        if (now - lastCheckMs < CHECK_MS) {
            return;
        }
        lastCheckMs = now;
        if (env.micTaken()) {
            beginFinishing(CloseReason.MIC_TAKEN);
            return;
        }
        int mode = env.audioMode();
        Transition t = state.audioModeChanged(mode);
        if (t.accepted()) {
            state = t.state;
            beginFinishing(CloseReason.AUDIO_MODE);
            return;
        }
        if (state.state() == ListenState.State.ROOM && env.roomBlocked()) {
            beginFinishing(CloseReason.AUDIO_MODE);       // un avis d'appel apparaît : la pièce se ferme
            return;
        }
        if (state.state() == ListenState.State.CALL && !ListenRules.isCallMode(mode)) {
            beginFinishing(CloseReason.AUDIO_MODE);
            return;
        }
        CallRoute.Output output = env.output();
        CallRoute.Decision d = route.decide(output, wasCall);
        route = d.next;
        if (wasCall && output != tracedOutput) {
            tracedOutput = output;
            trace.route(output, d.hearing);
        }
        if (d.showHint) {
            notes.hint(CallRoute.HINT_TEXT);
        }
        SliceCutter.Step st = cutter.withRoute(d.label, wasCall ? d.hearing : null);
        cutter = st.next;
        if (st.cut != null) {
            cutOut(st.cut);
        }
        CloseReason why = ListenRules.autoClose(now - startMs, now - lastSpeechMs, env.maxMin(), env.silenceMin(),
                env.batteryPct(), env.charging(), env.thermalStatus(), env.notificationVisible());
        if (why != null) {
            beginFinishing(why);
        }
    }

    private void pollTranscriber() {
        if (!acceptText) {
            transcriber.poll();
            return;
        }
        if (!queue.busy()) {
            return;
        }
        ListenPorts.Done done = transcriber.poll();
        if (done == null) {
            return;
        }
        ListenPorts.Slice s = done.slice;
        long computeMs = Math.max(0L, env.nowMs() - txStartMs);      // lu avant de lancer le calcul suivant
        ListenTrace.Source source = ListenTrace.Source.of(s.label);
        SliceQueue.Result<ListenPorts.Slice> r = done.ok ? queue.done() : queue.failed();
        queue = r.queue;
        if (r.start != null) {
            startTranscription(r.start);
        }
        if (!done.ok) {
            trace.texte(ListenTrace.Text.ECHEC, source, s.seq, computeMs, 0);
            log.line("écoute : transcription en échec");
            return;
        }
        if (ListenPhrase.isStop(done.text)) {
            trace.texte(ListenTrace.Text.PHRASE_ARRET, source, s.seq, computeMs, 0);
            log.line("écoute : phrase d'arrêt reconnue");
            beginFinishing(CloseReason.USER);
            return;
        }
        if (!ListenRules.sendable(done.text)) {
            trace.texte(ListenTrace.Text.VIDE, source, s.seq, computeMs, 0);     // 0 caractère : écrit, plus muet
            return;
        }
        String clipped = ListenRules.clip(done.text);
        trace.texte(ListenTrace.Text.OK, source, s.seq, computeMs, clipped.length());   // la longueur, jamais le texte
        if (!sender.offer(new ListenSender.Out(s.label, s.seq, s.tMs, s.hearing, clipped))) {
            trace.envoi(source, s.seq, -1);
            log.line("écoute : envoi perdu (file pleine)");
        }
    }

    // ------------------------------------------------------------------ service : ping, envoi, clôture

    private void service(long now) {
        if (phase == Phase.NONE) {
            return;
        }
        if (phase == Phase.LISTENING && now - lastPingMs >= ListenTuning.PING_INTERVAL_MS) {
            lastPingMs = now;
            ping();
        }
        if (phase == Phase.NONE) {
            return;
        }
        pollTranscriber();
        sent(sender.pump(server, session, now));
        if (phase == Phase.FINISHING) {
            finishing(now);
        }
    }

    private void ping() {
        int status = server.ping(session).status;
        if (status == 403 || status == 404) {
            log.line("écoute : ping statut " + status);
            traceStop(ListenTrace.Stop.PERDUE);
            lose(MSG_LOST);
        } else if (status == 409) {
            serverClosed();
        } else if (status != 200) {
            log.line("écoute : ping sans réponse (" + status + ")");
        }
    }

    private void sent(ListenSender.Kind kind) {
        switch (kind) {
            case SENT:
                sentTotal++;
                sentMixed += CallRoute.LABEL_MIXED.equals(sender.last().source) ? 1 : 0;
                sentSelf += CallRoute.LABEL_SELF.equals(sender.last().source) ? 1 : 0;
                log.line("écoute : tranche envoyée (" + sender.last().source + " n° " + sender.last().seq + ", "
                        + sender.last().text.length() + " caractères)");
                break;
            case DROPPED:
                rejected++;
                log.line("écoute : tranche refusée par le serveur (400)");
                break;
            case LOST:
                log.line("écoute : séance perdue (403 ou 404)");
                traceStop(ListenTrace.Stop.PERDUE);
                lose(MSG_LOST);
                break;
            case CLOSED:
                serverClosed();
                break;
            case ABANDON:
                log.line("écoute : envoi abandonné après des essais");
                traceStop(ListenTrace.Stop.ABANDON);
                server.abort();
                lose(MSG_ABANDON);
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ clôture

    /** Arrêt voulu par l'utilisateur (bouton, notification). */
    void userStop() {
        beginFinishing(CloseReason.USER);
    }

    /** Fenêtre de phrase d'arrêt (lot 3b) : un texte court entendu après le mot d'éveil. Égalité stricte. */
    void heardStopCandidate(String text) {
        if (phase == Phase.LISTENING && ListenPhrase.isStop(text)) {
            log.line("écoute : phrase d'arrêt reconnue");
            beginFinishing(CloseReason.USER);
        }
    }

    private void beginFinishing(CloseReason reason) {
        if (phase != Phase.LISTENING) {
            return;
        }
        if (state.isListening()) {
            state = state.close(reason).state;
        }
        log.line("écoute : arrêt (" + reason.name() + ")");
        stopCause = ListenTrace.Stop.of(reason);
        stopSinceMs = env.nowMs();
        SliceCutter.Cut rest = cutter.flush();
        if (rest != null) {
            cutOut(rest);
        }
        phase = Phase.FINISHING;
        finish = new ListenFinish(session, env.nowMs(), false);
    }

    /** Le serveur a clos la séance (durée maximale) : rien de plus à envoyer, lire le résultat. */
    private void serverClosed() {
        if (phase == Phase.NONE) {
            return;
        }
        log.line("écoute : séance close par le serveur");
        traceStop(ListenTrace.Stop.SERVEUR);
        if (state.isListening()) {
            state = state.close(CloseReason.MAX_DURATION).state;
        }
        sender.clear();
        queue = SliceQueue.empty();
        transcriber.cancel();
        acceptText = false;
        phase = Phase.FINISHING;
        finish = new ListenFinish(session, env.nowMs(), true);
    }

    private void finishing(long now) {
        boolean drained = !queue.busy() && queue.pending() == 0 && sender.isEmpty();
        ListenFinish.Status status = finish.tick(server, now, drained);
        if (finish.forcedDrain() && !forcedCounted) {
            forcedCounted = true;
            forcedLost += (queue.busy() ? 1 : 0) + queue.pending() + sender.size();
            sender.clear();
            acceptText = false;
        }
        switch (status.kind) {
            case RESULT:
                String note = !status.result.callNote.isEmpty() ? status.result.callNote
                        : wasCall ? CallRoute.endNote(sentMixed, sentSelf) : null;
                notes.result(status.result, note);
                trace.resultat(status.result.proposals.size(), ListenTrace.Message.of(status.result.message));
                log.line("écoute : résultat reçu (" + status.result.proposals.size() + " propositions, "
                        + sentTotal + " tranches, " + untranscribed() + " non transcrites)");
                closeNormally();
                break;
            case CANCEL:
                log.line("écoute : stop en échec");
                traceStop(stopCause);
                server.abort();
                lose(MSG_STOP_FAILED);
                break;
            case TIMEOUT:
            case GONE:
                log.line("écoute : résultat absent (" + status.kind.name() + ")");
                if (status.kind == ListenFinish.Kind.TIMEOUT) {
                    server.abort();
                }
                notes.message(MSG_NO_ANALYSIS);
                closeNormally();
                break;
            default:
                break;
        }
    }

    private void closeNormally() {
        state = state.closed().state;
        end();
    }

    /** Séance perdue ou annulée : rien n'est analysé. */
    private void lose(String message) {
        state = state.cancel().state;
        if (state.state() == ListenState.State.CANCELLED) {
            state = state.finish().state;
        }
        end();
        if (message != null) {
            notes.message(message);
        }
    }

    /** Annulation voulue (« tout effacer ») : le serveur oublie la séance. */
    void abort() {
        if (!state.isActive()) {
            return;
        }
        server.abort();
        log.line("écoute : abandon demandé");
        traceStop(ListenTrace.Stop.ABANDON);
        lose(null);
    }

    private void end() {
        if (wasCall) {
            route = route.callEnded();
        }
        phase = Phase.NONE;
        session = "";
        cutter = null;
        buffer = null;
        buffered = 0;
        queue = SliceQueue.empty();
        sender.clear();
        transcriber.cancel();
        finish = null;
    }
}
