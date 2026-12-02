package app.clovis.pocket;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Photo immuable de l'état de l'écoute pour la page (1.36, lot 3b) : nombres, états et drapeaux seulement, jamais un mot
 * entendu, un résumé ni une citation. Java pur. Le fil de la boucle la publie, les autres fils la lisent.
 */
final class ListenView {
    static final ListenView IDLE = new ListenView(ListenState.State.IDLE.name(), false, 0L, 0, 0, 0, 0);

    final String state;
    final boolean call;
    final long elapsedMs;
    final int sent;
    final int pending;
    final int untranscribed;
    final int rejected;

    ListenView(String state, boolean call, long elapsedMs, int sent, int pending, int untranscribed, int rejected) {
        this.state = state;
        this.call = call;
        this.elapsedMs = elapsedMs;
        this.sent = sent;
        this.pending = pending;
        this.untranscribed = untranscribed;
        this.rejected = rejected;
    }

    static ListenView of(ListenLoop loop, long nowMs) {
        boolean active = loop.busy();
        return new ListenView(loop.state().name(), loop.state.call(), active ? Math.max(0L, nowMs - loop.startMs) : 0L,
                loop.sentSlices(), loop.pendingSlices(), loop.untranscribed(), loop.rejectedSlices());
    }

    /** Écoute effective : le micro est tenu et Clovis se tait. */
    boolean listening() {
        return ListenState.State.ROOM.name().equals(state) || ListenState.State.CALL.name().equals(state);
    }

    String toJson(boolean enabled) {
        return BridgeJson.write(toMap(enabled));
    }

    Map<String, Object> toMap(boolean enabled) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", enabled);
        m.put("state", state);
        m.put("call", call);
        m.put("listening", listening());
        m.put("elapsed_s", elapsedMs / 1000L);
        m.put("sent", (long) sent);
        m.put("pending", (long) pending);
        m.put("untranscribed", (long) untranscribed);
        m.put("rejected", (long) rejected);
        return m;
    }
}
