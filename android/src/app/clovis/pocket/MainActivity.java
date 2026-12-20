package app.clovis.pocket;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;


/** Écran unique : enveloppe l'interface web de Clovis et expose le pont natif. */
public final class MainActivity extends Activity {
    private static final int REQ_MICROPHONE = 1;
    private static final int REQ_TERMUX = 2;
    private static final int REQ_FILES = 3;
    private static final int REQ_WAKE = 4;
    private static final int BACKGROUND_COLOR = Color.parseColor("#0b0d0f");
    private static final int TEXT_COLOR = Color.parseColor("#e8e6e1");
    private static final int DETAIL_COLOR = Color.parseColor("#9a9a9a");
    private static final int PADDING_DP = 24;
    private static final String TITLE_STARTING = AppLocale.t(R.string.main_starting);
    private static final String MSG_STT_PREPARING =
            AppLocale.t(R.string.main_stt_preparing);

    /** Vrai tant que l'activité est visible ; lu par WakeService. */
    static volatile boolean foreground;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService io = Executors.newCachedThreadPool();
    private final AtomicInteger bootGeneration = new AtomicInteger();

    private WebView webView;
    private View waitingView;
    private TextView waitingTitle;
    private TextView waitingDetail;
    private Button backToTermuxButton;
    private Button useBuiltinButton;
    private Button retryButton;
    /** R4 : clé du dernier showPage (null = aucune page chargée) ; une clé courante différente = recreate(). */
    private String pageKey;
    /** Relecture 02 (8) : recreate() déjà demandé à CETTE instance (une seule demande, même si plusieurs événements se suivent). */
    private boolean recreating;
    private PageCallbacks callbacks;
    private SpeechController speech;
    private VoiceEnroller enroller;
    private ShareUploader shares;
    private PairingStore pairing;
    private ValueCallback<Uri[]> fileCallback;

    /** Niveau sonore pour la Couronne : jamais mis en file (valeur éphémère). */
    private final AudioLevels.Sink levelSink = args -> callbacks.callIfReady("onAudioLevel", args);
    private MotionFeel motionFeel;

    private final WakeBus.ActivityLink wakeLink = new WakeBus.ActivityLink() {
        @Override
        public void deliverCommand(String command) {
            callbacks.callWithText("onSpeechResult", command);
        }

        @Override
        public void stopSpeech() {
            speech.stopSpeaking();
        }

        @Override
        public void onWakeState(String json) {
            callbacks.call("onWakeState", json);
        }

        @Override
        public void onSpeechState(String state) {
            callbacks.callWithText("onSpeechState", state);
        }

        @Override
        public void onSpeechError(String message) {
            callbacks.callWithText("onSpeechError", message);
        }
    };

    /** Canaux posés par CET écran (retirés par lui seul, voir onDestroy). */
    private ListenHub.PageSink pageSink;
    private Runnable pageVoiceStop;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pairing = new PairingStore(this);
        buildViews();
        callbacks = new PageCallbacks(webView);
        pageSink = (method, jsArgument) -> callbacks.call(method, jsArgument);
        ListenHub.page = pageSink;
        AudioLevels.sink = levelSink;
        speech = new SpeechController(this, callbacks);
        pageVoiceStop = speech::stopSpeaking;
        WakeBus.pageVoiceStop = pageVoiceStop;
        enroller = new VoiceEnroller(this, callbacks);
        shares = new ShareUploader(this, pairing, json -> callbacks.callWithJson("onAttachment", json),
                this::toastFromAnyThread);
        configureWebView();
        startBridge();
        String pairKey = null;
        if (savedInstanceState == null) {
            pairKey = handleIntent(getIntent());
        }
        startBoot(pairKey);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String pairKey = handleIntent(intent);
        if (pairKey != null) {
            io.execute(() -> {
                if (pairing.offer(pairKey)) {
                    runOnUiThread(this::recreateOnce);   // relecture 02 (8) : la clé a changé, recréation directe (garde « une fois »)
                }
            });
        }
    }

    /** Traite ASSIST et partages ; renvoie la clé d'une intention PAIR (à proposer au magasin). */
    private String handleIntent(Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return null;
        }
        switch (intent.getAction()) {
            case Config.ACTION_PAIR:
                // D1 : en mode intégré l'intention PAIR (activité exportée) est ignorée
                return ServerLauncher.isApp(this) ? null : intent.getStringExtra(Config.EXTRA_PAIR_KEY);
            case Intent.ACTION_ASSIST:
            case Intent.ACTION_VOICE_COMMAND:
            case BluetoothAssistPlan.ACTION_VOICE_ASSIST:
                if (!silencedByAssist(intent)) {
                    WakeBus.noteAssist();
                    callbacks.call("onAssist", "");
                }
                return null;
            case Config.ACTION_WIDGET_MEETING:
                callbacks.call("onMeeting", "");
                return null;
            case Intent.ACTION_SEND:
            case Intent.ACTION_SEND_MULTIPLE:
                shares.handle(intent);
                return null;
            default:
                return null;
        }
    }

    /**
     * Appui long reçu directement du système (rôle d'assistant accordé avant la 1.16, qui vise encore cet écran) : même
     * décision qu'AssistActivity. Si une voix parle et que le réglage est actif, on la coupe sans ouvrir l'écoute, et
     * l'app retourne à l'arrière-plan si l'appui vient de la faire passer devant.
     */
    private boolean silencedByAssist(Intent intent) {
        if (intent.getBooleanExtra(Config.EXTRA_ASSIST_DECIDED, false)) {
            return false;
        }
        boolean speaking = WakeBus.anyVoiceSpeaking();
        if (!SettingValues.assistSilences(AppSettings.assistStopsSpeech(this), speaking)) {
            return false;
        }
        Log.i("ClovisWake", "appui long (écran principal) : voix coupée, écoute non ouverte");
        RequestLog.rejected(this, RequestTrace.Source.ASSISTANT, RequestTrace.Code.VOIX_COUPEE);
        WakeBus.silenceAllVoices();
        if (!foreground) {
            moveTaskToBack(true);
        }
        return true;
    }

    // ---- interface

    private void buildViews() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND_COLOR);
        webView = new WebView(this);
        webView.setBackgroundColor(BACKGROUND_COLOR);
        webView.setVisibility(View.GONE);
        waitingView = buildWaitingView();
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(waitingView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        waitingView.setVisibility(View.GONE);
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        setContentView(root);
    }

    private View buildWaitingView() {
        int pad = (int) (PADDING_DP * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(pad, pad, pad, pad);
        waitingTitle = new TextView(this);
        waitingTitle.setTextColor(TEXT_COLOR);
        waitingTitle.setTextSize(22);
        waitingTitle.setGravity(Gravity.CENTER);
        waitingDetail = new TextView(this);
        waitingDetail.setTextColor(DETAIL_COLOR);
        waitingDetail.setTextSize(15);
        waitingDetail.setGravity(Gravity.CENTER);
        waitingDetail.setPadding(0, pad / 2, 0, pad);
        retryButton = new Button(this);
        retryButton.setText(AppLocale.t(R.string.retry));
        retryButton.setOnClickListener(v -> startBoot(null));
        backToTermuxButton = new Button(this);
        backToTermuxButton.setText(AppLocale.t(R.string.back_to_termux));
        backToTermuxButton.setOnClickListener(v -> ServerGate.backToTermux(this));
        backToTermuxButton.setVisibility(View.GONE);
        useBuiltinButton = new Button(this);
        useBuiltinButton.setText(AppLocale.t(R.string.use_builtin_server));
        useBuiltinButton.setOnClickListener(v -> ServerGate.useBuiltin(this));
        useBuiltinButton.setVisibility(View.GONE);
        box.addView(waitingTitle);
        box.addView(waitingDetail);
        box.addView(retryButton);
        box.addView(backToTermuxButton);
        box.addView(useBuiltinButton);
        // Texte long + deux boutons : l'écran défile plutôt que de couper (paysage, grandes polices).
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(box, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private void showWaiting(String title, String detail) {
        webView.setVisibility(View.GONE);
        waitingView.setVisibility(View.VISIBLE);
        waitingTitle.setText(title);
        waitingDetail.setText(detail);
        // Copie des données en cours (passation) : aucun bouton, aucun ne relance un serveur ; la vue d'attente se suffit.
        boolean copying = HandoffImport.active;
        retryButton.setVisibility(copying ? View.GONE : View.VISIBLE);
        // D7 a : seulement en mode intégré avec Termux installé (lectures locales, aucune requête)
        backToTermuxButton.setVisibility(!copying && ServerGate.canOfferTermux(this) ? View.VISIBLE : View.GONE);
        // En mode Termux après échec/délai : offrir le passage au serveur intégré sans obliger le geste caché.
        useBuiltinButton.setVisibility(!copying && ServerGate.canOfferBuiltin(this) && !TITLE_STARTING.equals(title)
                ? View.VISIBLE : View.GONE);
    }

    private void showPage() {
        String key = pairing.key();
        if (PageReload.mustRecreate(pageKey, key)) {
            recreateOnce();   // R4 : une page déjà chargée avec une autre clé ne se recharge pas par loadUrl
            return;
        }
        pageKey = PageReload.keyOf(key);
        waitingView.setVisibility(View.GONE);
        webView.setVisibility(View.VISIBLE);
        String fragment = key.isEmpty() ? "" : "#k=" + Uri.encode(key);
        webView.loadUrl(Config.SERVER_URL + "/" + fragment);
    }

    /** Demande {@code recreate()} une seule fois pour cette instance, jamais si elle se ferme ou est détruite. Fil principal. */
    void recreateOnce() {
        if (PageReload.canRecreate(recreating, isFinishing(), isDestroyed())) {
            recreating = true;
            ServerGate.recreateNow(this);
        }
    }

    private void toastFromAnyThread(String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
    }

    // ---- WebView

    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        webView.addJavascriptInterface(new ClovisBridge(this, speech, enroller), ClovisBridge.NAME);
        webView.setWebViewClient(new PageClient());
        webView.setWebChromeClient(new FileChooserClient());
    }

    private static boolean isServerUrl(Uri uri) {
        return "http".equals(uri.getScheme()) && Config.SERVER_HOST.equals(uri.getHost())
                && uri.getPort() == Config.SERVER_PORT;
    }

    private final class PageClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (isServerUrl(uri)) {
                return false;
            }
            openExternally(uri);
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            callbacks.markNotReady();
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            callbacks.markReady();
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) {
                showWaiting(AppLocale.t(R.string.main_not_answering), AppLocale.t(R.string.main_page_failed));
            }
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            showWaiting(AppLocale.t(R.string.main_display_stopped), AppLocale.t(R.string.main_tap_retry));
            return true;
        }
    }

    private void openExternally(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, AppLocale.t(R.string.main_no_app_for_link), Toast.LENGTH_LONG).show();
        }
    }

    private final class FileChooserClient extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            cancelFileChooser();
            fileCallback = callback;
            Intent intent = params.createIntent();
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            try {
                startActivityForResult(intent, REQ_FILES);
            } catch (ActivityNotFoundException e) {
                cancelFileChooser();
                Toast.makeText(MainActivity.this, AppLocale.t(R.string.main_no_file_picker),
                        Toast.LENGTH_LONG).show();
            }
            return true;
        }
    }

    private void cancelFileChooser() {
        if (fileCallback != null) {
            fileCallback.onReceiveValue(null);
            fileCallback = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILES && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            fileCallback = null;
        }
    }

    // ---- démarrage du serveur

    private void startBoot(String pairKey) {
        final int generation = bootGeneration.incrementAndGet();
        showWaiting(TITLE_STARTING, "");
        worker.execute(() -> boot(generation, pairKey));
    }

    private void boot(int generation, String pairKey) {
        if (pairKey != null) {
            pairing.offer(pairKey);
        }
        // Décisions (bon serveur, relance, délai) : ServerGate, hors du fil principal.
        ServerGate.boot(this, new ServerGate.Screen() {
            @Override
            public boolean current() {
                return generation == bootGeneration.get();
            }

            @Override
            public void page() {
                runOnUiThread(() -> {
                    if (current()) {
                        showPage();
                    }
                });
            }

            @Override
            public void waiting(String title, String detail) {
                runOnUiThread(() -> {
                    if (current()) {
                        showWaiting(title, detail);
                    }
                });
            }

            @Override
            public void launch() {
                runOnUiThread(MainActivity.this::requestTermuxStart);
            }
        });
    }

    /** Pont local (lot 3) : démarré avec l'app, indépendant du réglage phone_backend (le serveur choisit). */
    private void startBridge() {
        try {
            BridgeService.start(this);
        } catch (RuntimeException e) {
            Log.w("ClovisBridge", "pont non lancé : " + e.getClass().getSimpleName());
        }
    }

    private void requestTermuxStart() {
        if (ServerLauncher.isApp(this)) {
            launchTermux();   // serveur intégré (1.69) : aucune autorisation Termux à demander
            return;
        }
        if (checkSelfPermission(Config.TERMUX_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Config.TERMUX_PERMISSION}, REQ_TERMUX);
            return;
        }
        launchTermux();
    }

    private void launchTermux() {
        String error = ServerLauncher.ensure(this);
        if (error != null) {
            waitingDetail.setText(error);
        }
    }

    // ---- micro

    void requestListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startListeningNow();
        } else {
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQ_MICROPHONE);
        }
    }

    /** Transcription locale par le service d'éveil s'il tourne, sinon dictée Google. */
    private void startListeningNow() {
        RequestTrace.Source source = WakeBus.consumeAssistSource();
        if (!WakeBus.serviceRunning) {
            RequestLog.rejected(this, source, RequestTrace.Code.DICTEE_GOOGLE);
            speech.startListening();
        } else if (WakeBus.modelsReady) {
            WakeBus.requestManualListen(this, source);
        } else {
            RequestLog.rejected(this, source, RequestTrace.Code.MODELES_PAS_PRETS);
            callbacks.callWithText("onSpeechError", MSG_STT_PREPARING);
        }
    }

    /** Second appui sur le cercle : termine la capture locale en cours, ou la dictée Google. */
    void stopListening() {
        WakeBus.requestStopCapture();
        speech.stopListening();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_WAKE) {
            onWakePermissionsResult(permissions, results);
            return;
        }
        if (requestCode == PhoneAccess.REQUEST_CODE) {
            notifyPhoneAccess();
            return;
        }
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (requestCode == REQ_MICROPHONE) {
            if (granted) {
                startListeningNow();
            } else {
                callbacks.callWithText("onSpeechError", AppLocale.t(R.string.mic_denied));
            }
        } else if (requestCode == REQ_TERMUX) {
            if (granted) {
                launchTermux();
            } else {
                waitingDetail.setText(AppLocale.t(R.string.main_termux_denied));
            }
        }
    }

    // ---- autorisations du téléphone (lot 3, L3)

    /** Fil principal, à la demande de la page ; rien depuis l'arrière-plan (PhoneAccess.request le refuse). */
    void requestPhoneAccess(String id) {
        if (!PhoneAccess.request(this, id, foreground)) {
            notifyPhoneAccess();
        }
    }

    /** État des autorisations vers la page (l'état a pu changer : retour au premier plan, réponse à la demande). */
    private void notifyPhoneAccess() {
        callbacks.call("onPhoneAccess", PhoneAccess.json(this));
    }

    // ---- mot d'éveil

    /** Active ou coupe l'écoute du mot d'éveil (fil principal), en demandant les permissions utiles. */
    void setWakeWord(boolean enabled) {
        WakeBus.publish(this, "");
        WakeBus.setEnabled(this, enabled);
        if (!enabled) {
            WakeService.stop(this);
            WakeBus.pushToActivity(this);
            return;
        }
        if (hasMicPermission()) {
            startWakeIfWanted();
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQ_WAKE);
            }
        } else {
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.POST_NOTIFICATIONS}, REQ_WAKE);
        }
    }

    private boolean hasMicPermission() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    /** Lance le service si le réglage est actif, le micro accordé et le service arrêté. */
    private void startWakeIfWanted() {
        if (!WakeBus.isEnabled(this) || !hasMicPermission() || WakeBus.serviceRunning) {
            return;
        }
        try {
            WakeService.start(this);
        } catch (RuntimeException e) {
            WakeBus.setEnabled(this, false);
            WakeBus.publish(this, AppLocale.t(R.string.main_listen_refused, e.getClass().getSimpleName()));
        }
    }

    private void onWakePermissionsResult(String[] permissions, int[] results) {
        boolean micGranted = false;
        for (int i = 0; i < permissions.length && i < results.length; i++) {
            if (Manifest.permission.RECORD_AUDIO.equals(permissions[i])) {
                micGranted = results[i] == PackageManager.PERMISSION_GRANTED;
            }
        }
        if (micGranted || hasMicPermission()) {
            startWakeIfWanted();
        } else {
            WakeBus.setEnabled(this, false);
            WakeBus.publish(this, AppLocale.t(R.string.mic_denied));
        }
        WakeBus.pushToActivity(this);
    }

    // ---- cycle de vie

    @Override
    protected void onResume() {
        super.onResume();
        ServerGate.setLive(this);   // relecture 02 (3) : cible du rappel de switchTo (notification, garde de plantage)
        if (PageReload.mustRecreate(pageKey, pairing.key())) {
            recreateOnce();   // R4 : le mode (donc la clé) a changé pendant l'absence
            return;
        }
        foreground = true;
        BugReportDialog.offerAfterCrash(this);
        WakeBus.link = wakeLink;
        if (WakeBus.serviceRunning) {
            // Un « idle » émis pendant l'absence de l'app a été perdu : on resynchronise l'état d'écoute de la page.
            callbacks.callWithText("onSpeechState", WakeBus.commandCaptureActive ? "listening" : "idle");
        }
        startWakeIfWanted();
        WakeBus.pushToActivity(this);
        WakeBus.pageForeground();
        notifyPhoneAccess();
        AccessReporter.changed(this);       // lot 4 : le serveur relit GET /v1/access (retour d'une page Android)
        CastDiscovery.maybeScan(this);      // 2.14 : découverte Wi-Fi locale Chromecast / Google TV / Nest (gratuite)
        if (motionFeel == null) {
            motionFeel = new MotionFeel(this, args -> callbacks.callIfReady("onMotion", args));
        }
        motionFeel.start();
    }

    @Override
    protected void onPause() {
        if (motionFeel != null) {
            motionFeel.stop();
        }
        WidgetMascot.refreshAll(this, WidgetMascot.Mood.HAPPY);
        ServerGate.clearLive(this);
        foreground = false;
        if (WakeBus.link == wakeLink) {
            WakeBus.link = null;
        }
        super.onPause();
    }

    /** Le volet de notification ne passe ni par onPause ni par onResume : le retour du focus revérifie la clé (relecture 02, 3). */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && PageReload.mustRecreate(pageKey, pairing.key())) {
            recreateOnce();
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (webView.getVisibility() == View.VISIBLE && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        foreground = false;
        // 1.81 : un écran qui se ferme APRÈS l'ouverture du suivant ne coupe pas le canal de celui-ci.
        if (ListenHub.page == pageSink) {
            ListenHub.page = null;
        }
        if (WakeBus.pageVoiceStop == pageVoiceStop) {
            WakeBus.pageVoiceStop = null;
        }
        if (AudioLevels.sink == levelSink) {
            AudioLevels.sink = null;
        }
        enroller.release();
        if (WakeBus.link == wakeLink) {
            WakeBus.link = null;
        }
        bootGeneration.incrementAndGet();
        cancelFileChooser();
        speech.release();
        shares.shutdown();
        worker.shutdownNow();
        io.shutdownNow();
        webView.removeJavascriptInterface(ClovisBridge.NAME);
        webView.destroy();
        super.onDestroy();
    }
}
