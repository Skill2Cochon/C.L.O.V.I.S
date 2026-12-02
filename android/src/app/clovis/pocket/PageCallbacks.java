package app.clovis.pocket;

import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.json.JSONObject;

/** Rappels vers la page (window.clovisNative), mis en file tant que la page n'est pas prête. */
final class PageCallbacks {
    private final WebView webView;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Méthodes d'état : seule la dernière valeur compte tant que la page n'est pas prête.
    private static final List<String> STATE_METHODS = Arrays.asList("onSpeechState", "onTtsState", "onWakeState",
            "onPhoneAccess", "onListenState");
    private static final String RESULT_METHOD = "onSpeechResult";

    private static final class Pending {
        final String method;
        final String script;

        Pending(String method, String script) {
            this.method = method;
            this.script = script;
        }
    }

    private final List<Pending> queue = new ArrayList<>();
    private boolean ready;

    PageCallbacks(WebView webView) {
        this.webView = webView;
    }

    /** Appelable depuis n'importe quel fil. {@code jsArguments} est du JavaScript déjà encodé. */
    void call(String method, String jsArguments) {
        final String script = "window.clovisNative && window.clovisNative." + method + "(" + jsArguments + ");";
        main.post(() -> {
            if (ready) {
                webView.evaluateJavascript(script, null);
            } else {
                enqueue(method, script);
            }
        });
    }

    /** Comme {@link #call}, mais jamais mis en file : perdu si la page n'est pas prête (niveau sonore, valeur éphémère). */
    void callIfReady(String method, String jsArguments) {
        final String script = "window.clovisNative && window.clovisNative." + method
                + " && window.clovisNative." + method + "(" + jsArguments + ");";
        main.post(() -> {
            if (ready) {
                webView.evaluateJavascript(script, null);
            }
        });
    }

    /** File d'attente : un état remplace l'état précédent du même nom ; jamais de dédoublonnage des résultats vocaux. */
    private void enqueue(String method, String script) {
        if (STATE_METHODS.contains(method)) {
            queue.removeIf(item -> item.method.equals(method));
        } else if (!RESULT_METHOD.equals(method) && !queue.isEmpty()
                && queue.get(queue.size() - 1).script.equals(script)) {
            return;
        }
        queue.add(new Pending(method, script));
    }

    void callWithText(String method, String text) {
        call(method, JSONObject.quote(text == null ? "" : text));
    }

    void callWithJson(String method, JSONObject json) {
        call(method, json.toString());
    }

    void markReady() {
        main.post(() -> {
            ready = true;
            for (Pending item : queue) {
                webView.evaluateJavascript(item.script, null);
            }
            queue.clear();
        });
    }

    void markNotReady() {
        main.post(() -> ready = false);
    }
}
