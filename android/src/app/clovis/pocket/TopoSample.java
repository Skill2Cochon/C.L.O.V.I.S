package app.clovis.pocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Version 0 du topo autonome : le texte FICTIF de l'échantillon d'écoute (cahier « topo du matin autonome », § 12), deux
 * interlocuteurs qui se tutoient, avec heures, nombres, montant et unités pour juger la prononciation (environ 150 mots,
 * à peu près une minute). Aucune donnée privée : tout est inventé. Logique pure, sans classe Android.
 */
final class TopoSample {
    private TopoSample() {
    }

    /** Une réplique : {@code voice} 0 = A, 1 = B. */
    static final class Line {
        final int voice;
        final String text;

        Line(int voice, String text) {
            this.voice = voice;
            this.text = text;
        }
    }

    private static final String[] TEXT = {
        UiText.t("topo_line_1", "A|Bonjour, on est mercredi 2 décembre. Il fait 3 degrés ce matin, jusqu'à 9 degrés cet après-midi, avec de la pluie vers midi."),
        UiText.t("topo_line_2", "B|Alors on prend le parapluie. Et côté planning, qu'est-ce qui t'attend ?"),
        UiText.t("topo_line_3", "A|Un point d'équipe à 9 h 30, puis une heure sur le dossier de la fête de l'école à 11 heures, et le déjeuner à 12 h 45."),
        UiText.t("topo_line_4", "B|Et l'après-midi ?"),
        UiText.t("topo_line_5", "A|Un rendez-vous chez le dentiste à 15 h 15, puis une visioconférence de 16 h 30 à 17 h 15."),
        UiText.t("topo_line_6", "B|Et dans les choses à faire : rendre la perceuse au voisin, acheter du pain, appeler le garagiste avant 17 heures."),
        UiText.t("topo_line_7", "A|N'oublie pas le virement de 248 euros 50 pour l'électricité, à régler avant le 5 décembre."),
        UiText.t("topo_line_8", "B|Merci, je le note. Et demain, ça donne quoi ?"),
        UiText.t("topo_line_9", "A|Demain, 6 degrés et du soleil. Ce soir, tu pourras donc sortir sans te presser."),
        UiText.t("topo_line_10", "B|Bonne journée, et à demain pour le prochain topo !"),
    };

    /** Les répliques dans l'ordre de lecture. */
    static List<Line> lines() {
        List<Line> out = new ArrayList<>();
        for (String row : TEXT) {
            out.add(new Line(row.charAt(0) == 'A' ? 0 : 1, row.substring(2)));
        }
        return Collections.unmodifiableList(out);
    }

    /** Nombre de mots (séparés par des blancs ; « 9 h 30 » en compte trois). */
    static int wordCount() {
        int words = 0;
        for (Line line : lines()) {
            String trimmed = line.text.trim();
            words += trimmed.isEmpty() ? 0 : trimmed.split("\\s+").length;
        }
        return words;
    }

    /** Index de la première réplique de la voix donnée (0 = A, 1 = B), ou -1. */
    static int firstLineOf(int voice) {
        List<Line> all = lines();
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).voice == voice) {
                return i;
            }
        }
        return -1;
    }
}
