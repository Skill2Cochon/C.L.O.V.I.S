package app.clovis.pocket;

import app.clovis.pocket.RingPlacement.Input;
import app.clovis.pocket.RingPlacement.Layout;

/** Banc PC de {@link RingPlacement} : quatre rotations, trou central et trou au coin, sans inset, décalages, bornes. */
public final class RingPlacementCheck {
    private static int failures;
    private static int cases;

    static void expect(String label, boolean ok) {
        cases++;
        failures += ok ? 0 : 1;
        System.out.printf("%-76s %s%n", label, ok ? "OK" : "ECHEC");
    }

    static boolean near(float a, float b) {
        return Math.abs(a - b) < 0.01f;
    }

    /** Pixel-like : 1344 x 2992 px, densité 3, barre d'état 118 px, trou central de 100 px. */
    static Input portrait() {
        Input in = new Input();
        in.widthPx = 1344;
        in.heightPx = 2992;
        in.density = 3f;
        in.statusBarPx = 118;
        in.cutouts = new int[][] {{622, 30, 722, 130}};
        return in;
    }

    /**
     * Écran d’essai, mesuré : 1080 x 2410 px, densité 2,625, point vert réel [1010,79][1026,95] (centre
     * (1018, 87), 16 px). Barre d'état de 172 px : DÉDUITE (hauteur du conteneur du point vert à l'étape 0, et contour de
     * la 1.43 vu en (1039, 85)), pas lue. Encoche non mesurée : aucune (elle ne sert qu'à la pastille).
     */
    static Input refScreen(int shiftPx) {
        Input in = new Input();
        in.widthPx = 1080;
        in.heightPx = 2410;
        in.density = 2.625f;
        in.statusBarPx = 172;
        in.shiftPx = shiftPx;
        return in;
    }

    /**
     * 1.46 : contour recalé sur la mesure (-8,6 dp, +0,4 dp en portrait ; paysage non mesuré,
     * laissé à 0 dp). Critère : sur l'écran d’essai, centre à 1 px au plus de (1018 ; 87) aux décalages -1, 0 et +1.
     */
    static void recalage146(Layout l) {
        expect("1.46 constantes : dx portrait -8,6 dp, dy +0,4 dp, dx paysage 0 dp", ListenTuning.DOT_DX_PORTRAIT_DP == -8.6f
                && ListenTuning.DOT_DY_DP == 0.4f && ListenTuning.DOT_DX_LANDSCAPE_DP == 0f);
        Input def = new Input();
        expect("1.46 entrées par défaut = constantes du recalage", def.dxPortraitDp == -8.6f && def.dyDp == 0.4f
                && def.dxLandscapeDp == 0f && def.shiftPx == 0);
        Input old = portrait();
        old.dxPortraitDp = 0f;
        old.dyDp = 0f;
        Layout o = RingPlacement.compute(old);
        expect("1.46 écart avec la place de la 1.43 : 8,6 dp à gauche, 0,4 dp plus bas, rien d'autre",
                near(o.dotX - l.dotX, 25.8f) && near(l.dotY - o.dotY, 1.2f) && near(o.dotX, 1344 - 36 - 9)
                        && near(o.dotY, 59f) && o.dotRadius == l.dotRadius && o.ringOuterRadius == l.ringOuterRadius
                        && l.samePill(o));
        expect("1.46 rond d'attente : suit le point (même hauteur, même écart), toujours libre",
                near(l.dotX - l.waitX, 8 * 3 + 2 * 3) && near(l.waitY, l.dotY) && RingPlacement.waitClearOfDot(l));
        Input land = portrait();
        land.widthPx = 2992;
        land.heightPx = 1344;
        land.statusBarPx = 72;
        land.rotation = 1;
        land.cutouts = new int[0][];
        Layout ls = RingPlacement.compute(land);
        expect("1.46 paysage : pas de recalage horizontal (non mesuré, 0 dp), +0,4 dp vertical",
                near(ls.dotX, 2992 - 36 - 9) && near(ls.dotY, 36f + 1.2f));

        Input measured = refScreen(1);
        measured.dxPortraitDp = -8f;
        measured.dyDp = 1f;
        Layout m = RingPlacement.compute(measured);
        expect("modèle contrôlé sur la mesure : constantes de la 1.45, décalage +1 -> anneau vu en (1020,5 ; 89,5)",
                Math.abs(m.dotX - 1020.5f) <= 0.5f && Math.abs(m.dotY - 89.5f) <= 0.5f);
        Layout f = RingPlacement.compute(refScreen(0));
        float refHalo = ListenTuning.RING_HALO_DP * 2.625f;
        for (int shift = -1; shift <= 1; shift++) {
            Layout s = RingPlacement.compute(refScreen(shift));
            expect("écran d’essai, décalage " + shift + " : centre calculé (" + (1018 + shift) + ",05 ; " + (87 + shift)
                    + ",05)", near(s.dotX, 1018.05f + shift) && near(s.dotY, 87.05f + shift));
            expect("écran d’essai, décalage " + shift + " : centre à 1 px au plus de (1018 ; 87), au pixel près",
                    Math.abs(Math.round(s.dotX) - 1018) <= 1 && Math.abs(Math.round(s.dotY) - 87) <= 1);
            // Sans arrondi : 0,95 px, 0,05 px et 1,05 px. Au décalage +1 l'écart dépasse 1 px de 0,05 px : les
            // constantes fixées (-8,6 dp ; +0,4 dp) posent le centre en (1018,05 ; 87,05), pas en (1018 ; 87) pile.
            float worst = shift == 1 ? 1.06f : 1f;
            expect("écran d’essai, décalage " + shift + " : écart sans arrondi de " + (shift == 1 ? "1,05" : shift == 0
                    ? "0,05" : "0,95") + " px sur chaque axe", Math.abs(s.dotX - 1018f) <= worst
                    && Math.abs(s.dotY - 87f) <= worst && near(Math.abs(s.dotX - 1018f), Math.abs(shift + 0.05f))
                    && near(Math.abs(s.dotY - 87f), Math.abs(shift + 0.05f)));
            double gap = Math.hypot(s.dotX - 1018f, s.dotY - 87f);
            expect("écran d’essai, décalage " + shift + " : le liseré sombre ne mord pas le point réel (8 px)",
                    gap + 8f - (s.ringOuterRadius - s.ringStroke - refHalo) <= 0);
            expect("écran d’essai, décalage " + shift + " : le trait orange ne touche jamais le point réel (8 px)",
                    gap + 8f <= s.ringOuterRadius - s.ringStroke);
        }
        Input otherBar = refScreen(0);
        otherBar.statusBarPx = 150;
        expect("écran d’essai : en x la place ne dépend pas de la barre d'état",
                near(RingPlacement.compute(otherBar).dotX, f.dotX));
        Input f143 = refScreen(-1);
        f143.dxPortraitDp = 0f;
        f143.dyDp = 0f;
        Layout before = RingPlacement.compute(f143);
        expect("écran d’essai, constantes de la 1.43 : le contour vu en (1039, 85) est retrouvé à 1 px près",
                Math.abs(before.dotX - 1039f) <= 1f && Math.abs(before.dotY - 85f) <= 1f);
        expect("écran d’essai : rayon du point 7,875 px (réel : 8), rond d'attente libre",
                near(f.dotRadius, 7.875f) && RingPlacement.waitClearOfDot(f));
    }

    public static void main(String[] args) {
        Layout l = RingPlacement.compute(portrait());
        expect("point : à droite, 12 dp du bord moins le demi-diamètre, recalé de -8,6 dp (1.46)",
                near(l.dotX, 1344 - 36 - 9 - 25.8f));
        expect("point : au milieu de la barre, recalé de +0,4 dp (1.46)", near(l.dotY, 59f + 1.2f));
        expect("point : rayon 3 dp", near(l.dotRadius, 9f));
        expect("rond d'attente : à gauche du point, même hauteur", l.waitX < l.dotX && near(l.waitY, l.dotY));
        expect("rond d'attente : un diamètre + 2 dp à gauche", near(l.dotX - l.waitX, 8 * 3 + 2 * 3));
        expect("jamais de plein sur le point vert (par défaut)", RingPlacement.waitClearOfDot(l));
        expect("l'anneau entoure le point : rayon extérieur > rayon du point + liseré",
                l.ringOuterRadius > l.dotRadius + 2 * 3f);
        expect("trait de l'anneau : 2,5 dp", near(l.ringStroke, 7.5f));
        expect("pastille : hauteur = barre d'état", l.pillHeight == 118 && l.pillTop == 0);
        expect("pastille : débordement des cibles 8 dp", l.pillOverflow == 24);
        expect("pastille : centrée sur le trou central", Math.abs((l.pillLeft + l.pillWidth / 2) - 672) <= 1);
        expect("pastille : le trou reste dans son fond", l.holeLeft >= 0 && l.holeRight > l.holeLeft
                && l.holeRight <= l.pillWidth && l.pillLeft + l.holeLeft == 622);
        expect("pastille : largeur bornée à 380 dp", l.pillWidth == 1140);

        Input none = portrait();
        none.cutouts = new int[0][];
        none.statusBarPx = 0;
        Layout n = RingPlacement.compute(none);
        expect("sans encoche : pastille centrée, pas de trou", n.pillLeft + n.pillWidth / 2 == 672 && n.holeLeft == -1);
        expect("sans barre connue : repli de 24 dp", n.statusBarPx == 72 && n.pillHeight == 72);

        Input corner = portrait();
        corner.cutouts = new int[][] {{1244, 0, 1344, 100}};
        Layout c = RingPlacement.compute(corner);
        expect("trou au coin haut droit : le point passe à sa gauche (recalage de -8,6 dp gardé)",
                near(c.dotX, 1244 - 36 - 9 - 25.8f) && near(c.dotY, 59f + 1.2f));
        expect("trou au coin : pastille centrée sur l'écran, sans trou", c.holeLeft == -1
                && c.pillLeft + c.pillWidth / 2 == 672);
        expect("trou au coin : rond d'attente toujours libre", RingPlacement.waitClearOfDot(c));

        Input leftCut = portrait();
        leftCut.cutouts = new int[][] {{0, 0, 100, 100}};
        Layout lc = RingPlacement.compute(leftCut);
        expect("trou au coin haut gauche : ne compte pas pour le point", near(lc.dotX, l.dotX));

        Input notTop = portrait();
        notTop.cutouts = new int[][] {{1244, 600, 1344, 700}};
        expect("rectangle loin de la barre : ignoré", near(RingPlacement.compute(notTop).dotX, l.dotX));

        Input bad = portrait();
        bad.cutouts = new int[][] {null, {1, 2}, {10, 10, 5, 5}};
        expect("rectangles invalides : ignorés", near(RingPlacement.compute(bad).dotX, l.dotX) && RingPlacement.compute(bad)
                .holeLeft == -1);

        for (int rot = 0; rot < 4; rot++) {
            Input in = portrait();
            in.rotation = rot;
            if (rot % 2 == 1) {
                in.widthPx = 2992;
                in.heightPx = 1344;
                in.statusBarPx = 72;
                in.cutouts = rot == 1 ? new int[][] {{0, 500, 100, 600}} : new int[][] {{2892, 0, 2992, 100}};
            }
            in.dxLandscapeDp = 5f;
            in.dxPortraitDp = -4f;
            Layout r = RingPlacement.compute(in);
            expect("rotation " + rot + " : point dans la fenêtre, rond libre", r.dotX > 0 && r.dotX < in.widthPx
                    && r.dotY > 0 && r.dotY < r.statusBarPx && RingPlacement.waitClearOfDot(r));
            float base = in.widthPx - 36 - 9 - (rot == 3 ? 100 : 0);
            float want = base + (rot % 2 == 1 ? 15f : -12f);
            expect("rotation " + rot + " : décalage de l'orientation appliqué", near(r.dotX, want));
        }

        Input off = portrait();
        off.dxPortraitDp = 4f;
        off.dyDp = -2f;
        off.waitDxDp = 3f;
        off.shiftPx = 1;
        Layout o = RingPlacement.compute(off);
        expect("décalages : dx, dy et OLED (une valeur donnée remplace le recalage, elle ne s'y ajoute pas)",
                near(o.dotX, 1344 - 36 - 9 + 12 + 1) && near(o.dotY, 59f - 6 + 1));
        expect("décalage de la place d'attente (3 dp de plus à gauche)", near(o.dotX - o.waitX, 24 + 6 + 9));

        Input big = portrait();
        big.dotDiameterDp = 40f;
        Layout b = RingPlacement.compute(big);
        expect("gros point d'essai (40 dp) : le rayon suit la taille demandée", b.dotRadius == 60f);
        Input small = portrait();
        small.dotDiameterDp = 4f;
        expect("petit point : toujours libre", RingPlacement.waitClearOfDot(RingPlacement.compute(small)));

        Input dy = portrait();
        dy.pillDyDp = 5f;
        expect("pastille : décalage vertical", RingPlacement.compute(dy).pillTop == 15);
        Input narrow = portrait();
        narrow.widthPx = 600;
        narrow.cutouts = new int[][] {{250, 30, 350, 130}};
        Layout nr = RingPlacement.compute(narrow);
        expect("écran étroit : la pastille reste dans l'écran avec ses marges", nr.pillLeft >= 24
                && nr.pillLeft + nr.pillWidth <= 600 - 24);
        Input zero = portrait();
        zero.density = 0f;
        expect("densité nulle : repli sans plantage", RingPlacement.compute(zero).dotRadius > 0);

        expect("sonde : décalage borné à ±200 dp", RingPlacement.offsetDp(200, 7f) == 200f
                && RingPlacement.offsetDp(201, 7f) == 7f && RingPlacement.offsetDp(-201, 7f) == 7f
                && RingPlacement.offsetDp(-200, 7f) == -200f);
        expect("sonde : diamètre 4 à 40", RingPlacement.sizeDp(4, 6f) == 4f && RingPlacement.sizeDp(40, 6f) == 40f
                && RingPlacement.sizeDp(3, 6f) == 6f && RingPlacement.sizeDp(41, 6f) == 6f);
        expect("sonde : durée 1 à 20 s, sinon 8 s", RingPlacement.seconds(1) == 1 && RingPlacement.seconds(20) == 20
                && RingPlacement.seconds(0) == 8 && RingPlacement.seconds(21) == 8);
        expect("constantes : orange #DE8A62 opaque, liseré noir 35 %", ListenTuning.RING_COLOR == 0xFFDE8A62
                && (ListenTuning.RING_HALO_COLOR >>> 24) == 0x59 && (ListenTuning.RING_HALO_COLOR & 0xFFFFFF) == 0);
        expect("constantes : 6 dp, 8 dp, 12 dp, 2 dp, 2,5 dp", ListenTuning.DOT_DIAMETER_DP == 6f
                && ListenTuning.WAIT_DIAMETER_DP == 8f && ListenTuning.DOT_END_MARGIN_DP == 12f
                && ListenTuning.RING_GAP_DP == 2f && ListenTuning.RING_STROKE_DP == 2.5f);
        expect("constantes : 30 s, 1,2 s, 5 s, 60 s, 1,5 s, 500 ms", ListenTuning.PROMPT_AFTER_ANSWER_MS == 30000
                && ListenTuning.PILL_OK_MS == 1200 && ListenTuning.MIC_CHIP_MS == 5000
                && ListenTuning.RING_FRESH_MS == 60000 && ListenTuning.CALL_END_GRACE_MS == 1500
                && ListenTuning.CALL_POLL_FAST_MS == 500);
        // Reprise après relecture (1.36 lot 4)
        float halo = ListenTuning.RING_HALO_DP * 3f;
        expect("M10 anneau : le liseré intérieur ne mord jamais le point vert (E5)",
                l.ringOuterRadius - l.ringStroke - halo >= l.dotRadius);
        Input bigDot = portrait();
        bigDot.dotDiameterDp = 20f;
        Layout bd = RingPlacement.compute(bigDot);
        expect("M10 anneau : même garantie pour un point d'essai plus gros",
                bd.ringOuterRadius - bd.ringStroke - halo >= bd.dotRadius);
        Input offCentre = portrait();
        offCentre.cutouts = new int[][] {{100, 30, 200, 130}};
        Layout oc = RingPlacement.compute(offCentre);
        expect("M11 trou décentré (ni au milieu ni au coin) : ignoré, pastille centrée sur l'écran",
                oc.holeLeft == -1 && Math.abs(oc.pillLeft + oc.pillWidth / 2 - 672) <= 1 && near(oc.dotX, l.dotX));
        Input nearQuarter = portrait();
        nearQuarter.cutouts = new int[][] {{400, 30, 500, 130}};
        Layout nq = RingPlacement.compute(nearQuarter);
        expect("M11 trou assez central (au-delà du quart) : la pastille se centre dessus", nq.holeLeft >= 0
                && nq.pillLeft + nq.holeLeft == 400);
        Input fs13 = portrait();
        fs13.fontScale = 1.3f;
        Layout f13 = RingPlacement.compute(fs13);
        expect("J11 police 1,3 : la pastille grandit avec elle (texte jamais coupé)", f13.pillHeight == Math.round(118 * 1.3f)
                && f13.pillHeight > l.pillHeight);
        Input fsBig = portrait();
        fsBig.fontScale = 3f;
        expect("J11 police 3 : plafonnée à 1,6 fois la barre", RingPlacement.compute(fsBig).pillHeight == Math.round(118 * 1.6f));
        Input fsSmall = portrait();
        fsSmall.fontScale = 0.8f;
        expect("J11 police réduite : jamais plus petite que la barre", RingPlacement.compute(fsSmall).pillHeight == 118);
        Input shifted = portrait();
        shifted.shiftPx = 1;
        expect("J8 pose : mêmes entrées = même disposition", l.sameAs(RingPlacement.compute(portrait())));
        expect("J8 pose : le décalage d'1 px (OLED) change la disposition, la pastille reste la même",
                !l.sameAs(RingPlacement.compute(shifted)) && l.samePill(RingPlacement.compute(shifted)));
        Input rot = portrait();
        rot.widthPx = 2992;
        rot.heightPx = 1344;
        rot.rotation = 1;
        expect("J8 pose : la rotation change la pastille (trou et largeur à reconstruire)",
                !l.samePill(RingPlacement.compute(rot)) && !l.sameAs(null));
        recalage146(l);
        System.out.println(failures == 0 ? "RingPlacementCheck OK (" + cases + " cas)"
                : "RingPlacementCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }
}
