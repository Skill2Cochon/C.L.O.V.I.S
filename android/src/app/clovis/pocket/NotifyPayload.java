package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Corps de {@code POST /api/copilot/notify} (§5.2), immuable. Les bornes du contrat sont appliquées à la construction :
 * 15 lignes au plus (les plus récentes), 400 caractères par texte, 120 pour le titre et la conversation. Le texte reste sur
 * le téléphone (serveur local) ; il n'est jamais journalisé. Seul {@link #toJson()} utilise org.json.
 */
final class NotifyPayload {
    static final int MAX_MESSAGES = 15;
    static final int MAX_TEXT = 400;
    static final int MAX_TITLE = 120;

    /** Une ligne de conversation ; {@code self} vrai = message de l'utilisateur. */
    static final class Line {
        final String sender, text;
        final long time;
        final boolean self;

        Line(String sender, String text, long time, boolean self) {
            this.sender = clip(sender, MAX_TITLE);
            this.text = clip(text, MAX_TEXT);
            this.time = time;
            this.self = self;
        }
    }

    final String event, key, pkg, tag, title, text, conversation;
    final long postedAt;
    final boolean group;
    final List<Line> lines;

    private NotifyPayload(String event, String key, String pkg, String tag, long postedAt, String title, String text,
                          String conversation, boolean group, List<Line> lines) {
        this.event = event;
        this.key = clip(key, 300);
        this.pkg = clip(pkg, 120);
        this.tag = clip(tag, 200);
        this.postedAt = postedAt;
        this.title = clip(title, MAX_TITLE);
        this.text = clip(text, MAX_TEXT);
        this.conversation = clip(conversation, MAX_TITLE);
        this.group = group;
        this.lines = lastLines(lines);
    }

    static NotifyPayload posted(String key, String pkg, String tag, long postedAt, String title, String text,
                                String conversation, boolean group, List<Line> lines) {
        return new NotifyPayload("posted", key, pkg, tag, postedAt, title, text, conversation, group, lines);
    }

    static NotifyPayload removed(String key, String pkg, String tag) {
        return new NotifyPayload("removed", key, pkg, tag, 0, "", "", "", false, Collections.emptyList());
    }

    static NotifyPayload call(String key, String pkg, long postedAt) {
        return new NotifyPayload("call", key, pkg, "", postedAt, "", "", "", false, Collections.emptyList());
    }

    /** Les {@link #MAX_MESSAGES} lignes les plus récentes (la liste arrive du plus ancien au plus récent). */
    static List<Line> lastLines(List<Line> all) {
        if (all == null || all.isEmpty()) {
            return Collections.emptyList();
        }
        int from = Math.max(0, all.size() - MAX_MESSAGES);
        return Collections.unmodifiableList(new ArrayList<>(all.subList(from, all.size())));
    }

    static String clip(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    JSONObject toJson() throws JSONException {
        JSONArray messages = new JSONArray();
        for (Line line : lines) {
            messages.put(new JSONObject().put("sender", line.sender).put("text", line.text).put("time", line.time)
                    .put("self", line.self));
        }
        return new JSONObject().put("event", event).put("key", key).put("package", pkg).put("tag", tag)
                .put("posted_at", postedAt).put("title", title).put("text", text).put("conversation", conversation)
                .put("group", group).put("messages", messages);
    }
}
