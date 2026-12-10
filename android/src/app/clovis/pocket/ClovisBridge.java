package app.clovis.pocket;

import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;
import android.webkit.JavascriptInterface;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import org.json.JSONException;

/** Objet exposé à la page sous le nom ClovisNative. Chaque appel repasse sur le fil principal. */
final class ClovisBridge {
    static final String NAME = "ClovisNative";
    /** Relectures de last_id (rares : seulement quand la valeur rapportée par la page baisse). */
    private static final ExecutorService LEDGER_IO = Executors.newSingleThreadExecutor();

    private final MainActivity activity;
    private final SpeechController speech;
    private final VoiceEnroller enroller;

    ClovisBridge(MainActivity activity, SpeechController speech, VoiceEnroller enroller) {
        this.activity = activity;
        this.speech = speech;
        this.enroller = enroller;
    }

    @JavascriptInterface
    public void speak(String text) {
        if (WakeBus.listening) {
            return;
        }
        activity.runOnUiThread(() -> speech.speak(text));
    }

    /**
     * Lecture d'une réponse du serveur identifiée : une seule voix (page ou service d'éveil) la lit.
     * Renvoie true si cette voix a obtenu la lecture. Texte vide : rien n'est réclamé.
     */
    @JavascriptInterface
    public boolean speakEvent(String eventId, String text) {
        if (WakeBus.listening || text == null || text.isEmpty() || !SpokenLedger.claim(eventId)) {
            return false;
        }
        activity.runOnUiThread(() -> speech.speak(text));
        return true;
    }

    /**
     * Dernier identifiant d'événement renvoyé par le serveur à la page. Une baisse n'est crue qu'après une relecture fraîche
     * hors du fil JS (redémarrage du serveur) : une réponse de la page arrivée en retard ne vide plus le registre.
     */
    @JavascriptInterface
    public void noteServerLastId(int lastId) {
        if (!SpokenLedger.reportServerLastId(lastId)) {
            return;
        }
        final String key = new PairingStore(activity).key();
        try {
            LEDGER_IO.execute(() -> {
                try {
                    SpokenLedger.noteServerLastId(HeadlessRun.fetchServerLastId(key));
                } catch (IOException | JSONException e) {
                    Log.w("ClovisWake", "registre des lectures : relecture impossible (" + e.getClass().getSimpleName() + ")");
                }
            });
        } catch (RejectedExecutionException e) {
            Log.w("ClovisWake", "registre des lectures : relecture refusée");
        }
    }

    @JavascriptInterface
    public void stopSpeaking() {
        activity.runOnUiThread(() -> {
            speech.stopSpeaking();
            WakeBus.ServiceHook current = WakeBus.activeHook();   // 1.48 : STOP atteint la voix du cœur sans le mot d'éveil
            if (current != null) {
                current.onStopServiceVoice();
            }
        });
    }

    @JavascriptInterface
    public void listen() {
        activity.runOnUiThread(activity::requestListening);
    }

    @JavascriptInterface
    public void stopListening() {
        activity.runOnUiThread(activity::stopListening);
    }

    /** Clovis a fini par une question : ouvre une écoute de suite (le service garde les garde-fous). */
    @JavascriptInterface
    public void listenFollowUp() {
        activity.runOnUiThread(WakeBus::requestFollowUp);
    }

    /**
     * 1.27 : la réponse que la page vient de faire lire finit par une question. L'app ouvre l'écoute de suite elle-même à
     * la fin de cette parole, micro déjà ouvert (la page ne lance plus son minuteur). Une page qui ne connaît pas cette
     * méthode garde listenFollowUp, comme avant.
     */
    @JavascriptInterface
    public boolean expectFollowUp() {
        activity.runOnUiThread(WakeBus::armPageFollowUp);
        return true;
    }

    /** 1.27 : l'attente posée par {@link #expectFollowUp} est annulée (STOP, message envoyé, bouton micro). */
    @JavascriptInterface
    public void dropFollowUp() {
        activity.runOnUiThread(WakeBus::disarmPageFollowUp);
    }

    /** L'utilisateur envoie un message depuis la page : remet à zéro la chaîne d'écoutes de suite. */
    @JavascriptInterface
    public void followUpUserStarted() {
        activity.runOnUiThread(WakeBus::userStartedFromPage);
    }

    /** Identifiant et nonce de la carte d'accord affichée ; identifiant vide = plus de carte. Jamais de preuve ici. */
    @JavascriptInterface
    public void setConfirmPending(String id, String nonce) {
        activity.runOnUiThread(() -> WakeBus.setConfirmPending(id, nonce));
    }

    // ---- réglages de l'app (cahier 1.15 §2.2) et accès aux notifications (§5.1)

    /** JSON des réglages de l'app (wake_phrase, quiet_vibrate, copilot_per_hour), de leurs bornes et de l'état de l'accès. */
    @JavascriptInterface
    public String getAppSettings() {
        return AppSettings.toJson(activity, MessageListener.accessGranted(activity));
    }

    /**
     * Valide et écrit un réglage de l'app ; valeurs en chaînes ("hey" / "nom", "true" / "false", "1" à "20"). Faux : clé
     * inconnue ou valeur invalide, rien n'est écrit.
     */
    @JavascriptInterface
    public boolean setAppSetting(String key, String value) {
        boolean written = AppSettings.set(activity, key, value);
        if (written && (AppSettings.KEY_WAKE_PHRASE.equals(key) || AppSettings.KEY_ASSISTANT_NAME.equals(key))) {
            activity.runOnUiThread(() -> WakeBus.pushToActivity(activity));
        }
        return written;
    }

    /**
     * 1.45 : volumes du téléphone et flux où Clovis parlerait maintenant, pour la ligne des niveaux des Réglages :
     * {"choice":"ring","final":"media","reason":"vibreur","levels":{"ring":{"now":5,"max":7},"notification":{…},
     * "alarm":{…},"media":{…}}}. Nombres entiers et codes fermés ; lecture seule, rien n'est réglé. État illisible :
     * chaîne vide (la page n'affiche alors pas la ligne).
     */
    @JavascriptInterface
    public String getVoiceVolumes() {
        return VoiceRoute.volumesJson(activity);
    }

    /** Ouvre Réglages -> Accès aux notifications (l'utilisateur accorde lui-même l'accès, jamais par ADB). */
    @JavascriptInterface
    public boolean openNotificationAccess() {
        return openSettings(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
    }

    /** Ouvre « Infos de l'appli » (menu ⋮ -> Autoriser les paramètres restreints, si l'interrupteur est grisé). */
    @JavascriptInterface
    public boolean openAppDetails() {
        return openSettings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", activity.getPackageName(), null)));
    }

    // ---- autorisations du téléphone (lot 3, L3)

    /** {"items":[{"id","granted","kind","blocked"}]} : contacts, call_log, sms_read, sms_send, notifications. */
    @JavascriptInterface
    public String getPhoneAccess() {
        return PhoneAccess.json(activity);
    }

    /**
     * Ouvre la demande Android (permission d'exécution), l'écran de l'accès aux notifications, ou la fiche de l'app si
     * le refus est définitif. Seulement app au premier plan ; la réponse revient par onPhoneAccess.
     */
    @JavascriptInterface
    public void requestPhoneAccess(String id) {
        activity.runOnUiThread(() -> activity.requestPhoneAccess(id));
    }

    private boolean openSettings(Intent intent) {
        try {
            activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (RuntimeException e) {
            Log.w("ClovisWake", "réglage Android non ouvert : " + e.getClass().getSimpleName());
            return false;
        }
    }

    // ---- écoute muette (1.36, lot 3b) : la page (lot 4) appelle ces méthodes ; rien ne s'ouvre réglage éteint

    private static final String LISTEN_OFF = "{\"enabled\":false,\"state\":\"OFF\",\"service\":false}";

    /**
     * {"enabled","state","call","listening","elapsed_s","sent","pending","untranscribed","rejected","start","beep","apps",
     * "message","result","service"}. Nombres, états et phrases fixes : jamais un mot entendu. Rappel poussé : onListenState.
     */
    @JavascriptInterface
    public String getListenState() {
        ListenDriver d = ListenHub.driver;
        if (d == null) {
            return LISTEN_OFF;
        }
        String json = d.stateJson();
        return json.endsWith("}") ? json.substring(0, json.length() - 1) + ",\"service\":true}" : json;
    }

    /** Bouton « écouter » : dans la pièce, mène à la confirmation (confirmListen) ; refusé pendant un appel. */
    @JavascriptInterface
    public boolean startListen() {
        ListenDriver d = ListenHub.driver;
        if (d == null) {
            return false;
        }
        d.startFromButton();
        return true;
    }

    /** Réponse à « Avez-vous prévenu les personnes présentes ? » (oui : l'écoute s'arme ; non : annulé). */
    @JavascriptInterface
    public void confirmListen(boolean yes) {
        ListenDriver d = ListenHub.driver;
        if (d != null) {
            d.confirmRoom(yes);
        }
    }

    /** « Arrêter » : clôture et analyse. */
    @JavascriptInterface
    public void stopListen() {
        ListenDriver d = ListenHub.driver;
        if (d != null) {
            d.stop();
        }
    }

    /** « Tout effacer » : le serveur oublie la séance, rien n'est analysé ni gardé. */
    @JavascriptInterface
    public void cancelListen() {
        ListenDriver d = ListenHub.driver;
        if (d != null) {
            d.abort();
        }
    }

    /** Dernier résultat gardé en mémoire vive ({"session","summary","message","proposals",...,"decided":[...]}) ou "{}". */
    @JavascriptInterface
    public String getListenResult() {
        return ListenHub.results.toJson();
    }

    /**
     * Accepter ou ignorer la proposition {@code index} de la séance {@code session}. Réponse par le rappel
     * {@code onListenDecided({"ok","error","index","action"})} ; {@code action} (rappel, mail) est à rendre à
     * {@link #runListenAction}. Une proposition ne se décide qu'une fois.
     */
    @JavascriptInterface
    public void decideListen(String session, int index, boolean accepted) {
        ListenDriver d = ListenHub.driver;
        if (d == null) {
            ListenHub.toPage("onListenDecided", "{\"ok\":false,\"index\":" + index + ",\"error\":\"" + AppLocale.t(R.string.listen_unavailable) + "\"}");
            return;
        }
        d.decide(session == null ? "" : session, index, accepted, o -> {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("ok", o.ok);
            m.put("index", (long) index);
            m.put("error", o.error);
            m.put("action", o.raw);
            Object undoUntil = o.raw == null ? null : o.raw.get("undo_until_ms");   // contrat 1.48 L5 : la page compte 60 s
            if (undoUntil instanceof Number) {
                m.put("undo_until_ms", ((Number) undoUntil).longValue());
            }
            ListenHub.toPage("onListenDecided", BridgeJson.write(m));
        });
    }

    /**
     * Lance l'action préremplie d'une proposition ACCEPTÉE (minuteur, alarme, brouillon de mail ; jamais d'envoi). Elle
     * n'existe que si {@link #decideListen} a reçu la confirmation du serveur pour ({@code session}, {@code index}) : usage
     * unique, rien ne se lance sans décision. Faux si aucune décision, ou si aucune appli ne la prend.
     */
    @JavascriptInterface
    public boolean runListenAction(String session, int index) {
        final ListenAction action = ListenHub.grants.take(session == null ? "" : session, index);
        if (action == null) {
            return false;
        }
        final boolean[] ok = {false};
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        activity.runOnUiThread(() -> {
            ok[0] = ListenActions.run(activity, action) == null;
            done.countDown();
        });
        try {
            done.await(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ok[0];
    }

    /** Après une écriture de réglage « Écoute muette » : relit les réglages du serveur tout de suite. */
    @JavascriptInterface
    public void listenSettingsChanged() {
        WakeBus.pageSettingsAt = android.os.SystemClock.elapsedRealtime();
        ListenDriver d = ListenHub.driver;
        if (d != null) {
            d.refreshSettings();
        }
    }

    // ---- mot d'éveil

    @JavascriptInterface
    public void setWakeWord(boolean enabled) {
        activity.runOnUiThread(() -> activity.setWakeWord(enabled));
    }

    @JavascriptInterface
    public String getWakeState() {
        return WakeBus.stateJson(activity);
    }

    /** Interrupteur « Dictée haute précision » : coupé, Vosk transcrit même si Parakeet est prêt. */
    @JavascriptInterface
    public void setHighPrecision(boolean enabled) {
        activity.runOnUiThread(() -> WakeBus.setHighPrecision(activity, enabled));
    }

    /** Lance le téléchargement in-app du modèle vocal haute précision (Parakeet). */
    @JavascriptInterface
    public void startSttDownload() {
        SttDownloader.start(activity.getApplicationContext());
    }

    /** État du téléchargement Parakeet : {"state":"idle|downloading|done|failed","pct":0..100,"error":""}. */
    @JavascriptInterface
    public String sttDownloadState() {
        return SttDownloader.stateJson(activity.getApplicationContext());
    }

    // ---- vérification du locuteur (1.48, contrat §L8)

    private SpeakerEnroller speakerEnroller;

    private synchronized SpeakerEnroller speaker() {
        if (speakerEnroller == null) {
            speakerEnroller = new SpeakerEnroller(activity.getApplicationContext());
        }
        return speakerEnroller;
    }

    /** Faux : modèle absent, micro pris ou permission refusée. */
    @JavascriptInterface
    public boolean speakerEnrollStart() {
        return speaker().start();
    }

    /** Une prise de 5 s au plus ; résultat par {@code onSpeakerEnrollStep(n, total, state)}. */
    @JavascriptInterface
    public void speakerEnrollRecord() {
        speaker().record();
    }

    @JavascriptInterface
    public void speakerEnrollFinish() {
        speaker().finish();
    }

    @JavascriptInterface
    public void speakerEnrollCancel() {
        speaker().cancel();
    }

    /** {"learned":bool,"stale":bool,"model":"present"|"absent","phrases":int,"threshold":float}. */
    @JavascriptInterface
    public String getSpeakerPrint() {
        SpeakerPrint print = SpeakerPrintStore.load(activity);
        return "{\"learned\":" + (print != null) + ",\"stale\":"
                + (print == null && SpeakerPrintStore.stale(activity)) + ",\"model\":\""
                + (SpeakerModelFile.present(activity) ? "present" : "absent") + "\",\"phrases\":"
                + (print == null ? 0 : print.n) + ",\"threshold\":"
                + String.format(java.util.Locale.ROOT, "%.4f", print == null ? 0.0 : print.threshold) + "}";
    }

    /** Oublie l'empreinte et remet {@code speaker_check} sur « off ». */
    @JavascriptInterface
    public void clearSpeakerPrint() {
        SpeakerPrintStore.clear(activity);
        SpeakerSettings.forceOff(activity);
    }

    // ---- empreinte vocale

    /** Mot de la prochaine séance d'apprentissage : {@code "presence"} (« parle »), tout autre (« Jarvis »). */
    @JavascriptInterface
    public void setEnrollTarget(String id) {
        EnrollTarget wanted = EnrollTarget.from(id);
        activity.runOnUiThread(() -> enroller.setTarget(wanted));
    }

    /**
     * Apprentissage du mot d'éveil pour ce nom (lot 4, A2) : faux si le nom est invalide (2 à 20 lettres, 1 à 3 mots,
     * aucun mot réservé), rien ne démarre. Nom libre : auto-test à la fin (voir {@link #enrollResult()}) ; empreinte et
     * réglage {@code assistant_name} écrits seulement s'il passe. « Jarvis » : séance de la 1.24, sans auto-test.
     * Faux aussi si une séance est déjà active ou si le fil principal n'a pas pris la demande à temps (rien ne
     * démarre alors) : le résultat est celui de {@code startWithName}, attendu par {@link UiCall}.
     */
    @JavascriptInterface
    public boolean startEnroll(String name) {
        if (WakeName.parse(name) == null || WakeBus.listening) {   // un seul micro : pas d'apprentissage pendant une écoute
            return false;
        }
        boolean started = UiCall.call(activity::runOnUiThread, () -> enroller.startWithName(name), UiCall.WAIT_MS,
                Boolean.FALSE);
        if (!started) {
            Log.w("ClovisWake", "apprentissage du nom : refusé (séance déjà active ou fil occupé)");
        }
        return started;
    }

    /**
     * JSON du dernier auto-test : {state ("none" | "running" | "done"), name, tested, passed, clips, recognized,
     * required, min_confidence, confidences[], reading_windows, reading_wakes, modes[], clips_erased, reason}.
     */
    @JavascriptInterface
    public String enrollResult() {
        return enroller.resultJson();
    }

    /** Noms proposés : {"names":[{"name","syllables","bench"}],"bench_status"} ; jamais « Jarvis ». */
    @JavascriptInterface
    public String getWakeNames() {
        return WakeNameList.json();
    }

    /** Nom valide pour un réveil ? Renvoie la forme retenue (« Pégase »), ou une chaîne vide s'il est refusé. */
    @JavascriptInterface
    public String checkWakeName(String name) {
        WakeName parsed = WakeName.parse(name);
        return parsed == null ? "" : parsed.display;
    }

    /** Geste caché des essais (1.69) : appui long sur le numéro de version de « À propos » = menu natif des essais (serveur, voix du topo). */
    @JavascriptInterface
    public void chooseServerHost() {
        activity.runOnUiThread(() -> HiddenMenu.show(activity));
    }

    /**
     * Cahier termux2 R5 : {"host":"app"|"termux","termux_installed":bool}. Lecture locale seulement (mode, paquet Termux),
     * aucune requête : la page choisit ses textes et ses boutons d'après cette réponse.
     */
    @JavascriptInterface
    public String getServerHost() {
        return ServerGate.hostJson(activity);
    }

    /** Bouton « Revenir à Termux » de la page : retour au serveur Termux, puis recréation de l'activité (R3). */
    @JavascriptInterface
    public void backToTermux() {
        activity.runOnUiThread(() -> ServerGate.backToTermux(activity));
    }

    /** Bouton « Réessayer » de la page : l'activité est recréée, son démarrage (boot) refait le reste. */
    @JavascriptInterface
    public void retryServer() {
        activity.runOnUiThread(() -> ServerGate.recreateIfUsable(activity));
    }

    /** Bouton « Signaler un problème » d'À propos : rapport montré en entier, rien n'est envoyé par l'application. */
    @JavascriptInterface
    public void reportProblem() {
        activity.runOnUiThread(() -> BugReportDialog.show(activity));
    }

    /** Bouton « Licences » d'À propos : affiche les licences open source embarquées dans `assets/licences/`. */
    @JavascriptInterface
    public void openLicenses() {
        activity.runOnUiThread(() -> LicensesDialog.show(activity));
    }

    /** Version de l'app : {"version":"1.26","code":27}. */
    @JavascriptInterface
    public String getAppVersion() {
        try {
            android.content.pm.PackageInfo info = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0);
            return new org.json.JSONObject().put("version", info.versionName)
                    .put("code", info.getLongVersionCode()).toString();
        } catch (android.content.pm.PackageManager.NameNotFoundException | JSONException e) {
            return "{}";
        }
    }

    @JavascriptInterface
    public void enrollStart() {
        if (WakeBus.listening) {
            return;
        }
        activity.runOnUiThread(enroller::start);
    }

    @JavascriptInterface
    public void enrollRecord(String kind) {
        if (WakeBus.listening) {
            return;
        }
        activity.runOnUiThread(() -> enroller.record(kind));
    }

    @JavascriptInterface
    public void enrollFinish() {
        activity.runOnUiThread(enroller::finish);
    }

    @JavascriptInterface
    public void enrollCancel() {
        activity.runOnUiThread(enroller::cancel);
    }

    /** 2.0 : mesure rapide (~1,2 s) du bruit ambiant avant entraînement vocal ; résultat via {@code onAmbientNoise}. */
    @JavascriptInterface
    public void checkAmbientNoise() {
        if (WakeBus.listening) {
            return;
        }
        activity.runOnUiThread(enroller::checkAmbientNoise);
    }

    @JavascriptInterface
    public String getVoiceprint() {
        return VoiceprintStore.summaryJson(activity);
    }

    /** Résumé de l'empreinte « parle » : {enrolled, samples, quality, sensitivity}. */
    @JavascriptInterface
    public String getPresencePrint() {
        return VoiceprintStore.summaryJson(activity, EnrollTarget.PRESENCE.file);
    }

    /** De -2 (moins sensible) à +2 (plus sensible). */
    @JavascriptInterface
    public void setWakeSensitivity(int level) {
        VoiceprintStore.setSensitivity(activity, level);
    }

    /** Oublie l'empreinte « Jarvis » ET l'empreinte « parle » (un seul bouton dans la page). */
    @JavascriptInterface
    public void clearVoiceprint() {
        VoiceprintStore.clear(activity, EnrollTarget.WAKE.file);
        VoiceprintStore.clear(activity, EnrollTarget.PRESENCE.file);
        AppSettings.forgetLearnedName(activity);
    }

    // ---- voix

    @JavascriptInterface
    public String listEngines() {
        return VoiceCatalog.enginesJson(activity);
    }

    @JavascriptInterface
    public String listVoices() {
        activity.runOnUiThread(speech::ensureTts);
        return speech.voicesJson();
    }

    /** 1.69 : paquets qui ont posté une notification (tableau JSON de noms, jamais de contenu), pour la liste des Réglages. */
    @JavascriptInterface
    public String getNotifSeen() {
        return NotifSeen.json(activity.getApplicationContext());
    }

    @JavascriptInterface
    public String getVoiceSettings() {
        return VoiceCatalog.settingsJson(speech.settings());
    }

    @JavascriptInterface
    public void setEngine(String id) {
        activity.runOnUiThread(() -> speech.setEngine(id));
    }

    @JavascriptInterface
    public void setVoice(String id) {
        activity.runOnUiThread(() -> speech.setVoice(id));
    }

    @JavascriptInterface
    public void setSpeech(double rate, double pitch) {
        activity.runOnUiThread(() -> speech.setSpeech((float) rate, (float) pitch));
    }

    @JavascriptInterface
    public void previewVoice() {
        activity.runOnUiThread(speech::previewVoice);
    }

    /** 2.14 : lance une recherche Wi-Fi locale (NsdManager _googlecast._tcp.) des appareils Cast/Google Hub/TV. */
    @JavascriptInterface
    public void scanCastDevices() {
        CastDiscovery.scanNow(activity.getApplicationContext());
    }

    /** 2.15 : réglages du halo de bord d'écran (« aura ») quand Clovis contrôle le téléphone. */
    @JavascriptInterface
    public String getAuraSettings() {
        return AuraPrefs.json(activity, ClovisAccessibilityService.connected());
    }

    /** 2.15 : enregistre activation, couleur (#RRGGBB) et intensité (15..100) et rafraîchit l'aura en direct. */
    @JavascriptInterface
    public boolean setAuraSettings(boolean enabled, String colorHex, int intensity) {
        AuraPrefs.save(activity, enabled, colorHex, intensity);
        ControlAuraOverlay.refreshStyle(activity);
        return true;
    }

    /** 2.15 : affiche un aperçu du halo de bord d'écran pendant 3 secondes (false si accessibilité coupée). */
    @JavascriptInterface
    public boolean previewAura() {
        return ControlSession.preview(activity);
    }

    /**
     * 1.71 : la phrase tapée (ou dictée à la page) est-elle un démarrage d'écoute muette ? Même grammaire que la voix.
     * Texte null, vide ou démesuré : faux. Le texte n'est JAMAIS écrit au journal, seulement le fait qu'il est reconnu.
     */
    @JavascriptInterface
    public boolean isListenStart(String text) {
        if (text == null || text.isEmpty() || text.length() > ListenPhrase.MAX_RAW_CHARS) {
            return false;
        }
        boolean start = ListenPhrase.isStart(text);
        if (start) {
            Log.i("ClovisListen", "écoute : phrase de démarrage tapée");
        }
        return start;
    }
}
