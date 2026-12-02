package app.jarvis.pocket;

/**
 * Où poser la pastille, le rond d'attente et le contour (1.36, lot 4). Pur : des nombres en entrée (fenêtre, densité,
 * barre d'état, rectangles d'encoche, rotation, décalages), des nombres en sortie. Le point vert d'Android n'est jamais
 * recouvert : le rond plein reste à sa place d'attente, à gauche du point ; seul l'anneau (creux) entoure le point.
 * Langue de droite à gauche : non traitée (le point reste en haut à droite).
 */
final class RingPlacement {
    private RingPlacement() {
    }

    /** Entrées. Les décalages sont ceux de {@link ListenTuning} sauf pour la sonde adb. Rectangles : {gauche, haut, droite, bas}. */
    static final class Input {
        int widthPx;
        int heightPx;
        float density = 1f;
        int statusBarPx;
        int[][] cutouts = new int[0][];
        int rotation;
        float dotDiameterDp = ListenTuning.DOT_DIAMETER_DP;
        float dxPortraitDp = ListenTuning.DOT_DX_PORTRAIT_DP;
        float dxLandscapeDp = ListenTuning.DOT_DX_LANDSCAPE_DP;
        float dyDp = ListenTuning.DOT_DY_DP;
        float waitDxDp = ListenTuning.DOT_WAIT_DX_DP;
        float pillDyDp = ListenTuning.PILL_DY_DP;
        /** Décalage de 1 px contre le marquage des écrans OLED (-1, 0 ou 1). */
        int shiftPx;
        /** Échelle de police du système : la pastille grandit avec elle pour ne jamais couper son texte. */
        float fontScale = 1f;
    }

    /** Sorties (pixels). Centres et rayons du point vert, du rond d'attente et de l'anneau ; cadre de la pastille. */
    static final class Layout {
        float dotX;
        float dotY;
        float dotRadius;
        float waitX;
        float waitY;
        float waitRadius;
        /** Rayon extérieur de l'anneau (trait compris), centré sur le point vert. */
        float ringOuterRadius;
        float ringStroke;
        int pillLeft;
        int pillTop;
        int pillWidth;
        int pillHeight;
        int pillOverflow;
        /** Trou de la caméra dans la pastille (x relatifs au bord gauche), ou -1 s'il n'y en a pas au milieu. */
        int holeLeft = -1;
        int holeRight = -1;
        int statusBarPx;

        /** Mêmes nombres partout (rien à reposer). */
        boolean sameAs(Layout o) {
            return o != null && dotX == o.dotX && dotY == o.dotY && dotRadius == o.dotRadius && waitX == o.waitX
                    && waitY == o.waitY && waitRadius == o.waitRadius && ringOuterRadius == o.ringOuterRadius
                    && ringStroke == o.ringStroke && samePill(o);
        }

        /** Même pastille (largeur, hauteur, trou) : sinon ses vues internes sont à reconstruire (rotation, police). */
        boolean samePill(Layout o) {
            return o != null && pillLeft == o.pillLeft && pillTop == o.pillTop && pillWidth == o.pillWidth
                    && pillHeight == o.pillHeight && pillOverflow == o.pillOverflow && holeLeft == o.holeLeft
                    && holeRight == o.holeRight;
        }
    }

    static Layout compute(Input in) {
        float d = in.density <= 0 ? 1f : in.density;
        Layout out = new Layout();
        int bar = in.statusBarPx > 0 ? in.statusBarPx : Math.round(ListenTuning.STATUS_BAR_FALLBACK_DP * d);
        out.statusBarPx = bar;
        boolean landscape = in.rotation == 1 || in.rotation == 3 || in.widthPx > in.heightPx;
        int corner = 0;
        int[] hole = null;
        for (int[] r : in.cutouts) {
            if (r == null || r.length < 4 || r[2] <= r[0] || r[3] <= r[1] || r[1] >= bar) {
                continue;       // vide, ou sous la barre d'état : ne la touche pas
            }
            if (r[2] >= in.widthPx - 2) {
                corner = Math.max(corner, in.widthPx - r[0]);
            } else {
                int cx = (r[0] + r[2]) / 2;
                if (cx > in.widthPx / 4 && cx < in.widthPx - in.widthPx / 4 && hole == null) {
                    hole = r;
                }
            }
        }
        float dia = in.dotDiameterDp * d;
        float dx = (landscape ? in.dxLandscapeDp : in.dxPortraitDp) * d;
        out.dotRadius = dia / 2f;
        out.dotX = in.widthPx - corner - ListenTuning.DOT_END_MARGIN_DP * d - dia / 2f + dx + in.shiftPx;
        out.dotY = bar / 2f + in.dyDp * d + in.shiftPx;
        float waitDia = ListenTuning.WAIT_DIAMETER_DP * d;
        out.waitRadius = waitDia / 2f;
        out.waitX = out.dotX - waitDia - ListenTuning.RING_GAP_DP * d - in.waitDxDp * d;
        out.waitY = out.dotY;
        out.ringStroke = ListenTuning.RING_STROKE_DP * d;
        out.ringOuterRadius = out.dotRadius + ListenTuning.RING_GAP_DP * d + out.ringStroke;
        pill(in, out, d, bar, hole);
        return out;
    }

    private static void pill(Input in, Layout out, float d, int bar, int[] hole) {
        int margin = Math.round(ListenTuning.PILL_SIDE_MARGIN_DP * d);
        int width = Math.max(1, Math.min(in.widthPx - 2 * margin, Math.round(ListenTuning.PILL_WIDTH_DP * d)));
        int center = hole != null ? (hole[0] + hole[2]) / 2 : in.widthPx / 2;
        int left = Math.max(margin, Math.min(center - width / 2, in.widthPx - margin - width));
        out.pillWidth = width;
        out.pillLeft = left;
        float scale = Math.max(1f, Math.min(in.fontScale, ListenTuning.PILL_FONT_SCALE_MAX));
        out.pillHeight = Math.round(bar * scale);       // police agrandie : la pastille suit, le texte n'est jamais coupé
        out.pillOverflow = Math.round(ListenTuning.PILL_OVERFLOW_DP * d);
        out.pillTop = Math.round(in.pillDyDp * d);
        if (hole != null && hole[0] >= left && hole[2] <= left + width) {
            out.holeLeft = hole[0] - left;       // le trou reste dans le fond noir : texte à gauche, boutons à droite
            out.holeRight = hole[2] - left;
        }
    }

    /** Décalage de sonde en dp : dans -200..200, sinon la valeur par défaut. */
    static float offsetDp(int value, float fallback) {
        return Math.abs(value) > ListenTuning.PROBE_OFFSET_MAX_DP ? fallback : value;
    }

    /** Diamètre de sonde en dp : dans 4..40, sinon la valeur par défaut. */
    static float sizeDp(int value, float fallback) {
        return value < ListenTuning.PROBE_SIZE_MIN_DP || value > ListenTuning.PROBE_SIZE_MAX_DP ? fallback : value;
    }

    /** Durée de sonde : 1 à 20 s, sinon 8 s. */
    static int seconds(int value) {
        return value < 1 || value > ListenTuning.PROBE_SECONDS_MAX ? ListenTuning.PROBE_SECONDS_DEFAULT : value;
    }

    /** Vrai si le rond plein d'attente ne touche pas le point vert (jamais de plein sur l'indicateur). */
    static boolean waitClearOfDot(Layout l) {
        float gap = l.dotX - l.waitX;
        return gap >= l.dotRadius + l.waitRadius;
    }
}
