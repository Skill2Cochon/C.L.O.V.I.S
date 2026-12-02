package app.jarvis.pocket;

import app.jarvis.pocket.CommandCapture.Result;

/**
 * Banc PC (java pur) de {@link CommandCapture.Result} (1.33) : « parle » entendu par la grammaire fermée impose le texte
 * final quand la dictée n'a rendu que rien ou un mot (une phrase de deux mots ou plus est gardée : défaut du 19/11) ;
 * l'audio de la capture n'est gardé que s'il tient en 6 s, et ce plafond couvre l'enchaînement réel pause de fin puis
 * plafond (simulé avec {@link PhraseEnd.Tracker}). La garde de langue est éteinte (son journal appelle {@code android.util.Log}, absent ici). Sortie 0 = tout est bon.
 */
public final class CommandCaptureCheck {
    private static int failures;

    public static void main(String[] args) {
        short[] audio = new short[] {1, 2, 3};
        Result base = new Result("anna", "", "silence", 0.0, null, "vosk dit autre chose", true, false, false, false,
                audio, false);
        Result heard = base.withParleHeard();
        expect("sans parleHeard : le texte de Parakeet reste (« anna »)", "anna".equals(base.resolved("anna", false, false).text));
        expect("withParleHeard : texte « parle »", "parle".equals(heard.text) && heard.parleHeard);
        expect("withParleHeard ne touche pas l'original", "anna".equals(base.text) && !base.parleHeard);
        expect("withParleHeard : pas vide", !heard.isEmpty() && base.withParleHeard().speech);
        expect("parleHeard : Parakeet rend un autre mot -> « parle »", "parle".equals(heard.resolved("paul", false, false).text));
        expect("parleHeard : Parakeet rend du vide -> « parle »", "parle".equals(heard.resolved("", false, false).text));
        expect("parleHeard : « Paul. » (un mot) -> « parle »", "parle".equals(heard.resolved("Paul.", false, false).text));
        expect("parleHeard : « Jarvis, parle » -> « parle »", "parle".equals(heard.resolved("Jarvis, parle", false, false).text));
        expect("parleHeard : Parakeet en échec -> « parle » (pas le secours Vosk)",
                "parle".equals(heard.resolved("", true, false).text) && !heard.resolved("", true, false).fellBack);
        Result finalResult = heard.resolved("paul", false, false);
        expect("résultat final : pas vide, parleHeard gardé, sans calcul différé",
                !finalResult.isEmpty() && finalResult.parleHeard && finalResult.decoding == null);
        expect("résultat final : secours Vosk et parole gardés", "vosk dit autre chose".equals(finalResult.backupText)
                && finalResult.speech);
        expect("l'audio est gardé par resolved", finalResult.audio == audio && base.resolved("anna", false, false).audio == audio);

        FreeTranscriber.Decoding pending = () -> "paul";
        Result deferred = new Result("", "", "silence", 0.0, pending, "vosk", true, false, false, false, audio, false);
        Result deferredHeard = deferred.withParleHeard();
        expect("calcul différé : withParleHeard garde le calcul et donne le texte « parle »",
                deferredHeard.decoding == pending && "parle".equals(deferredHeard.text) && !deferredHeard.isEmpty());
        expect("calcul différé : sans parleHeard le résultat reste vide avant le calcul", deferred.isEmpty());

        // 19/11 : la grammaire avale le mot de tête ; une dictée de deux mots ou plus n'est JAMAIS écrasée
        Result deferredLong = new Result("", "", "silence", 0.0, pending, "vosk", true, false, false, false, audio, false)
                .withParleHeard();
        for (String phrase : new String[] {"ne parle", "Jarvis, ne parle", "on parle", "je parle", "tu parles", "le chien parle",
                "parle plus fort", "Non, rien, oublie"}) {
            Result kept = deferredLong.resolved(phrase, false, false);
            expect("calcul différé, dictée « " + phrase + " » : gardée, pas de remplacement",
                    phrase.equals(kept.text) && !kept.parleHeard && !kept.isEmpty());
        }
        Result keptFailed = deferredLong.resolved("ne parle", true, false);
        expect("calcul différé en échec : jamais le texte de la dictée, donc « parle »", "parle".equals(keptFailed.text));
        for (String phrase : new String[] {"ne parle", "Jarvis, on parle", "tu parles"}) {
            Result immediate = new Result(phrase, "", "silence", 0.0, null, "vosk", true, false, false, false, audio, false);
            Result unchanged = immediate.withParleHeard();
            expect("texte déjà connu « " + phrase + " » : withParleHeard ne remplace pas",
                    phrase.equals(unchanged.text) && !unchanged.parleHeard);
        }
        Result immediateWord = new Result("Paul", "", "silence", 0.0, null, "vosk", true, false, false, false, audio, false);
        expect("texte déjà connu d'un mot : withParleHeard remplace par « parle »",
                "parle".equals(immediateWord.withParleHeard().text) && immediateWord.withParleHeard().parleHeard);
        Result immediateEmpty = new Result("", "", "silence", 0.0, null, "vosk", true, false, false, false, audio, false);
        expect("texte déjà connu et vide : withParleHeard remplace par « parle »",
                "parle".equals(immediateEmpty.withParleHeard().text));

        Result silent = new Result("", "", "aucune parole", 0.0, null, "", false, false, false, false, null, false);
        expect("capture sans parole ni texte : vide", silent.isEmpty() && silent.audio == null);
        expect("constructeurs anciens : audio null, parleHeard faux",
                new Result("a", "", "c", 0.0).audio == null && !new Result("a", "", "c", 0.0).parleHeard);

        // audio : gardé seulement si le total tient en 6 s
        expect("6 s = 96 000 échantillons", CommandCapture.PARLE_MAX_SAMPLES == 96000);
        CaptureAudio capture = new CaptureAudio(CommandCapture.PARLE_MAX_SAMPLES);
        capture.begin();
        short[] first = ramp(0, 30000);
        capture.push(first);
        short[] got = capture.audio();
        expect("30 000 échantillons : tout l'audio, dans l'ordre", got != null && java.util.Arrays.equals(got, first));

        // enchaînement réel (défaut du 19/11) : préambule de 4 blocs, bloc de 80 ms, pause de fin « debut » (2 500 ms) ou
        // « aucune parole » (4 000 ms) : l'audio doit exister, sinon la vérification est sautée sans trace
        int pre = 4 * HotwordDetector.CHUNK;
        long[] lastVoiced = {400, 720, 1000, 1180, 1500, 2000, 3000};
        expect("simulation : 3 blocs comptés donnent la règle « debut » (2 500 ms)", captureEndMs(560, 720, "parle") == 720 + 2560);
        for (long last : lastVoiced) {
            long ended = captureEndMs(last - 160, last, "parle"); // 3 blocs comptés (240 ms) : règle « debut »
            long fed = pre + ended * CommandTranscriber.SAMPLE_RATE / 1000;
            expect("voix basse finie à " + last + " ms (240 ms comptés), fin à " + ended + " ms (" + fed + " échantillons) : audio gardé",
                    ended > 0 && fed <= CommandCapture.PARLE_MAX_SAMPLES);
        }
        long silentEnd = captureEndMs(-1, -1, "");
        expect("aucune parole : fin à " + silentEnd + " ms, avec préambule encore sous le plafond",
                silentEnd == CommandCapture.COMMAND.noSpeechMs
                        && pre + silentEnd * CommandTranscriber.SAMPLE_RATE / 1000 <= CommandCapture.PARLE_MAX_SAMPLES);
        long normal = captureEndMs(400, 1500, "parle");
        expect("rappel : voix nette (1 100 ms comptées) = base de 1 100 ms (" + normal + ")", normal >= 1440 + 1100 && normal < 1440 + 1200);

        // deux captures de suite : la seconde ne garde rien de la première (remise à zéro du total)
        capture.begin();
        short[] second = ramp(100, 5100);
        capture.push(second);
        expect("seconde capture : seulement son audio", capture.fedSamples() == 5000
                && java.util.Arrays.equals(capture.audio(), second));
        capture.begin();
        capture.push(ramp(0, CommandCapture.PARLE_MAX_SAMPLES));
        expect("96 000 échantillons pile : tout l'audio", capture.audio() != null
                && capture.audio().length == CommandCapture.PARLE_MAX_SAMPLES);
        capture.push(ramp(0, 80));
        expect("96 080 échantillons (plus de 6 s) : null", capture.audio() == null);
        capture.begin();
        expect("après begin() : plus rien, tableau vide jamais null", capture.audio() != null && capture.audio().length == 0
                && capture.fedSamples() == 0);

        // 1.33 bis : début de chaque mot lu dans le JSON de Vosk (setWords), pour la règle du début de la fenêtre « parle »
        java.util.List<String> words = new java.util.ArrayList<>();
        java.util.List<Double> confs = new java.util.ArrayList<>();
        java.util.List<Double> starts = new java.util.ArrayList<>();
        CommandTranscriber.wordConfidences("{\"result\" : [{\"conf\" : 1.000000, \"end\" : 0.870000, \"start\" : 0.420000, "
                + "\"word\" : \"parle\"}], \"text\" : \"parle\"}", words, confs, starts);
        expect("JSON Vosk : mot, confiance et début lus", words.size() == 1 && "parle".equals(words.get(0)) && confs.get(0) == 1.0
                && starts.size() == 1 && Math.abs(starts.get(0) - 0.42) < 1e-9);
        words.clear();
        confs.clear();
        starts.clear();
        CommandTranscriber.wordConfidences("{\"result\" : [{\"conf\" : 0.9, \"word\" : \"jarvis\"}, "
                + "{\"conf\" : 0.8, \"end\" : 2.0, \"start\" : 1.5, \"word\" : \"parle\"}]}", words, confs, starts);
        expect("JSON sans début : NaN, les listes restent alignées", words.size() == 2 && starts.size() == 2
                && Double.isNaN(starts.get(0)) && starts.get(1) == 1.5);
        java.util.List<String> plainWords = new java.util.ArrayList<>();
        java.util.List<Double> plainConfs = new java.util.ArrayList<>();
        CommandTranscriber.wordConfidences("{\"result\" : [{\"conf\" : 1.0, \"start\" : 0.1, \"word\" : \"parle\"}]}",
                plainWords, plainConfs);
        expect("ancienne signature (sans début) inchangée", plainWords.size() == 1 && plainConfs.get(0) == 1.0);

        // 1.81 : texte lu dans un résultat avec mots (reconnaisseur libre en setWords) ; un mot « text » n'est pas la clé
        expect("textField : résultat avec mots", "quelle heure".equals(CommandTranscriber.textField("{\"result\" : [{\"conf\" : "
                + "0.9, \"end\" : 0.5, \"start\" : 0.1, \"word\" : \"quelle\"}, {\"conf\" : 0.8, \"end\" : 0.9, \"start\" : 0.6, "
                + "\"word\" : \"heure\"}], \"text\" : \"quelle heure\"}")));
        expect("textField : un mot reconnu « text » n'est pas pris pour la clé", "text de plus".equals(CommandTranscriber.textField(
                "{\"result\" : [{\"conf\" : 0.9, \"end\" : 0.5, \"start\" : 0.1, \"word\" : \"text\"}, {\"conf\" : 0.8, \"end\" : "
                        + "0.9, \"start\" : 0.6, \"word\" : \"de\"}], \"text\" : \"text de plus\"}")));
        expect("textField : texte égal à « text »", "text".equals(CommandTranscriber.textField(
                "{\"result\" : [{\"conf\" : 0.9, \"end\" : 0.5, \"start\" : 0.1, \"word\" : \"text\"}], \"text\" : \"text\"}")));
        expect("textField : sans mots (ancien format), vide, null", "bonjour".equals(CommandTranscriber.textField(
                "{\"text\" : \"bonjour\"}")) && CommandTranscriber.textField("{\"text\" : \"\"}").isEmpty()
                && CommandTranscriber.textField(null).isEmpty() && CommandTranscriber.textField("{}").isEmpty());
        expect("textField = extractField sur le format sans mots", CommandTranscriber.textField("{\"text\" : \"a b\"}")
                .equals(CommandTranscriber.extractField("{\"text\" : \"a b\"}", "\"text\"")));

        traceCases(audio);

        System.out.println(failures == 0 ? "CommandCaptureCheck OK" : "CommandCaptureCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    /**
     * Durée (ms, après le préambule) d'une capture « commande » simulée avec le vrai {@link PhraseEnd.Tracker} et le vrai
     * {@link CommandCapture#endCause} : voix de {@code voiceFrom} à {@code voiceTo} ms (voiceFrom < 0 : aucune voix), dernier
     * mot lu {@code lastWord}. Copie de la boucle de {@code CommandCapture.capture} sans micro ni moteur de texte.
     */
    private static long captureEndMs(long voiceFrom, long voiceTo, String lastWord) {
        long chunkMs = HotwordDetector.CHUNK * 1000L / CommandTranscriber.SAMPLE_RATE;
        CommandCapture.Spec spec = CommandCapture.COMMAND;
        PhraseEnd.Tracker tracker = new PhraseEnd.Tracker(PhraseEnd.DEFAULT, chunkMs);
        long elapsed = 0;
        while (elapsed < 200000) {
            elapsed += chunkMs;
            boolean voiced = voiceFrom >= 0 && elapsed >= voiceFrom && elapsed <= voiceTo;
            if (voiced) {
                tracker.onVoiced(elapsed);
            }
            if (tracker.needsSnapshot(elapsed)) {
                tracker.takeSnapshot(lastWord);
            }
            if (tracker.needsDecision(elapsed)) {
                if (!tracker.restartOnWords(elapsed, lastWord)) {
                    tracker.decide(PhraseEnd.lastWord(lastWord));
                }
            }
            if (CommandCapture.endCause(spec, spec.maxMs, tracker.speech(), elapsed, tracker.ended(elapsed)) != null) {
                return elapsed;
            }
        }
        return -1;
    }

    private static short[] ramp(int from, int to) {
        short[] out = new short[to - from];
        for (int i = 0; i < out.length; i++) {
            out[i] = (short) (from + i);
        }
        return out;
    }

    /** 1.39 : moteur retenu, décision de la garde de langue, identifiant de trace, codes des causes. */
    private static void traceCases(short[] audio) {
        String vosk = "quelle heure est il";
        Result french = new Result("quelle heure est-il", "", "silence", 0.0, null, vosk, true, false, false, false, audio, false);
        Result kept = french.resolved("quelle heure est-il", false, true);
        expect("6. engine parakeet, garde remplie (FRANCAIS)", "parakeet".equals(kept.engine) && kept.guard != null
                && kept.guard.reason == LangGuard.Reason.FRANCAIS && !kept.langSwapped);
        // 1.81 : le secours Vosk porte sa confiance moyenne (0,94 : français sûr) et la parole mesurée de la capture.
        Result english = new Result("", "", "silence", 0.0, null, vosk, true, false, false, false, audio, false, "", null, "",
                audio, 0.94, 900);
        Result swapped = english.resolved("what time is it", false, true);
        expect("6. engine vosk_garde, texte de Vosk, BASCULE", "vosk_garde".equals(swapped.engine) && vosk.equals(swapped.text)
                && swapped.langSwapped && swapped.guard.reason == LangGuard.Reason.BASCULE && swapped.guard.swap);
        Result unsure = new Result("", "", "silence", 0.0, null, vosk, true, false, false, false, audio, false, "", null, "",
                audio, 0.58, 900);
        Result heldBack = unsure.resolved("what time is it", false, true);
        expect("6. Vosk peu sûr (0,58) : texte de Parakeet gardé, raison VOSK_PEU_SUR, confiance exposée",
                "parakeet".equals(heldBack.engine) && "what time is it".equals(heldBack.text) && !heldBack.langSwapped
                        && heldBack.guard.reason == LangGuard.Reason.VOSK_PEU_SUR && heldBack.guard.voskConf == 0.58);
        expect("6. confiance absente (anciens constructeurs) : pas de bascule", new Result("", "", "silence", 0.0, null, vosk, true,
                false, false, false, audio, false).resolved("what time is it", false, true).guard.reason
                == LangGuard.Reason.VOSK_PEU_SUR);
        Result emptyParakeet = unsure.resolved("", false, true);
        expect("6. Parakeet VIDE avec parole : secours Vosk gardé quelle que soit la confiance (pas de jugement)",
                "vosk_secours".equals(emptyParakeet.engine) && vosk.equals(emptyParakeet.text) && emptyParakeet.fellBack
                        && emptyParakeet.guard == null && !emptyParakeet.langSwapped);
        expect("6. confiance et parole mesurée portées par resolved, withTraceId, withParleHeard",
                heldBack.voskConf == 0.58 && heldBack.voicedMs == 900 && unsure.withTraceId("k-1").voskConf == 0.58
                        && unsure.withTraceId("k-1").voicedMs == 900 && swapped.voicedMs == 900
                        && new Result("", "", "c", 0.0, () -> "x", vosk, true, false, false, false, audio, false, "", null, "",
                                audio, 0.9, 700).withParleHeard().voicedMs == 700);
        Result rescue = english.resolved("", true, true);
        expect("6. engine vosk_secours (Parakeet en échec), guard null", "vosk_secours".equals(rescue.engine) && rescue.fellBack
                && rescue.guard == null && vosk.equals(rescue.text));
        Result noBackup = new Result("", "", "silence", 0.0, null, "", true, false, false, false, audio, false).resolved("", true, true);
        expect("6. rien à rendre : engine aucun", "aucun".equals(noBackup.engine) && noBackup.guard == null);

        Result blank = new Result("", "", "silence", 0.0, null, "  ", true, false, false, false, audio, false)
                .resolved("what time is it", false, true);
        expect("7. Vosk blanc -> VIDE, texte de Parakeet gardé", blank.guard.reason == LangGuard.Reason.VIDE
                && "what time is it".equals(blank.text) && "parakeet".equals(blank.engine));
        Result off = english.resolved("what time is it", false, false);
        expect("7. garde coupée -> OFF, texte de Parakeet, nombres calculés", off.guard.reason == LangGuard.Reason.OFF
                && "what time is it".equals(off.text) && !off.guard.swap && off.guard.prEn == 4);

        Result deferred = new Result("", "", "silence", 0.0, () -> "x", vosk, true, false, false, false, audio, false);
        expect("8. calcul différé : engine vide, guard null", deferred.engine.isEmpty() && deferred.guard == null);
        Result parleDeferred = deferred.withParleHeard().resolved("paul martin", false, true);
        expect("8. calcul différé + parle + Parakeet de 2 mots -> parakeet, garde remplie", "parakeet".equals(parleDeferred.engine)
                && "paul martin".equals(parleDeferred.text) && parleDeferred.guard != null && !parleDeferred.parleHeard);
        Result parleOne = deferred.withParleHeard().resolved("paul", false, true);
        expect("8. parle remplacé : engine parle", "parle".equals(parleOne.engine) && parleOne.parleHeard);

        Result legacy4 = new Result("a", "", "c", 0.0);
        Result legacy10 = new Result("a", "", "c", 0.0, null, "", false, false, false, false);
        Result legacy12 = new Result("a", "", "c", 0.0, null, "", false, false, false, false, null, false);
        expect("9. anciens constructeurs : confiance NO_CONFIDENCE, parole -1", legacy4.voskConf == CommandTranscriber.NO_CONFIDENCE
                && legacy12.voicedMs == -1);
        expect("9. anciens constructeurs : engine vide, guard null, traceId vide", legacy4.engine.isEmpty() && legacy4.guard == null
                && legacy10.engine.isEmpty() && legacy10.guard == null && legacy12.engine.isEmpty() && legacy12.guard == null
                && legacy4.traceId.isEmpty() && legacy12.traceId.isEmpty());

        Result tagged = french.withTraceId("k-7");
        expect("10. traceId conservé par withTraceId, withParleHeard et resolved", "k-7".equals(tagged.traceId)
                && "k-7".equals(tagged.withParleHeard().traceId) && "k-7".equals(tagged.resolved("quelle heure", false, true).traceId)
                && "k-7".equals(deferred.withTraceId("k-7").withParleHeard().resolved("paul martin", false, true).traceId)
                && "k-7".equals(tagged.resolved("", true, true).traceId) && french.traceId.isEmpty());
        expect("10. withTraceId ne touche pas l'original", french.traceId.isEmpty());

        // 14. causeCode : les 5 constantes du paquet, puis une inconnue
        expect("14. causeCode des 5 constantes", CommandCapture.causeCode(CommandCapture.CAUSE_SILENCE) == RequestTrace.Code.SILENCE
                && CommandCapture.causeCode(CommandCapture.CAUSE_MAX_DURATION) == RequestTrace.Code.DUREE_MAXIMALE
                && CommandCapture.causeCode(CommandCapture.CAUSE_NO_SPEECH) == RequestTrace.Code.AUCUNE_PAROLE
                && CommandCapture.causeCode(CommandCapture.CAUSE_INTERRUPTED) == RequestTrace.Code.INTERROMPUE
                && CommandCapture.causeCode(CommandCapture.CAUSE_MANUAL_STOP) == RequestTrace.Code.ARRET_MANUEL);
        expect("14. cause inconnue ou null -> autre", CommandCapture.causeCode("n'importe quoi") == RequestTrace.Code.AUTRE
                && CommandCapture.causeCode(null) == RequestTrace.Code.AUTRE);
        expect("14. engineCode : les 6 moteurs, inconnu -> autre", CommandCapture.engineCode("parakeet") == RequestTrace.Code.PARAKEET
                && CommandCapture.engineCode("vosk") == RequestTrace.Code.VOSK
                && CommandCapture.engineCode("vosk_secours") == RequestTrace.Code.VOSK_SECOURS
                && CommandCapture.engineCode("vosk_garde") == RequestTrace.Code.VOSK_GARDE
                && CommandCapture.engineCode("parle") == RequestTrace.Code.PARLE
                && CommandCapture.engineCode("aucun") == RequestTrace.Code.AUCUN
                && CommandCapture.engineCode("") == RequestTrace.Code.AUTRE);
        expect("14. endCause rend les constantes de paquet", CommandCapture.CAUSE_NO_SPEECH.equals(
                CommandCapture.endCause(CommandCapture.COMMAND, 1000000, false, CommandCapture.COMMAND.noSpeechMs, false)));
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
