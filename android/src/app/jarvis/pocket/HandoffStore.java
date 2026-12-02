package app.jarvis.pocket;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static app.jarvis.pocket.HandoffFiles.attrs;
import static app.jarvis.pocket.HandoffFiles.children;
import static app.jarvis.pocket.HandoffFiles.exists;
import static app.jarvis.pocket.HandoffFiles.isDir;
import static app.jarvis.pocket.HandoffFiles.sha256;

/**
 * Passation des données, dossier d'arrivée et renommages (java pur, aucune classe Android ; cahier
 * notes internes § 4.5, § 5.4, § 10). `home/.jarvis.passation` reçoit la copie, vérifiée fichier par
 * fichier ; `promote` la met en place en gardant l'ancien `.jarvis` sous `.jarvis.essai-<aaaammjj-hhmmss>` (heure UTC),
 * jamais d'écrasement. Les gestes système passent par {@link Fs}. Aucun lien suivi, aucun journal, jamais un nom de
 * fichier dans un message d'erreur.
 */
final class HandoffStore {
    static final String LIVE = ".jarvis";
    static final String STAGE = ".jarvis.passation";
    static final String MARK = ".complet";
    static final String ESSAI = ".jarvis.essai-";
    static final String ABANDON = ".jarvis.passation-abandon-";
    static final String PART = ".part";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    /** Écriture d'un `nom.part` : ajout séquentiel, taille bornée par celle du manifeste. */
    static final class PartWriter {
        private final Fs.Out out;
        private final HandoffWire.Entry entry;
        private final Path part;
        private long written;

        PartWriter(Fs.Out out, HandoffWire.Entry entry, Path part) {
            this.out = out;
            this.entry = entry;
            this.part = part;
        }

        /** Fermeture sans erreur (fin de vie du fichier, réussie ou non) ; sans effet si déjà fermé. */
        void closeQuietly() {
            try {
                out.close();
            } catch (IOException e) {
                // rien à faire : le descripteur est rendu quoi qu'il arrive
            }
        }

        void write(byte[] b, int off, int len) throws IOException {
            if (len < 0 || off < 0 || off + len > b.length || written + len > entry.size) {
                throw new IOException("taille");
            }
            out.write(b, off, len);
            written += len;
        }
    }

    private final Path home;
    private final Fs fs;
    private final Map<String, PartWriter> open = new HashMap<>();

    HandoffStore(Path home, Fs fs) {
        this.home = home;
        this.fs = fs;
    }

    Path passation() {
        return home.resolve(STAGE);
    }

    Path jarvis() {
        return home.resolve(LIVE);
    }

    /** Ferme tout fichier encore ouvert en écriture (fin de session, quelle qu'elle soit). Sans erreur. */
    void closeAll() {
        for (PartWriter w : open.values()) {
            w.closeQuietly();
        }
        open.clear();
    }

    /** Dossier d'arrivée prêt (700). Sans erreur s'il existe. */
    void prepare() throws IOException {
        if (!Files.isDirectory(home)) {
            fs.mkdir700(home);
        }
        fs.mkdir700(passation());
    }

    /**
     * Nouvel essai (§ 4.5) : relit TOUS les fichiers complets déjà là (taille et SHA refaits), garde ceux dont taille et
     * empreinte égalent le nouveau manifeste, efface tout le reste (`.part`, `.complet` ancien, inconnus, fichiers hors
     * manifeste, dossiers inconnus, liens : jamais suivis) et rend le plan (gardés, à télécharger).
     */
    HandoffPlan.Resume keepVerified(List<HandoffWire.Entry> manifest) throws IOException {
        for (PartWriter w : open.values()) {
            w.out.close();
        }
        open.clear();
        Map<String, HandoffWire.Entry> wanted = new HashMap<>();
        for (HandoffWire.Entry e : manifest) {
            wanted.put(e.name, e);
        }
        List<HandoffWire.Entry> local = new ArrayList<>();
        List<Path> junk = new ArrayList<>();
        scan(passation(), "", wanted, local, junk);
        HandoffPlan.Resume plan = HandoffPlan.resume(local, manifest);
        // tout fichier du manifeste que le plan ne garde pas est effacé (il sera retéléchargé)
        Set<String> kept = new HashSet<>(plan.keep);
        for (HandoffWire.Entry e : local) {
            if (!kept.contains(e.name)) {
                junk.add(passation().resolve(e.name));
            }
        }
        for (Path p : junk) {
            wipe(p);
        }
        return plan;
    }

    private void scan(Path dir, String prefix, Map<String, HandoffWire.Entry> wanted, List<HandoffWire.Entry> local,
            List<Path> junk) throws IOException {
        if (!isDir(dir)) {
            return;
        }
        for (Path child : children(dir)) {
            String rel = prefix + child.getFileName();
            BasicFileAttributes a = attrs(child);
            HandoffWire.Entry want = wanted.get(rel);
            if (a != null && a.isRegularFile() && want != null && a.size() == want.size) {
                local.add(new HandoffWire.Entry(rel, a.size(), sha256(child)));
            } else if (a != null && a.isDirectory() && prefix.isEmpty() && ("journal".equals(rel) || "topo".equals(rel))) {
                scan(child, rel + "/", wanted, local, junk);
            } else {
                junk.add(child);
            }
        }
    }

    /** Efface un élément sans suivre de lien ; un dossier réel est vidé d'abord. */
    private void wipe(Path path) throws IOException {
        BasicFileAttributes a = attrs(path);
        for (Path child : a != null && a.isDirectory() ? children(path) : new ArrayList<Path>()) {
            wipe(child);
        }
        if (a != null) {
            fs.delete(path);
        }
    }

    /** `nom.part` en 600, créé vide dès l'ouverture, repris de zéro ; nom vérifié (liste blanche, jamais de `..`). */
    PartWriter partWriter(HandoffWire.Entry entry) throws IOException {
        if (entry == null || !HandoffPlan.validName(entry.name) || entry.size < 0) {
            throw new IOException("nom");
        }
        PartWriter old = open.remove(entry.name);
        if (old != null) {
            old.out.close();
        }
        Path part = passation().resolve(entry.name + PART);
        if (entry.name.indexOf('/') > 0) {
            fs.mkdir700(part.getParent());
        }
        wipe(part);
        wipe(passation().resolve(entry.name));
        PartWriter writer = new PartWriter(fs.create600(part), entry, part);
        open.put(entry.name, writer);
        return writer;
    }

    /** fsync, taille et SHA-256 contre le manifeste, puis renommage ; un écart efface le `.part` et refuse. */
    void seal(String name) throws IOException {
        PartWriter w = open.remove(name);
        if (w == null) {
            throw new IOException("sans-ecriture");
        }
        w.out.sync();
        w.out.close();
        String problem = Files.size(w.part) != w.entry.size ? "taille" : !w.entry.sha256.equals(sha256(w.part)) ? "empreinte" : null;
        if (problem != null) {
            fs.delete(w.part);
            throw new IOException(problem);
        }
        Path target = passation().resolve(name);
        fs.rename(w.part, target);
        fs.syncDir(target.getParent());
        if (!target.getParent().equals(passation())) {
            fs.syncDir(passation());
        }
    }

    /** Relit TOUT : l'ensemble présent est EXACTEMENT celui du manifeste (noms, tailles, empreintes), rien d'autre. */
    boolean verifyAll(List<HandoffWire.Entry> manifest) {
        Map<String, HandoffWire.Entry> wanted = new HashMap<>();
        for (HandoffWire.Entry e : manifest) {
            wanted.put(e.name, e);
        }
        Set<String> seen = new HashSet<>();
        try {
            return isDir(passation()) && check(passation(), "", wanted, seen) && seen.size() == wanted.size();
        } catch (IOException e) {
            return false;
        }
    }

    private boolean check(Path dir, String prefix, Map<String, HandoffWire.Entry> wanted, Set<String> seen) throws IOException {
        for (Path child : children(dir)) {
            String rel = prefix + child.getFileName();
            BasicFileAttributes a = attrs(child);
            if (a == null) {
                return false;
            }
            if (a.isDirectory() && prefix.isEmpty() && ("journal".equals(rel) || "topo".equals(rel))) {
                if (!check(child, rel + "/", wanted, seen)) {
                    return false;
                }
            } else if (a.isRegularFile() && prefix.isEmpty() && MARK.equals(rel)) {
                continue;
            } else {
                HandoffWire.Entry want = wanted.get(rel);
                if (!a.isRegularFile() || want == null || a.size() != want.size || !want.sha256.equals(sha256(child))) {
                    return false;
                }
                seen.add(rel);
            }
        }
        return true;
    }

    /** Pose `.complet` (puis fsync du dossier) SI verifyAll est vrai ; sinon rien n'est écrit et le retour est faux. */
    boolean markComplete(List<HandoffWire.Entry> manifest) throws IOException {
        if (!verifyAll(manifest)) {
            return false;
        }
        Path mark = passation().resolve(MARK);
        if (!Files.isRegularFile(mark, LinkOption.NOFOLLOW_LINKS)) {
            Fs.Out out = fs.create600(mark);
            out.sync();
            out.close();
        }
        fs.syncDir(passation());
        return true;
    }

    boolean resumePending() {
        return Files.isRegularFile(passation().resolve(MARK), LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Vrai si une copie complète attendait : {@link #place} puis effacement du marqueur. Chaque étape lit l'état du disque :
     * reprenable. (Le flux de la passation n'appelle pas celle-ci : il efface le marqueur APRÈS le passage en mode intégré.)
     */
    boolean promote(long nowMs) throws IOException {
        if (!place(nowMs)) {
            return false;
        }
        eraseMark();
        return true;
    }

    /**
     * Les renommages seuls. Vrai si une copie complète attendait. Dans l'ordre : `.jarvis` (s'il existe) devient
     * `.jarvis.essai-<date>` (un nom pris reçoit « -2 », « -3 »…, jamais d'écrasement), `.jarvis.passation` devient
     * `.jarvis` ; fsync du dossier parent après chaque renommage. `.complet` RESTE dans `.jarvis` : c'est lui qui dit, après
     * une coupure, « mise en place faite, mode pas encore changé » ({@link #leftoverMark}), jusqu'à {@link #finishMark}.
     */
    boolean place(long nowMs) throws IOException {
        if (!resumePending()) {
            return false;
        }
        Path essai = null;
        try {
            if (exists(jarvis())) {
                essai = essaiTarget(nowMs);
                fs.rename(jarvis(), essai);
                fs.syncDir(home);
            }
            fs.rename(passation(), jarvis());
        } catch (IOException e) {
            putBack(essai);   // le renommage a échoué : l'essai renommé par CETTE tentative redevient `.jarvis`
            throw e;
        }
        fs.syncDir(home);
        return true;
    }

    /** Au mieux : remet `.jarvis.essai-*` en `.jarvis` s'il manque. Un échec ici ne change rien (rien n'est effacé). */
    private void putBack(Path essai) {
        try {
            if (essai != null && exists(essai) && !exists(jarvis())) {
                fs.rename(essai, jarvis());
                fs.syncDir(home);
            }
        } catch (IOException ignored) {
            // les données restent sous `.jarvis.essai-*` ; la tentative suivante repart de là
        }
    }

    /** Un `.complet` est resté dans `.jarvis` (mise en place faite, suite pas terminée) ; un simple `exists`. */
    boolean leftoverMark() {
        return Files.isRegularFile(jarvis().resolve(MARK), LinkOption.NOFOLLOW_LINKS);
    }

    /** Efface le `.complet` de `.jarvis` (dernier geste de la mise en place). Vrai s'il y en avait un. */
    boolean finishMark() throws IOException {
        return eraseMark();
    }

    /**
     * Met le dossier d'arrivée de côté, entier et jamais effacé : `.jarvis.passation` devient
     * `.jarvis.passation-abandon-<date>` (un nom pris reçoit « -2 »…). Plus aucune reprise ne peut le mettre en place.
     * Faux s'il n'y avait rien ; IOException si le renommage est impossible (l'appelant pose alors l'interdit durable).
     */
    boolean abandon(long nowMs) throws IOException {
        if (!exists(passation())) {
            return false;
        }
        Path candidate = freeName(ABANDON, nowMs, "abandon");
        fs.rename(passation(), candidate);
        fs.syncDir(home);
        return true;
    }

    private Path essaiTarget(long nowMs) throws IOException {
        return freeName(ESSAI, nowMs, "essai");
    }

    /** `<préfixe><date UTC>` ; un nom pris reçoit « -2 », « -3 »… (jamais d'écrasement) ; IOException(motif) si tout est pris. */
    private Path freeName(String prefix, long nowMs, String reason) throws IOException {
        String base = prefix + STAMP.format(Instant.ofEpochMilli(nowMs));
        Path candidate = home.resolve(base);
        for (int n = 2; exists(candidate) && n < 1000; n++) {
            candidate = home.resolve(base + "-" + n);
        }
        if (exists(candidate)) {
            throw new IOException(reason);
        }
        return candidate;
    }

    private boolean eraseMark() throws IOException {
        Path mark = jarvis().resolve(MARK);
        if (!Files.isRegularFile(mark, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        fs.delete(mark);
        fs.syncDir(jarvis());
        return true;
    }

    /**
     * Reprise après coupure, idempotente : copie complète en attente = `promote` ; sinon un `.complet` resté dans `.jarvis`
     * (coupure entre le renommage et l'effacement) est effacé ; sinon rien (jamais de renommage sans `.complet`).
     */
    boolean resume(long nowMs) throws IOException {
        return resumePending() ? promote(nowMs) : eraseMark();
    }

    // ------------------------------------------------------------------ dossier d'essai (§ 5.4), comptes (HandoffInspect)

    /** Critères § 5.4 par présence seulement, et lecture du seul champ `onboarding_done` (taille bornée). */
    boolean hasEssaiData() {
        return HandoffInspect.hasEssaiData(jarvis());
    }

    /** Entrées de premier niveau d'un JSON objet ou liste du dossier d'arrivée ; trop gros, illisible, absent : -1. */
    int counts(String name) {
        return HandoffInspect.counts(HandoffPlan.validName(name) ? passation().resolve(name) : null);
    }

    /** 12 premiers hexadécimaux du SHA-256 de la configuration filtrée reçue ; null si elle manque. */
    String settingsDigest12() {
        Path file = passation().resolve("config.json");
        try {
            return exists(file) ? sha256(file).substring(0, 12) : null;
        } catch (IOException e) {
            return null;
        }
    }
}
