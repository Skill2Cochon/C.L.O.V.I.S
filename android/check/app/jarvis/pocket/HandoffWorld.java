package app.jarvis.pocket;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Monde simulé du banc {@link HandoffImportCheck} (java pur) : un Termux (répond 200, gelé, libre, relancé), le port, le
 * disque réel (java.nio), les préférences durables, une horloge virtuelle (les attentes ne dorment pas) et le faux serveur
 * de passation. Il joue le rôle de {@link HandoffFlow.Env}. La mort de l'appli est simulée par {@link Death} (un Error,
 * jamais rattrapé par le code testé) au n-ième geste : ensuite TOUT geste lève {@link Death} (aucun {@code finally} ne
 * change plus rien, comme dans un vrai processus tué). {@link #restart} = nouveau départ avec les MÊMES préférences et le
 * MÊME disque. Données factices seulement.
 */
final class HandoffWorld implements HandoffFlow.Env {
    /** La mort du processus : aucun {@code catch} du code testé ne l'attrape. */
    static final class Death extends Error {
        Death() {
            super("mort simulée", null, false, false);
        }
    }

    static final String MP3 = "topo/topo-2026-12-01.mp3";

    // ---- ce qui survit à la mort de l'appli
    final Path home;
    final Map<String, Object> prefs = new HashMap<>();
    final long[] t = {HandoffKit.NOW};
    boolean termuxUp = true;
    long upAt;
    long frozenUntil = -1;
    long heldUntil = -1;
    int launches;
    int ignoreLaunches;
    String launchError;
    boolean started;
    boolean serverAlive;
    boolean stuckServer;
    int stops;
    int enters;
    final List<String> events = new ArrayList<>();
    final List<String> messages = new ArrayList<>();
    final List<String> logs = new ArrayList<>();
    final List<Boolean> activeAtSpawn = new ArrayList<>();
    String sessionFault = "";
    int sessionFaultAt = 1;
    int freezeMs = 3000;
    /** Délai entre la demande de lancement et la première réponse 200 de Termux. */
    long bootMs = 3000;
    long smallMp3;
    /** Panne persistante du disque : reçoit « op nom ... » ; vrai = IOException. */
    Predicate<String> fsFault = op -> false;
    /** Appelé à chaque pause une fois l'heure atteinte (pour lever le drapeau en pleine surveillance). */
    long hookAt = Long.MAX_VALUE;
    Runnable hook;

    // ---- ce qui meurt avec le processus
    boolean active;
    boolean watching;
    boolean dead;
    int calls;
    int dieAt;
    HandoffDeathFs fs;
    HandoffStore store;
    HandoffSession.Result last;

    HandoffWorld(Path base) throws IOException {
        this.home = HandoffKit.home(base);
        newProcess(0);
    }

    /** Nouveau processus : mêmes préférences, même disque, mêmes monde et horloge. */
    void newProcess(int dieAt) {
        if (fs != null) {
            fs.closeAll();   // le processus mort a rendu ses descripteurs
        }
        active = false;
        watching = false;
        dead = false;
        calls = 0;
        this.dieAt = dieAt;
        fs = new HandoffDeathFs(this);
        store = new HandoffStore(home, fs);
    }

    /** Redémarrage après une mort : le disque est sain, le serveur intégré (s'il a été lancé) vit encore. */
    void restart() {
        newProcess(0);
        fsFault = op -> false;
        serverAlive = started;
        t[0] += 1000;
    }

    void tick() {
        if (dead) {
            throw new Death();
        }
        if (++calls == dieAt) {
            dead = true;
            throw new Death();
        }
    }

    // ------------------------------------------------------------------ le port

    private HandoffFlow.Probe portState() {
        if (t[0] < heldUntil) {
            return HandoffFlow.Probe.OCCUPE;
        }
        if (termuxUp && t[0] >= upAt) {
            return HandoffFlow.Probe.REPOND_200;
        }
        return t[0] < frozenUntil ? HandoffFlow.Probe.OCCUPE : HandoffFlow.Probe.LIBRE;
    }

    /** L'état du port, sans geste simulé (pour les constats du banc). */
    HandoffFlow.Probe state() {
        return portState();
    }

    @Override
    public HandoffFlow.Probe probe() {
        tick();
        HandoffFlow.Probe p = portState();
        if (p == HandoffFlow.Probe.LIBRE && !events.contains("libre") && events.contains("finish")) {
            events.add("libre");
        }
        return p;
    }

    @Override
    public String launchTermux() {
        tick();
        launches++;
        if (launchError != null) {
            return launchError;
        }
        if (ignoreLaunches > 0) {
            ignoreLaunches--;
        } else if (portState() == HandoffFlow.Probe.LIBRE) {
            termuxUp = true;
            upAt = t[0] + bootMs;
        }
        return null;
    }

    // ------------------------------------------------------------------ session (transport : le faux serveur, avec la mort)

    @Override
    public HandoffSession.Result runSession() {
        tick();
        final HandoffFakeServer server = new HandoffFakeServer(t);
        if (smallMp3 > 0) {
            server.files.put(MP3, new byte[(int) smallMp3]);
        }
        server.fault = sessionFault;
        server.faultAt = sessionFaultAt;
        HandoffSession.Transport transport = (path, headers, body, timeoutMs) -> {
            tick();
            HandoffSession.Reply reply = server.post(path, headers, body, timeoutMs);
            if (path.endsWith("finish")) {   // 200 ou 409 : le serveur Termux s'arrête, le port reste tenu un moment
                termuxUp = false;
                frozenUntil = t[0] + freezeMs;
                if (!path.isEmpty() && reply.status == 200) {
                    events.add("finish");
                }
            }
            return reply;
        };
        long[] counter = {0};
        last = new HandoffSession(transport, () -> t[0] += 50, () -> String.format("%032x", ++counter[0] + t[0]), store,
                HandoffFakeServer.BRIDGE, HandoffFakeServer.PAIR, () -> Long.MAX_VALUE / 4).run();
        return last;
    }

    // ------------------------------------------------------------------ préférences, mode, drapeau

    @Override
    public HandoffStore store() {
        return store;
    }

    @Override
    public boolean active() {
        return active;
    }

    @Override
    public void setActive(boolean on) {
        tick();
        active = on;
    }

    @Override
    public boolean running() {
        tick();
        return Boolean.TRUE.equals(prefs.get("running"));
    }

    @Override
    public boolean setRunning(boolean on) {
        tick();
        if (on) {
            prefs.put("running", true);
        } else {
            prefs.remove("running");
            events.add("unrun");
        }
        return true;
    }

    @Override
    public boolean resumeBanned() {
        tick();
        return Boolean.TRUE.equals(prefs.get("banned"));
    }

    @Override
    public void setResumeBanned(boolean on) {
        tick();
        if (on) {
            prefs.put("banned", true);
        } else {
            prefs.remove("banned");
        }
    }

    @Override
    public String mode() {
        tick();
        return (String) prefs.getOrDefault("mode", "termux");
    }

    @Override
    public void setMode(String mode) {
        tick();
        prefs.put("mode", mode);
    }

    @Override
    public boolean serverAlive() {
        tick();
        return serverAlive;
    }

    @Override
    public void stopServer() {
        tick();
        stops++;
        events.add("stop");
        serverAlive = stuckServer;
    }

    @Override
    public void enterApp(long dayMs, boolean overwriteDay, boolean start) {
        tick();
        if (overwriteDay || !prefs.containsKey("day")) {
            prefs.put("day", dayMs);
        }
        prefs.put("mode", "app");
        enters++;
        events.add("enter");
        if (start) {
            started = true;
            serverAlive = true;
        }
    }

    // ------------------------------------------------------------------ temps, messages, surveillance

    @Override
    public long elapsedMs() {
        return t[0];
    }

    @Override
    public long wallMs() {
        return t[0];
    }

    @Override
    public void sleep(long ms) {
        tick();
        t[0] += ms;
        if (hook != null && t[0] >= hookAt) {
            Runnable h = hook;
            hook = null;
            h.run();
        }
    }

    @Override
    public void counts(HandoffSession.Result result) {
        tick();
    }

    @Override
    public void message(String text) {
        if (dead) {
            throw new Death();
        }
        messages.add(text);
    }

    @Override
    public void log(String line) {
        logs.add(line);
    }

    @Override
    public void spawnWatch(boolean force, HandoffFlow.WatchBody body) {
        tick();
        if (!force && watching) {
            return;
        }
        activeAtSpawn.add(active);
        watching = true;
        try {
            body.run(() -> false);   // sur un fil à lui en vrai ; en ligne ici (horloge virtuelle)
        } finally {
            watching = false;
        }
    }

    /** Le test d'entrée de `ensure` (ServerLauncher) : quelque chose à rattraper ? */
    boolean wanted() {
        return !active && (Boolean.TRUE.equals(prefs.get("running"))
                || (store.resumePending() && !Boolean.TRUE.equals(prefs.get("banned"))) || store.leftoverMark());
    }

    // ------------------------------------------------------------------ constats sur le disque

    boolean exists(String rel) {
        return Files.exists(home.resolve(rel));
    }

    String read(String rel) throws IOException {
        return HandoffKit.read(home.resolve(rel));
    }
}
