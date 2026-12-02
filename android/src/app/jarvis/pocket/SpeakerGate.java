package app.jarvis.pocket;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Contrôle du locuteur branché sur {@link CommandGate} (1.48, §L8). Réglage éteint, empreinte jamais apprise ou modèle absent, audio
 * absent ou trop court, calcul impossible : la commande passe (ACCEPT), et une ligne le dit. Sinon : cosinus de la
 * commande (2 s et plus) ou du mot d'éveil + commande réunis contre l'empreinte ; sous le seuil : REJECT, sauf
 * téléphone déverrouillé ET app devant (BYPASS, journal {@code ecran}). Journal : score et seuil, jamais d'audio.
 */
final class SpeakerGate implements CommandGate.Check {
    private final BooleanSupplier enabled;
    private final Supplier<SpeakerPrint> print;
    private final SpeakerEmbedder embedder;
    private final Consumer<String> log;
    /** Commandes acceptées SANS contrôle (trop courtes, calcul impossible) : un nombre, jamais un contenu. */
    private final AtomicInteger acceptedUnchecked = new AtomicInteger();

    SpeakerGate(BooleanSupplier enabled, Supplier<SpeakerPrint> print, SpeakerEmbedder embedder, Consumer<String> log) {
        this.enabled = enabled;
        this.print = print;
        this.embedder = embedder;
        this.log = log;
    }

    /** Nombre de commandes acceptées sans contrôle depuis la création (pannes de calcul et commandes trop courtes). */
    int acceptedUnchecked() {
        return acceptedUnchecked.get();
    }

    @Override
    public CommandGate.Verdict check(short[] wakePcm, short[] commandPcm, boolean unlockedForeground) {
        if (!enabled.getAsBoolean()) {
            return CommandGate.Verdict.ACCEPT;
        }
        SpeakerPrint expected = print.get();
        if (expected == null) {
            // Contrôle allumé mais empreinte illisible (modèle changé) : jamais d'ouverture en silence.
            log.accept("locuteur : empreinte à réapprendre, commande "
                    + (unlockedForeground ? "acceptée par l'écran" : "refusée"));
            return unlockedForeground ? CommandGate.Verdict.BYPASS : CommandGate.Verdict.REJECT;
        }
        int commandSamples = commandPcm == null ? 0 : commandPcm.length;
        SpeakerDecision.Segment segment = SpeakerDecision.segment(commandSamples);
        short[] pcm = segment == SpeakerDecision.Segment.COMMANDE ? commandPcm : SpeakerDecision.join(wakePcm, commandPcm);
        long ms = SpeakerDecision.ms(pcm.length);
        if (ms < SpeakerDecision.JUDGE_MIN_MS) {
            log.accept("locuteur : segment " + segment.label + " " + ms + " ms, trop court : commande acceptée (sans contrôle n° "
                    + acceptedUnchecked.incrementAndGet() + ")");
            return CommandGate.Verdict.ACCEPT;
        }
        float[] embedding = embedder.embed(pcm);
        if (embedding == null || embedding.length != expected.dim) {
            log.accept("locuteur : contrôle indisponible (calcul impossible), commande acceptée (sans contrôle n° "
                    + acceptedUnchecked.incrementAndGet() + ")");
            return CommandGate.Verdict.ACCEPT;
        }
        double score = SpeakerDecision.cosine(embedding, expected.mean);
        if (segment == SpeakerDecision.Segment.REUNION) {
            double commandScore = commandAlone(wakePcm, commandPcm, expected);
            SpeakerDecision.Outcome outcome = SpeakerDecision.decideReunion(score, commandScore, expected.threshold,
                    unlockedForeground);
            log.accept(SpeakerDecision.logLineReunion(score, commandScore, expected.threshold, ms, outcome));
            return outcome.verdict;
        }
        SpeakerDecision.Outcome outcome = SpeakerDecision.decide(score, expected.threshold, unlockedForeground);
        log.accept(SpeakerDecision.logLine(score, expected.threshold, segment, ms, outcome));
        return outcome.verdict;
    }

    /**
     * Cosinus de la commande SEULE quand elle suit un mot d'éveil et dure assez pour être jugée ; NaN sinon (pas de mot
     * d'éveil : la réunion est déjà la commande seule ; trop courte ; calcul impossible).
     */
    private double commandAlone(short[] wakePcm, short[] commandPcm, SpeakerPrint expected) {
        if (wakePcm == null || wakePcm.length == 0 || commandPcm == null
                || SpeakerDecision.ms(commandPcm.length) < SpeakerDecision.JUDGE_MIN_MS) {
            return Double.NaN;
        }
        float[] e = embedder.embed(commandPcm);
        return e == null || e.length != expected.dim ? Double.NaN : SpeakerDecision.cosine(e, expected.mean);
    }
}
