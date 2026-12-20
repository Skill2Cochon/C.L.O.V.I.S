package app.clovis.pocket;

import java.util.Arrays;
import java.util.List;

/** Banc PC de {@link TopoGate} (1.51) : plage 07:00-12:00, reprise, sauvegarde, purge à 3, noms, vérification de la copie. */
public final class TopoGateCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        // Plage locale
        expect("06:59 hors plage", !TopoGate.inRange(6 * 60 + 59));
        expect("07:00 dans la plage", TopoGate.inRange(7 * 60));
        expect("11:59 dans la plage", TopoGate.inRange(11 * 60 + 59));
        expect("12:00 hors plage", !TopoGate.inRange(12 * 60));
        expect("00:01 hors plage", !TopoGate.inRange(1));
        // Heure et date locales d'un instant, avec décalage du téléphone (+60 min)
        long t = 1_795_863_600_000L;   // 2026-11-28T11:00:00Z
        expect("minute du jour avec décalage +60", TopoGate.minuteOfDay(t, 60) == 12 * 60);
        expect("minute du jour décalage 0", TopoGate.minuteOfDay(t, 0) == 11 * 60);
        expect("date locale", TopoGate.dateOf(t, 60).equals("2026-11-28"));
        // 1.71 : décalage local (sorti de TopoCoordinator) : borné à un fuseau réel (au plus 14 h), jamais en secondes
        expect("décalage local en minutes, dans les bornes", Math.abs(TopoGate.localOffsetMin(t)) <= 14 * 60);
        expect("date locale après minuit local", TopoGate.dateOf(t + 13 * 3600_000L, 60).equals("2026-11-29"));
        // Reprise
        expect("appel de 9 min : reprise 3 s avant", TopoGate.resumePosition(100, "appel", 9 * 60_000L) == 97);
        expect("appel de 10 min : plus de reprise reculée", TopoGate.resumePosition(100, "appel", 10 * 60_000L) == 100);
        expect("reprise jamais négative", TopoGate.resumePosition(1, "appel", 1000L) == 0);
        expect("autre cause : position gardée", TopoGate.resumePosition(100, "appui", 1000L) == 100);
        expect("reprise seule : appel < 10 min", TopoGate.autoResumes("appel", 9 * 60_000L));
        expect("pas de reprise seule : appel >= 10 min", !TopoGate.autoResumes("appel", 10 * 60_000L));
        expect("reprise seule : focus", TopoGate.autoResumes("focus", 5L));
        expect("reprise seule : clovis", TopoGate.autoResumes("clovis", 5L));
        expect("jamais seule : bruit", !TopoGate.autoResumes("bruit", 5L));
        expect("jamais seule : appui", !TopoGate.autoResumes("appui", 5L));
        expect("jamais seule : voix", !TopoGate.autoResumes("voix", 5L));
        expect("jamais seule : notification", !TopoGate.autoResumes("notification", 5L));
        expect("jamais seule : cause inconnue", !TopoGate.autoResumes("x", 5L));
        // Sauvegarde de position toutes les 5 s
        expect("pas de sauvegarde avant 5 s", !TopoGate.shouldSave(1000, 5999));
        expect("sauvegarde à 5 s", TopoGate.shouldSave(1000, 6000));
        // Report de la décision pendant la voix de Clovis ou un micro tenu par l'utilisateur : 30 s au plus
        expect("voix en cours à 0 s : reporté", TopoGate.defer(true, false, 0));
        expect("voix en cours à 29,9 s : reporté", TopoGate.defer(true, false, 29_999));
        expect("voix en cours à 30 s : on décide", !TopoGate.defer(true, false, 30_000));
        expect("pas de voix : on décide", !TopoGate.defer(false, false, 0));
        expect("micro tenu sans voix : reporté", TopoGate.defer(false, true, 0));
        expect("micro tenu à 30 s : on décide (l'app notifiera)", !TopoGate.defer(false, true, 30_000));
        // Reprise seule : seulement si le contexte est resté propre
        expect("reprise propre", TopoGate.mayAutoResume("normal", false, false, false, false, false));
        expect("fin d'appel en silencieux : pas de reprise", !TopoGate.mayAutoResume("silencieux", false, false, false, false, false));
        expect("fin d'appel en vibreur : pas de reprise", !TopoGate.mayAutoResume("vibreur", false, false, false, false, false));
        expect("fin d'appel verrouillé : pas de reprise", !TopoGate.mayAutoResume("normal", false, false, true, false, false));
        expect("Ne pas déranger : pas de reprise", !TopoGate.mayAutoResume("normal", true, false, false, false, false));
        expect("volume à 0 : pas de reprise", !TopoGate.mayAutoResume("normal", false, true, false, false, false));
        expect("écoute muette : pas de reprise", !TopoGate.mayAutoResume("normal", false, false, false, true, false));
        expect("fenêtre « parle » ou écoute de suite ouverte : pas de reprise après Clovis",
                !TopoGate.mayAutoResume("normal", false, false, false, false, true));
        // Noms et validations
        expect("nom de fichier", TopoGate.fileName("2026-11-28").equals("topo-2026-11-28.mp3"));
        expect("date valide", TopoGate.validDate("2026-11-28"));
        expect("date invalide (chemin)", !TopoGate.validDate("../2026-11-28") && !TopoGate.validDate("2026-1-28")
                && !TopoGate.validDate(null) && !TopoGate.validDate("2026-11-28x"));
        String sha = "ab".repeat(32);
        expect("empreinte valide", TopoGate.validSha(sha));
        expect("empreinte majuscule refusée", !TopoGate.validSha(sha.toUpperCase()));
        expect("empreinte courte refusée", !TopoGate.validSha("abc") && !TopoGate.validSha(null));
        expect("date d'un nom", "2026-11-28".equals(TopoGate.dateOfName("topo-2026-11-28.mp3"))
                && TopoGate.dateOfName("topo-2026-11-28.mp3.part") == null && TopoGate.dateOfName("x.mp3") == null);
        // Décisions « none » définitives : seulement « déjà joué » ; tout le reste peut changer dans la matinée
        expect("none définitif : déjà joué", TopoGate.finalNone("deja_joue"));
        expect("deja_propose n'est pas définitif (sonnerie remise plus tard)", !TopoGate.finalNone("deja_propose"));
        expect("trop_tot n'est pas définitif (le PC refait le topo)", !TopoGate.finalNone("trop_tot"));
        expect("veille, off, drive_scope, non_relie à retenter", !TopoGate.finalNone("veille") && !TopoGate.finalNone("off")
                && !TopoGate.finalNone("drive_scope") && !TopoGate.finalNone("non_relie"));
        expect("none à retenter : hors délai, absent, futur", !TopoGate.finalNone("hors_delai") && !TopoGate.finalNone("absent")
                && !TopoGate.finalNone("futur") && !TopoGate.finalNone(null));
        // Purge à 3
        List<String> five = Arrays.asList("topo-2026-11-24.mp3", "topo-2026-11-28.mp3", "topo-2026-11-26.mp3",
                "topo-2026-11-25.mp3", "topo-2026-11-27.mp3");
        List<String> purge = TopoGate.toPurge(five, 3);
        expect("5 copies : les 2 plus anciennes partent", purge.size() == 2 && purge.contains("topo-2026-11-24.mp3")
                && purge.contains("topo-2026-11-25.mp3"));
        expect("3 copies : rien ne part", TopoGate.toPurge(five.subList(0, 3), 3).isEmpty());
        List<String> mixed = Arrays.asList("topo-2026-11-28.mp3", "topo-2026-11-28.mp3.part", "autre.txt");
        List<String> strays = TopoGate.toPurge(mixed, 3);
        expect("restes .part et noms étrangers effacés", strays.size() == 2 && strays.contains("topo-2026-11-28.mp3.part")
                && strays.contains("autre.txt") && !strays.contains("topo-2026-11-28.mp3"));
        expect("liste vide", TopoGate.toPurge(Arrays.asList(), 3).isEmpty());
        // Vérification de la copie
        expect("copie conforme", TopoGate.verified(200_000, sha, 200_000, sha));
        expect("octets faux", !TopoGate.verified(199_999, sha, 200_000, sha));
        expect("empreinte fausse", !TopoGate.verified(200_000, "cd".repeat(32), 200_000, sha));
        expect("empreinte attendue invalide", !TopoGate.verified(200_000, "x", 200_000, "x"));
        expect("trop petit refusé", !TopoGate.verified(99_999, sha, 99_999, sha));
        expect("plafond de la copie", TopoGate.MAX_BYTES == 40L * 1024 * 1024
                && !TopoGate.verified(TopoGate.MAX_BYTES + 1, sha, TopoGate.MAX_BYTES + 1, sha));
        // 1.61 (D3) : un départ attend la fin de la voix, 30 s au plus
        expect("startNow : voix muette = vrai", TopoGate.startNow(false, 0L));
        expect("startNow : voix active 0 s = faux", !TopoGate.startNow(true, 0L));
        expect("startNow : voix active 29,9 s = faux", !TopoGate.startNow(true, 29_900L));
        expect("startNow : voix active 30 s = vrai", TopoGate.startNow(true, 30_000L));
        // 1.71 (L1-c) : le départ attend la réponse de Clovis dite juste avant la commande, 4 s au plus
        final long cap = TopoGate.REPLY_WAIT_MAX_MS;
        expect("REPLY_WAIT_MAX_MS provisoire = 4 s", cap == 4_000L);
        expect("waitForReply : after_event 0 = faux", !TopoGate.waitForReply(0, false, false, 0L)
                && !TopoGate.waitForReply(0, true, true, 0L) && !TopoGate.waitForReply(-1, false, false, 0L));
        expect("waitForReply : réponse vue = faux", !TopoGate.waitForReply(12, true, false, 0L)
                && !TopoGate.waitForReply(12, true, true, 0L));
        expect("waitForReply : réponse non vue, voix en cours = faux (la garde de voix prend le relais)",
                !TopoGate.waitForReply(12, false, true, 0L));
        expect("waitForReply : non vue, muet, plafond - 1 = vrai", TopoGate.waitForReply(12, false, false, cap - 1));
        expect("waitForReply : non vue, muet, 0 ms = vrai", TopoGate.waitForReply(12, false, false, 0L));
        expect("waitForReply : non vue, muet, plafond = faux", !TopoGate.waitForReply(12, false, false, cap));
        TopoGate.ReplyWait rw = new TopoGate.ReplyWait(12);
        expect("ReplyWait : pas vue = nouvel essai à tick, une ligne « attend »", rw.step(false, false, 0L, 500L) == 500L
                && "topo : départ attend la réponse 12".equals(rw.note) && rw.step(false, false, 500L, 500L) == 500L
                && rw.note == null);
        expect("ReplyWait : vue = un passage SETTLE, puis GO avec ligne « après la réponse »",
                rw.step(true, false, 700L, 500L) == TopoGate.ReplyWait.SETTLE && rw.note == null
                        && rw.step(true, false, 700L, 500L) == TopoGate.ReplyWait.GO
                        && "topo : départ après la réponse (700 ms)".equals(rw.note)
                        && rw.step(true, true, 800L, 500L) == TopoGate.ReplyWait.GO && rw.note == null);
        TopoGate.ReplyWait late = new TopoGate.ReplyWait(7);
        expect("ReplyWait : plafond sans réponse vue = GO et ligne « plafond »",
                late.step(false, false, cap, 500L) == TopoGate.ReplyWait.GO
                        && "topo : départ sans réponse vue (4000 ms, plafond)".equals(late.note));
        TopoGate.ReplyWait talking = new TopoGate.ReplyWait(9);
        expect("ReplyWait : voix en cours, réponse non vue = GO sans ligne (garde de voix)",
                talking.step(false, true, 100L, 500L) == TopoGate.ReplyWait.GO && talking.note == null);
        expect("startNow inchangé avec after_event : voix active 30 s = vrai", TopoGate.startNow(true, 30_000L));
        expect("pause rendue définitive : clovis, focus, appel", TopoGate.pauseBecomesFinal("clovis")
                && TopoGate.pauseBecomesFinal("focus") && TopoGate.pauseBecomesFinal("appel"));
        expect("pause non touchée : voix, appui, bruit, notification, inconnue", !TopoGate.pauseBecomesFinal("voix")
                && !TopoGate.pauseBecomesFinal("appui") && !TopoGate.pauseBecomesFinal("bruit")
                && !TopoGate.pauseBecomesFinal("notification") && !TopoGate.pauseBecomesFinal(null));
        // 1.61 (D5) : nouveaux essais d'un end ou stop perdu
        expect("retryDelayMs : statut 0, essai 1 = 5 s", TopoGate.retryDelayMs(1, 0) == 5_000L);
        expect("retryDelayMs : 503, essais 1 2 3 = 5 s 15 s 45 s", TopoGate.retryDelayMs(1, 503) == 5_000L
                && TopoGate.retryDelayMs(2, 503) == 15_000L && TopoGate.retryDelayMs(3, 503) == 45_000L);
        expect("retryDelayMs : essai 4 = -1, essai 0 = -1", TopoGate.retryDelayMs(4, 503) == -1L
                && TopoGate.retryDelayMs(0, 503) == -1L);
        expect("retryDelayMs : 500 et 599 repris", TopoGate.retryDelayMs(1, 500) == 5_000L
                && TopoGate.retryDelayMs(1, 599) == 5_000L);
        expect("retryDelayMs : 202, 200, 400, 401, 404, 499, 600 = -1", TopoGate.retryDelayMs(1, 202) == -1L
                && TopoGate.retryDelayMs(1, 200) == -1L && TopoGate.retryDelayMs(1, 400) == -1L
                && TopoGate.retryDelayMs(1, 401) == -1L && TopoGate.retryDelayMs(1, 404) == -1L
                && TopoGate.retryDelayMs(1, 499) == -1L && TopoGate.retryDelayMs(1, 600) == -1L);
        // pageResumeEnds : 6 combinaisons utiles
        expect("pageResumeEnds : page + fini + même topo = vrai", TopoGate.pageResumeEnds("page", true, true));
        expect("pageResumeEnds : page + fini + autre topo = faux", !TopoGate.pageResumeEnds("page", true, false));
        expect("pageResumeEnds : page + pas fini + même topo = faux", !TopoGate.pageResumeEnds("page", false, true));
        expect("pageResumeEnds : demande (voix) + fini + même topo = faux", !TopoGate.pageResumeEnds("demande", true, true));
        expect("pageResumeEnds : proposition = faux", !TopoGate.pageResumeEnds("proposition", true, true));
        expect("pageResumeEnds : cause nulle = faux", !TopoGate.pageResumeEnds(null, true, true));
        // 1.61 (M2) : reprise après focus ou clovis, téléphone verrouillé
        expect("M2 focus verrouillé, sonnerie inchangée : reprise", TopoGate.mayAutoResumeAfter("focus", "normal", false,
                "normal", false, false, true, false, false));
        expect("M2 clovis en vibreur depuis le départ : reprise", TopoGate.mayAutoResumeAfter("clovis", "vibrate", false,
                "vibrate", false, false, true, false, false));
        expect("M2 normal -> vibreur pendant la pause : refus", !TopoGate.mayAutoResumeAfter("focus", "normal", false,
                "vibrate", false, false, false, false, false));
        expect("M2 Ne pas déranger apparu : refus", !TopoGate.mayAutoResumeAfter("clovis", "normal", false, "normal",
                true, false, false, false, false));
        expect("M2 Ne pas déranger déjà là au départ : reprise", TopoGate.mayAutoResumeAfter("focus", "normal", true,
                "normal", true, false, true, false, false));
        expect("M2 volume 0 : refus", !TopoGate.mayAutoResumeAfter("focus", "normal", false, "normal", false, true, false,
                false, false));
        expect("M2 écoute muette : refus", !TopoGate.mayAutoResumeAfter("focus", "normal", false, "normal", false, false,
                false, true, false));
        expect("M2 micro pris : refus", !TopoGate.mayAutoResumeAfter("clovis", "normal", false, "normal", false, false,
                false, false, true));
        expect("M2 appel verrouillé : refus (règle d'avant)", !TopoGate.mayAutoResumeAfter("appel", "normal", false,
                "normal", false, false, true, false, false));
        expect("M2 appel déverrouillé, sonnerie normale : reprise (règle d'avant)", TopoGate.mayAutoResumeAfter("appel",
                "normal", false, "normal", false, false, false, false, false));
        expect("M2 cause notification verrouillée : règle d'avant (refus)", !TopoGate.mayAutoResumeAfter("notification",
                "normal", false, "normal", false, false, true, false, false));
        expect("M2 cause notification, contexte propre : règle d'avant (reprise)", TopoGate.mayAutoResumeAfter(
                "notification", "normal", false, "normal", false, false, false, false, false));
        expect("M2 focus, sonnerie du départ inconnue : refus", !TopoGate.mayAutoResumeAfter("focus", "", false,
                "normal", false, false, false, false, false));
        expect("M2 sonnerie nulle : refus sans plantage", !TopoGate.mayAutoResumeAfter("focus", "normal", false, null,
                false, false, false, false, false));
        // 2.18 : libération du MediaPlayer après pause prolongée (5 min)
        expect("2.18 pause 0 ms : conservé", !TopoGate.shouldReleasePaused(0));
        expect("2.18 pause sous 5 min : conservé", !TopoGate.shouldReleasePaused(TopoGate.PAUSE_RELEASE_MS - 1));
        expect("2.18 pause exactement 5 min : libéré", TopoGate.shouldReleasePaused(TopoGate.PAUSE_RELEASE_MS));
        expect("2.18 pause au-delà de 5 min : libéré", TopoGate.shouldReleasePaused(TopoGate.PAUSE_RELEASE_MS + 1_000L));
        System.out.println(failures == 0 ? "TopoGateCheck OK (" + cases + " cas)"
                : "TopoGateCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        if (!ok) {
            System.out.println("ECHEC " + label);
        }
    }
}
