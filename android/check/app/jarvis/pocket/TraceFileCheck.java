package app.jarvis.pocket;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Banc PC (java pur) de {@link TraceFile} (1.39) : ajout, lecture, taille et âge bornés sans redémarrage, pas de
 * fichier temporaire resté, fichier absent, ligne illisible jetée. Sortie 0 = tout est bon.
 */
public final class TraceFileCheck {
    private static int failures;
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx");
    private static final long NOW = 1795428000000L;
    private static final long DAY = 86_400_000L;

    private static String line(long ms, String tail) {
        return OffsetDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneOffset.ofHours(1)).format(FMT)
                + " #p-1 +0ms " + tail;
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("tracecheck").toFile();
        try {
            // 26. fichier absent -> liste vide
            File f1 = new File(dir, "a.log");
            expect("26. fichier absent : liste vide", new TraceFile(f1, () -> NOW).read().isEmpty());

            // 22. ajout puis lecture
            TraceFile t1 = new TraceFile(f1, () -> NOW);
            t1.append(line(NOW, "DEBUT bouton"));
            t1.append(line(NOW, "FIN fini"));
            List<String> back = t1.read();
            expect("22. ajout puis lecture", back.size() == 2 && back.get(1).endsWith("FIN fini"));
            expect("22. relecture par une autre instance", new TraceFile(f1, () -> NOW).read().size() == 2);

            // 23. 5 000 lignes -> <= 256 Kio, les plus récentes gardées
            File f2 = new File(dir, "b.log");
            TraceFile t2 = new TraceFile(f2, () -> NOW);
            for (int i = 0; i < 5000; i++) {
                t2.append(line(NOW, "HTTP ok http=200 n=" + i));
            }
            List<String> kept = t2.read();
            expect("23. taille <= 256 Kio (" + f2.length() + ")", f2.length() <= TraceFile.MAX_BYTES);
            expect("23. les plus récentes gardées", kept.get(kept.size() - 1).endsWith("n=4999") && kept.size() > 1000
                    && !kept.get(0).endsWith("n=0"));
            expect("23. ordre conservé", kept.get(0).compareTo(kept.get(kept.size() - 1)) <= 0
                    && Integer.parseInt(kept.get(1).replaceAll(".*n=", ""))
                    == Integer.parseInt(kept.get(0).replaceAll(".*n=", "")) + 1);

            // 24. 8 jours jetée au append suivant sans dépasser la taille, 6 jours gardée
            File f3 = new File(dir, "c.log");
            Files.write(f3.toPath(), (line(NOW - 8 * DAY, "FIN old") + "\n" + line(NOW - 6 * DAY - DAY / 2, "FIN six5") + "\n"
                    + line(NOW - 5 * DAY, "FIN five") + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            TraceFile t3 = new TraceFile(f3, () -> NOW);
            t3.append(line(NOW, "FIN new"));
            List<String> after = t3.read();
            expect("24. 8 et 6,5 jours jetées (marge d'un jour), 5 jours gardée, nouvelle ajoutée", after.size() == 2
                    && after.get(0).endsWith("FIN five") && after.get(1).endsWith("FIN new"));
            expect("24. sous la taille max", f3.length() < TraceFile.MAX_BYTES);
            // l'âge est contrôlé sans redémarrage : même instance, l'horloge avance
            long[] clock = {NOW};
            File f4 = new File(dir, "d.log");
            TraceFile t4 = new TraceFile(f4, () -> clock[0]);
            t4.append(line(NOW, "FIN a"));
            clock[0] = NOW + 8 * DAY;
            t4.append(line(clock[0], "FIN b"));
            List<String> aged = t4.read();
            expect("24. âge contrôlé sans redémarrage", aged.size() == 1 && aged.get(0).endsWith("FIN b"));

            // 28. horloge reculée : une ligne « du futur » (plus de 24 h) est jetée à l'élagage
            File f6 = new File(dir, "f.log");
            Files.write(f6.toPath(), (line(NOW + 3 * DAY, "FIN futur") + "\n").getBytes(StandardCharsets.UTF_8));
            TraceFile t6 = new TraceFile(f6, () -> NOW);
            t6.append(line(NOW, "FIN present"));
            List<String> fut = t6.read();
            expect("28. ligne du futur jetée", fut.size() == 1 && fut.get(0).endsWith("FIN present"));

            // 29. lecture bornée : un fichier énorme n'est lu que par sa fin (256 Kio)
            File f7 = new File(dir, "g.log");
            StringBuilder big = new StringBuilder();
            for (int i = 0; i < 20_000; i++) {
                big.append(line(NOW, "HTTP ok http=200 n=" + i)).append('\n');
            }
            Files.write(f7.toPath(), big.toString().getBytes(StandardCharsets.UTF_8));
            List<String> tail = new TraceFile(f7, () -> NOW).read();
            long tailBytes = 0;
            for (String l : tail) {
                tailBytes += l.length() + 1;
            }
            expect("29. lecture bornée à 256 Kio, fin gardée (" + tailBytes + " octets)",
                    tailBytes <= TraceFile.MAX_BYTES && tail.get(tail.size() - 1).endsWith("n=19999") && tail.size() > 1000);

            // 30. erreur de lecture pendant prune : rien n'est réécrit, l'erreur remonte
            File f8 = new File(dir, "h.log");
            f8.mkdirs();
            TraceFile t8 = new TraceFile(f8, () -> NOW);
            boolean threw = false;
            try {
                t8.prune();
            } catch (IOException e) {
                threw = true;
            }
            expect("30. prune sur une lecture impossible : lance et ne remplace rien", threw && f8.isDirectory()
                    && !new File(f8.getPath() + ".tmp").exists());
            File f9 = new File(dir, "i.log");
            Files.write(f9.toPath(), (line(NOW, "FIN garde") + "\n").getBytes(StandardCharsets.UTF_8));
            TraceFile t9 = new TraceFile(f9, () -> NOW);
            t9.prune();
            expect("30. prune normal : le contenu reste", Files.readAllLines(f9.toPath()).size() == 1);

            // 31 à 33 (1.46). Le même fichier borné sert à la trace de l'écoute (ecoute.log) : ses lignes doivent tenir
            // le même format, sinon l'ajout les jette en silence.
            File f10 = new File(dir, "j.log");
            TraceFile t10 = new TraceFile(f10, () -> NOW);
            t10.append(line(NOW, "TRANCHE pause source=appel_mixte n=0 duree=7760 parole=6560 niveau=2000 sort=gardee"));
            t10.append(line(NOW, "ARRET mode_audio attente=560 http=202"));
            t10.append(line(NOW, "MUET oui"));
            expect("31. lignes de l'écoute (étape en majuscules, étiquette, clé=valeur) : ajoutées et relues",
                    t10.read().size() == 3 && t10.read().get(1).endsWith("ARRET mode_audio attente=560 http=202"));
            long sizeBefore = f10.length();
            t10.append(line(NOW, "ARRÊT mode_audio attente=560"));   // accent dans l'étape
            t10.append(line(NOW, "Tranche pause"));                  // minuscules dans l'étape
            t10.append(line(NOW, "TEXTE_OK source=piece"));          // tiret bas dans l'étape
            t10.append(line(NOW, "MUET"));                           // étape sans étiquette
            t10.append("TRANCHE pause sans heure");
            t10.append(null);
            expect("32. ligne hors format : jetée en silence à l'ajout (aucune erreur, fichier inchangé)",
                    f10.length() == sizeBefore && t10.read().size() == 3);
            File f11 = new File(dir, "k.log");
            new TraceFile(f11, () -> NOW).append("n'importe quoi");
            expect("33. ligne hors format sur un fichier neuf : le fichier n'est même pas créé", !f11.exists());

            // 25. pas de .tmp resté
            String[] names = dir.list();
            boolean tmp = false;
            for (String n : names) {
                tmp |= n.endsWith(".tmp");
            }
            expect("25. aucun .tmp resté", !tmp);

            // 27. ligne illisible jetée
            File f5 = new File(dir, "e.log");
            Files.write(f5.toPath(), ("n'importe quoi\n" + line(NOW, "FIN ok") + "\n\u0000\u0000\n").getBytes(StandardCharsets.UTF_8));
            TraceFile t5 = new TraceFile(f5, () -> NOW);
            expect("27. lecture : ligne illisible ignorée", t5.read().size() == 1);
            t5.append(line(NOW, "FIN fini"));
            t5.prune();
            expect("27. prune : ligne illisible jetée du fichier",
                    Files.readAllLines(f5.toPath()).size() == 2);
        } finally {
            File[] all = dir.listFiles();
            if (all != null) {
                for (File f : all) {
                    f.delete();
                }
            }
            dir.delete();
        }
        System.out.println(failures == 0 ? "TraceFileCheck OK" : "TraceFileCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-100s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
