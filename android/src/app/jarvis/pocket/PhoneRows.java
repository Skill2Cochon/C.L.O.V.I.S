package app.jarvis.pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Lignes brutes lues par {@link PhoneActions} pour les routes de lecture (lot 3, L3). Java pur, immuables : les
 * valeurs Android (constantes de type, dates en ms) sont gardées telles quelles ; {@link BridgeFormat} les met au
 * format de Termux:API (dates locales, types en toutes lettres, tri, limite). Aucune de ces valeurs n'est journalisée.
 */
final class PhoneRows {
    private PhoneRows() {
    }

    /**
     * Une ligne de la table des numéros (CommonDataKinds.Phone : CONTACT_ID, NUMBER), comme ContactListAPI de
     * Termux:API la lit : `contactId` en int (Cursor.getInt, clé d'une SparseArray chez Termux).
     */
    static final class PhoneNumber {
        final int contactId;
        final String number;

        PhoneNumber(int contactId, String number) {
            this.contactId = contactId;
            this.number = orEmpty(number);
        }
    }

    /** Une fiche agrégée (ContactsContract.Contacts : _ID, DISPLAY_NAME). */
    static final class Person {
        final int id;
        final String name;

        Person(int id, String name) {
            this.id = id;
            this.name = name;      // null gardé : BridgeFormat.termuxContacts le passe à Contact (-> "")
        }
    }

    /** Une entrée du carnet rendue par /v1/contacts : une fiche Contacts et son numéro (règle de Termux:API). */
    static final class Contact {
        final String name;
        final String number;

        Contact(String name, String number) {
            this.name = orEmpty(name);
            this.number = orEmpty(number);
        }
    }

    /** Un appel (CallLog.Calls) : `type` = Calls.TYPE (1 à 7), `dateMs`, `durationS`, `simId` = PHONE_ACCOUNT_ID. */
    static final class Call {
        final String name;
        final String number;
        final int type;
        final long dateMs;
        final long durationS;
        final String simId;

        Call(String name, String number, int type, long dateMs, long durationS, String simId) {
            this.name = orEmpty(name);
            this.number = orEmpty(number);
            this.type = type;
            this.dateMs = dateMs;
            this.durationS = Math.max(0, durationS);
            this.simId = orEmpty(simId);
        }
    }

    /**
     * Un SMS (Telephony.Sms) : `id` = _ID, `sender` = nom du carnet pour `address` (vide si inconnu ou carnet
     * illisible), `type` = MESSAGE_TYPE (1 à 6), `dateMs`, `threadId`, `read`.
     */
    static final class Sms {
        final long id;
        final String address;
        final String sender;
        final int type;
        final String body;
        final long dateMs;
        final long threadId;
        final boolean read;

        Sms(long id, String address, String sender, int type, String body, long dateMs, long threadId, boolean read) {
            this.id = id;
            this.address = orEmpty(address);
            this.sender = orEmpty(sender);
            this.type = type;
            this.body = orEmpty(body);
            this.dateMs = dateMs;
            this.threadId = threadId;
            this.read = read;
        }

        /** Forme courte des bancs : _id 0, aucun nom de carnet. */
        Sms(String address, int type, String body, long dateMs, long threadId, boolean read) {
            this(0L, address, null, type, body, dateMs, threadId, read);
        }
    }

    /**
     * Une notification active (StatusBarNotification) : tag, Notification.getGroup(), EXTRA_TITLE, EXTRA_TEXT,
     * EXTRA_TEXT_LINES (liste vide = pas de lignes), Notification.when.
     */
    static final class Notice {
        final String key;
        final int id;
        final String tag;
        final String group;
        final String packageName;
        final String title;
        final String content;
        final List<String> lines;
        final long whenMs;

        Notice(String key, int id, String tag, String group, String packageName, String title, String content,
               List<String> lines, long whenMs) {
            this.key = orEmpty(key);
            this.id = id;
            this.tag = orEmpty(tag);
            this.group = orEmpty(group);
            this.packageName = orEmpty(packageName);
            this.title = orEmpty(title);
            this.content = orEmpty(content);
            List<String> copy = new ArrayList<>();
            if (lines != null) {
                for (String line : lines) {
                    copy.add(orEmpty(line));
                }
            }
            this.lines = Collections.unmodifiableList(copy);
            this.whenMs = whenMs;
        }

        /** Forme courte des bancs : aucun groupe. */
        Notice(String key, int id, String tag, String packageName, String title, String content, List<String> lines,
               long whenMs) {
            this(key, id, tag, null, packageName, title, content, lines, whenMs);
        }
    }

    static String orEmpty(String value) {
        return value == null ? "" : value;
    }
}
