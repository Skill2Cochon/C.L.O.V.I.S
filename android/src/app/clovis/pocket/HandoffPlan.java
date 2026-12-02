package app.clovis.pocket;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Passation des données, décisions de l'app (java pur, aucune classe Android ; cahier notes internes
 * § 4.1, § 4.5, § 5.3 à § 5.5). Appelée par ServerHostChooser, HandoffImport et ServerLauncher (version B). Aucun journal ici : les raisons sont des codes courts, jamais
 * un nom de fichier ni une valeur.
 */
final class HandoffPlan {
    /** Premier niveau copié : miroir EXACT de TOP_FILES dans clovis/handoff_files.py (un test compare les deux textes). */
    static final List<String> TOP_FILES = Arrays.asList(
            "config.json", "memory.json", "people.json", "style.json", "notes.json", "reminders.json", "routines.json",
            "routines-events.json", "routines.json.bad", "self.json", "intro.json", "listen-notes.json",
            "listen-notes.json.bad", "access.json", "copilot.json", "notif_ledger.json", "notif_ledger.salt", "google.json",
            "pc_link_etat.json");
    /** Journal : un fichier par jour, sous `journal/`. Miroir de _JOURNAL (Python). */
    static final String JOURNAL_PATTERN = "[0-9]{4}-[0-9]{2}-[0-9]{2}\\.jsonl";
    /** Topo : un MP3 par jour, sous `topo/`. Miroir de _MP3 (Python). */
    static final String MP3_PATTERN = "topo-[0-9]{4}-[0-9]{2}-[0-9]{2}\\.mp3";
    /** Seul autre fichier de `topo/`. */
    static final String TOPO_STATE = "state.json";
    /** Morceaux de la copie : 1 Mio, comme CHUNK_MAX du serveur. */
    static final long CHUNK = 1024L * 1024;

    static final String TITLE = UiText.t("handoff_title", "Copier tes données dans Clovis ?");
    static final String BUTTON_YES = UiText.t("copy", "Copier");
    static final String BUTTON_NO = UiText.t("not_now", "Pas maintenant");
    /** Échec, Termux répond déjà : rien n'a changé. */
    static final String FAILED = UiText.t("handoff_failed", "La copie n'a pas abouti. Rien n'a changé.");
    /** Échec, Termux ne répond pas encore : l'app le relance (surveillance), on ne promet pas « rien n'a changé ». */
    static final String FAILED_SOON = UiText.t("handoff_failed_soon", "La copie n'a pas abouti. Clovis revient dans un instant.");
    /** Copie complète mais mise en place impossible : Clovis reste sur Termux (relance surveillée). */
    static final String PLACE_FAILED = UiText.t("handoff_place_failed", "La copie n'a pas pu être mise en place. Clovis reste sur Termux.");
    /** Mode Termux, vérification en délai ou hôte inattendu : jamais la boîte d'essai à la place de la copie. */
    static final String TERMUX_SILENT = UiText.t("handoff_termux_silent", "Termux ne répond pas. Réessaie dans un instant.");
    static final String NEEDS_TERMUX = UiText.t("handoff_needs_termux", "Pour copier, Clovis doit pouvoir relancer Termux : accorde-lui « Exécuter des commandes ».");
    static final String STRAY_SERVER = UiText.t("handoff_stray_server", "Le serveur intégré s'arrête encore. Réessaie dans un instant.");

    /** Raisons codées d'une décision refusée (§ 4.1 a, b, c, puis la place libre). */
    static final String REASON_MODE = "mode";
    static final String REASON_PROCESS = "processus";
    static final String REASON_HOST = "hote";
    static final String REASON_SPACE = "place";
    /** L'app ne sait pas relancer Termux (autorisation RUN_COMMAND ou Termux absent) : pas de boîte de la copie. */
    static final String REASON_RELAUNCH = "relance";

    /** Vue d'attente pendant la copie (la vue native de MainActivity, sans bouton qui relance un serveur). */
    static final String TITLE_BUSY = UiText.t("handoff_busy_title", "Clovis est en préparation");
    static final String DETAIL_BUSY = UiText.t("handoff_busy_detail", "Je copie tes données depuis Termux. Clovis ne répond pas pendant ce temps.");
    /** Un changement de serveur demandé pendant la copie est refusé. */
    static final String REFUSED_BUSY = UiText.t("handoff_refused_busy", "Copie en cours : réessaie dans un instant.");
    static final String STARTED = UiText.t("handoff_started", "Copie lancée : Clovis ne répond pas pendant ce temps.");
    /** Après une passation réussie dont le résultat dit « colle » (client Google collé à la main). */
    static final String RECONNECT_GOOGLE = UiText.t("handoff_reconnect_google", "Tu devras reconnecter Google une fois.");
    static final String RETURN_QUESTION = UiText.t("handoff_return_question", "Revenir au serveur Termux ?");
    /** Attente du port 8765 libre (§ 4.5) après un `finish` réussi, avant de poser `.complet`. */
    static final long PORT_FREE_SUCCESS_MS = 15_000L;
    /** Un retour forcé du serveur intégré (port tenu) dans ce délai après le jour J, face à Termux, est un retour à Termux. */
    static final long RETURN_WINDOW_MS = 10 * 60 * 1000L;

    private static final Pattern JOURNAL = Pattern.compile(JOURNAL_PATTERN);
    private static final Pattern MP3 = Pattern.compile(MP3_PATTERN);
    /** Critères § 5.4 : présence d'un de ces fichiers (ou d'un jour de journal) dans le dossier d'arrivée. */
    private static final List<String> TRIAL_NAMES = Arrays.asList("memory.json", "people.json", "style.json",
            "google.json", "notes.json", "reminders.json", "routines.json", "self.json", "listen-notes.json");
    private static final String BASE_HEAD = UiText.t("handoff_base_head", "Ta mémoire, ton style, ta connexion Google et tes réglages sont copiés depuis Termux.");
    private static final String BASE_HEAD_NO_GOOGLE = UiText.t("handoff_base_head_no_google", "Ta mémoire, ton style et tes réglages sont copiés depuis Termux.");
    private static final String UNTOUCHED = UiText.t("handoff_untouched", "Rien n'y est effacé.");
    private static final String RECONNECT = UiText.t("handoff_reconnect_google", "Tu devras reconnecter Google une fois.");
    private static final String SILENT = UiText.t("handoff_silent", "Clovis ne répond pas pendant la copie.");
    private static final String TRIAL = UiText.t("handoff_trial", "Les données de l'essai du serveur intégré seront mises de côté, pas effacées.");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private HandoffPlan() {
    }

    // ------------------------------------------------------------------ noms

    /** Nom d'un fichier de la passation : liste blanche, ASCII, `journal/` et `topo/` seuls sous-dossiers. */
    static boolean validName(String name) {
        if (name == null) {
            return false;
        }
        if (name.startsWith("journal/")) {
            return JOURNAL.matcher(name.substring(8)).matches();
        }
        if (name.startsWith("topo/")) {
            String leaf = name.substring(5);
            return TOPO_STATE.equals(leaf) || MP3.matcher(leaf).matches();
        }
        return TOP_FILES.contains(name);
    }

    // ------------------------------------------------------------------ préconditions

    /** Verdict : `ok`, sinon `reason` = code court (mode, processus, hote, place) ; jamais de texte libre. */
    static final class Decision {
        final boolean ok;
        final String reason;

        Decision(boolean ok, String reason) {
            this.ok = ok;
            this.reason = reason;
        }
    }

    /**
     * § 4.1 (a) mode `termux`, (b) processus `:serveur` absent, (c) le serveur du port répond `host: termux` (null =
     * pas de réponse), (f) l'app sait relancer Termux (autorisation RUN_COMMAND accordée ET Termux installé : sinon la copie
     * arrêterait Termux sans pouvoir le rendre). Premier échec dans cet ordre ; (f) est jugée en dernier.
     */
    static Decision preconditions(String mode, boolean serverProcessAlive, String hostAnswer, boolean canRelaunch) {
        if (!ServerLauncherCore.MODE_TERMUX.equals(mode)) {
            return new Decision(false, REASON_MODE);
        }
        if (serverProcessAlive) {
            return new Decision(false, REASON_PROCESS);
        }
        if (!ServerLauncherCore.MODE_TERMUX.equals(hostAnswer)) {
            return new Decision(false, REASON_HOST);
        }
        if (!canRelaunch) {
            return new Decision(false, REASON_RELAUNCH);
        }
        return new Decision(true, null);
    }

    /**
     * Mode Termux, aucun jour J, la boîte de la copie n'est pas proposée : le message court à montrer (jamais la boîte
     * d'essai à la place, constat 8). `decision` null = vérification en délai. Plus d'essai intégré sans copie depuis le mode
     * Termux : c'est écrit (cahier § 12).
     */
    static String noCopyMessage(Decision decision) {
        if (decision == null || REASON_HOST.equals(decision.reason)) {
            return TERMUX_SILENT;
        }
        if (REASON_RELAUNCH.equals(decision.reason)) {
            return NEEDS_TERMUX;
        }
        return STRAY_SERVER;
    }

    /** § 4.1 (e) : place libre au moins égale à 2 × la taille annoncée (une taille négative est refusée). */
    static Decision space(long freeBytes, long totalBytes) {
        boolean ok = totalBytes >= 0 && totalBytes <= HandoffWire.MAX_TOTAL && freeBytes >= 2 * totalBytes;
        return new Decision(ok, ok ? null : REASON_SPACE);
    }

    // ------------------------------------------------------------------ dossier d'arrivée (§ 5.4)

    /**
     * Le dossier d'arrivée porte-t-il des données ? `names` = noms présents (premier niveau, et `journal/…` pour un jour
     * de journal) ; `onboardingDone` = valeur du seul champ lu de config.json (null si absent). Vrai = une phrase de
     * plus dans la boîte ; JAMAIS un refus : le dossier est mis de côté dans tous les cas.
     */
    static boolean trialHasData(Collection<String> names, String onboardingDone) {
        if ("on".equals(onboardingDone)) {
            return true;
        }
        for (String name : names) {
            if (TRIAL_NAMES.contains(name)
                    || (name != null && name.startsWith("journal/") && JOURNAL.matcher(name.substring(8)).matches())) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ textes (§ 5.3, § 5.5)

    /**
     * Texte de la boîte. `google` : « copie » (texte plein), « colle » (« ta connexion Google » retiré, « Tu devras
     * reconnecter Google une fois. » ajouté), « absent » (« ta connexion Google » retiré, rien d'ajouté). Toute autre
     * valeur compte comme « colle » (ne jamais promettre une connexion qui n'est pas copiée). `trialData` ajoute la
     * phrase de l'essai, en dernier.
     */
    static String dialogText(String google, boolean trialData) {
        boolean copied = "copie".equals(google);
        boolean absent = "absent".equals(google);
        StringBuilder text = new StringBuilder(copied ? BASE_HEAD : BASE_HEAD_NO_GOOGLE).append(' ').append(UNTOUCHED);
        if (!copied && !absent) {
            text.append(' ').append(RECONNECT);
        }
        text.append(' ').append(SILENT);
        if (trialData) {
            text.append(' ').append(TRIAL);
        }
        return text.toString();
    }

    /** Date du jour J, « jj/mm/aaaa » (fuseau donné). */
    static String formatDay(long epochMs, ZoneId zone) {
        return DAY.format(Instant.ofEpochMilli(epochMs).atZone(zone));
    }

    /** § 5.5 : phrase de tout retour à Termux après une passation réussie ; sans date lisible, la phrase sans date. */
    static String returnPhrase(String day) {
        if (day == null || !day.matches("\\d{2}/\\d{2}/\\d{4}")) {
            return UiText.t("handoff_returned", "Clovis est revenu sur Termux.");
        }
        return UiText.t("handoff_returned_with_day", "Clovis est revenu sur Termux, avec tes données du %1$s.", day);
    }

    // ------------------------------------------------------------------ boîte de la copie (§ 4.1, § 5.3)

    /** La boîte de la copie est-elle seulement concevable ? Mode `termux` et AUCUNE passation réussie (jour J absent). */
    static boolean mayOfferCopy(String mode, long handoffDayMs) {
        return ServerLauncherCore.MODE_TERMUX.equals(mode) && handoffDayMs <= 0;
    }

    /** La boîte de la copie remplace la boîte existante : mode, jour J absent ET préconditions § 4.1 a, b, c vraies. */
    static boolean offersCopy(String mode, long handoffDayMs, Decision preconditions) {
        return mayOfferCopy(mode, handoffDayMs) && preconditions != null && preconditions.ok;
    }

    /** Réponse de l'utilisateur : « Copier » lance la copie (un appel), « Pas maintenant » ne fait RIEN (aucun appel). */
    static boolean answer(boolean copy, Runnable start) {
        if (copy && start != null) {
            start.run();
            return true;
        }
        return false;
    }

    /**
     * Message après coup selon le mot `google` de la réponse d'ouverture : « colle » = « Tu devras reconnecter Google une
     * fois. » ; « copie » et « absent » = rien (null) ; toute autre valeur compte comme « colle » (comme dialogText).
     */
    static String afterCopyNote(String google) {
        return "copie".equals(google) || "absent".equals(google) ? null : RECONNECT_GOOGLE;
    }

    /** Boîte de retour (§ 5.5) : sans passation réussie, le texte 1.73 inchangé ; sinon la date du jour J en plus. */
    static String returnQuestion(long handoffDayMs, ZoneId zone) {
        return handoffDayMs <= 0 ? RETURN_QUESTION
                : RETURN_QUESTION + " " + UiText.t("handoff_find_data", "Tu retrouveras tes données du %1$s.", formatDay(handoffDayMs, zone));
    }

    /** Phrase d'un retour à Termux (boîte, portes, notification du retour forcé) ; null sans passation réussie. */
    static String returnNotice(long handoffDayMs, ZoneId zone) {
        return handoffDayMs <= 0 ? null : returnPhrase(formatDay(handoffDayMs, zone));
    }

    /**
     * Constat 5 : le serveur intégré vient d'abandonner (port tenu). Retour forcé à Termux SEULEMENT si une passation a
     * réussi, il y a au plus 10 minutes, et que l'occupant du port répond `host: termux`.
     */
    static boolean forceAfterAbandon(long handoffDayMs, long nowMs, String hostAnswer) {
        return handoffDayMs > 0 && nowMs >= handoffDayMs && nowMs - handoffDayMs <= RETURN_WINDOW_MS
                && ServerLauncherCore.MODE_TERMUX.equals(hostAnswer);
    }

    /**
     * Constat 11 : un seul message par porte. Le retour à Termux après une passation dit la phrase datée (donnée par
     * `switchTo` quand Termux répond) ; la porte se tait alors, sinon elle garde son message d'origine.
     */
    static String doorToast(String own, String targetMode, long handoffDayMs) {
        return ServerLauncherCore.MODE_TERMUX.equals(targetMode) && handoffDayMs > 0 ? null : own;
    }

    // ------------------------------------------------------------------ attente du port (§ 4.5)

    /**
     * Attend que `busy` devienne faux : vrai dès qu'il l'est, faux si `maxMs` est écoulé. Horloge et pause injectées
     * (le banc ne dort pas). Un dernier contrôle est fait à l'échéance.
     */
    static boolean waitFree(BooleanSupplier busy, long maxMs, long stepMs, LongSupplier nowMs, LongConsumer pause) {
        long deadline = nowMs.getAsLong() + maxMs;
        while (busy.getAsBoolean()) {
            if (nowMs.getAsLong() >= deadline) {
                return false;
            }
            pause.accept(stepMs);
        }
        return true;
    }

    // ------------------------------------------------------------------ lignes de journal (forme de handoff_files.describe)

    /** « nom, N octets » et, si le nombre d'entrées est connu (>= 0), « , K entrées ». `name` : liste blanche de premier niveau. */
    static String countLine(String name, long size, int entries) {
        return name + ", " + size + " octets" + (entries < 0 ? "" : ", " + entries + " entrées");
    }

    static String journalLine(long days, long bytes) {
        return "journal, " + days + " jours, " + bytes + " octets";
    }

    static String topoLine(long files, long bytes) {
        return "topo, " + files + " fichiers, " + bytes + " octets";
    }

    static String settingsLine(String digest12) {
        return "réglages, empreinte " + digest12;
    }

    static String googleLine(String google) {
        return "copie".equals(google) ? "google, copié" : "absent".equals(google) ? null : "google, client collé, non copié";
    }

    /** Bilan : toutes les empreintes sont égales (verifyAll vrai avant `finish`). */
    static String summaryLine(int files, long bytes, int ignored) {
        return "passation : " + files + " fichiers, " + bytes + " octets, empreintes égales " + files + "/" + files + ", "
                + ignored + " ignorés";
    }

    // ------------------------------------------------------------------ reprise (§ 4.5)

    /** Plan d'un nouvel essai : fichiers gardés, effacés, à télécharger (noms, ordre stable). */
    static final class Resume {
        final List<String> keep;
        final List<String> delete;
        final List<HandoffWire.Entry> download;

        Resume(List<String> keep, List<String> delete, List<HandoffWire.Entry> download) {
            this.keep = Collections.unmodifiableList(keep);
            this.delete = Collections.unmodifiableList(delete);
            this.download = Collections.unmodifiableList(download);
        }
    }

    /**
     * `local` = fichiers COMPLETS déjà présents dans le dossier temporaire, avec la taille et l'empreinte REFAITES par
     * l'app (jamais un `.part` : il est toujours repris de zéro). `manifest` = celui de la nouvelle session. Gardé :
     * même nom, même taille, même empreinte. Effacé : absent du manifeste, ou nom hors liste blanche. À télécharger :
     * tout le reste du manifeste, dans l'ordre du manifeste (un fichier présent mais différent est retéléchargé).
     */
    static Resume resume(List<HandoffWire.Entry> local, List<HandoffWire.Entry> manifest) {
        Map<String, HandoffWire.Entry> wanted = new HashMap<>();
        for (HandoffWire.Entry e : manifest) {
            wanted.put(e.name, e);
        }
        List<String> keep = new ArrayList<>();
        List<String> delete = new ArrayList<>();
        Map<String, Boolean> kept = new HashMap<>();
        for (HandoffWire.Entry have : local) {
            HandoffWire.Entry want = wanted.get(have.name);
            if (want == null || !validName(have.name)) {
                delete.add(have.name);
            } else if (want.size == have.size && want.sha256.equals(have.sha256)) {
                keep.add(have.name);
                kept.put(have.name, Boolean.TRUE);
            }
        }
        List<HandoffWire.Entry> download = new ArrayList<>();
        for (HandoffWire.Entry e : manifest) {
            if (!kept.containsKey(e.name)) {
                download.add(e);
            }
        }
        Collections.sort(keep);
        Collections.sort(delete);
        return new Resume(keep, delete, download);
    }

    // ------------------------------------------------------------------ morceaux

    /** Découpage d'un fichier en morceaux (offset, longueur) de 1 Mio au plus ; un fichier vide n'a aucun morceau. */
    static List<long[]> chunks(long size) {
        List<long[]> out = new ArrayList<>();
        for (long offset = 0; offset < size; offset += CHUNK) {
            out.add(new long[] {offset, Math.min(CHUNK, size - offset)});
        }
        return out;
    }
}
