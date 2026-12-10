package app.clovis.pocket;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Décision pure de l'état de contrôle visuel et de priorité utilisateur (2.15).
 * Aucune dépendance Android : vérifiable sur PC par {@code AuraSpecCheck}.
 */
final class ControlState {
    static final long BRIDGE_LEASE_MS = 15_000L;
    static final long USER_STOP_BARRIER_MS = 3_000L;

    private static final Set<String> SCREEN_TOOLS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "read_screen", "tap", "swipe", "type_text", "press",
            "open_app", "open_link", "call", "device", "screenshot", "wait",
            ScreenRoutes.STATE, ScreenRoutes.TAP, ScreenRoutes.SWIPE, ScreenRoutes.TEXT,
            ScreenRoutes.GLOBAL, ScreenRoutes.KEY, ScreenRoutes.APP, ScreenRoutes.LINK,
            ScreenRoutes.CALL, ScreenRoutes.SCREENSHOT)));

    static final class View {
        final boolean showAura;
        final boolean showNotice;
        final boolean screenControl;
        final boolean blockScreenActions;
        final String tool;

        View(boolean showAura, boolean showNotice, boolean screenControl, boolean blockScreenActions, String tool) {
            this.showAura = showAura;
            this.showNotice = showNotice;
            this.screenControl = screenControl;
            this.blockScreenActions = blockScreenActions;
            this.tool = tool == null ? "" : tool;
        }
    }

    private ControlState() {
    }

    static boolean isScreenTool(String tool) {
        return tool != null && SCREEN_TOOLS.contains(tool);
    }

    static View decide(boolean serverBusy, boolean serverAwaiting, String serverTool,
                       long bridgeUntilMs, long previewUntilMs, long stoppedUntilMs, long nowMs) {
        boolean suppressed = nowMs < stoppedUntilMs;
        boolean bridgeActive = !suppressed && nowMs < bridgeUntilMs;
        boolean previewActive = nowMs < previewUntilMs;
        boolean workActive = !suppressed && (bridgeActive || serverBusy);
        boolean showAura = previewActive || (workActive && (!serverAwaiting || bridgeActive));
        boolean showNotice = workActive;
        boolean screenControl = !suppressed && (bridgeActive || (serverBusy && isScreenTool(serverTool)));
        boolean blockScreenActions = suppressed;
        return new View(showAura, showNotice, screenControl, blockScreenActions, serverTool);
    }
}
