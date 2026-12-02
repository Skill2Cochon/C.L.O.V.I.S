package app.jarvis.pocket;

/** Banc PC (java pur) de {@link PageReload} : recréer l'activité si la clé a changé depuis le dernier affichage (cahier R4). */
public final class PageReloadCheck {
    private static int failures;

    public static void main(String[] args) {
        expect("aucune page chargée : pas de recréation", !PageReload.mustRecreate(null, "k1"));
        expect("page chargée, même clé : pas de recréation", !PageReload.mustRecreate("k1", "k1"));
        expect("page chargée, clé changée : recréer", PageReload.mustRecreate("k1", "k2"));
        expect("page chargée, clé disparue : recréer", PageReload.mustRecreate("k1", ""));
        expect("page chargée, clé disparue (null) : recréer", PageReload.mustRecreate("k1", null));
        expect("page chargée sans clé, toujours sans clé : rien", !PageReload.mustRecreate("", null)
                && !PageReload.mustRecreate("", ""));
        expect("page chargée sans clé, clé apparue : recréer", PageReload.mustRecreate("", "k1"));
        expect("rien de chargé et pas de clé : rien", !PageReload.mustRecreate(null, null));
        // Après recreate(), l'activité neuve n'a plus de pageKey : pas de boucle.
        String pageKey = "k1";
        int recreations = 0;
        for (int turn = 0; turn < 3; turn++) {
            if (PageReload.mustRecreate(pageKey, "k2")) {
                recreations++;
                pageKey = null;
            }
            if (pageKey == null) {
                pageKey = "k2";
            }
        }
        expect("simulation : une seule recréation, pas de boucle", recreations == 1 && "k2".equals(pageKey));
        expect("clé de page : valeur reprise telle quelle", PageReload.keyOf("abc").equals("abc") && PageReload.keyOf(null).isEmpty());
        // Relecture 02, constat 3 : retour à Termux par la notification ou la garde de plantage, activité au premier plan.
        expect("notification « Revenir à Termux » : page en key_app, clé courante Termux : recréer", PageReload.mustRecreate("keyApp", "keyTermux"));
        expect("même cas, la clé Termux est vide (jamais appairé) : recréer", PageReload.mustRecreate("keyApp", ""));
        expect("changement de mode sans page encore chargée : rien à recréer", !PageReload.mustRecreate(null, "keyTermux"));
        // Constat 8 : recreate() n'est demandé qu'une fois par instance, et jamais sur une activité finie ou détruite.
        expect("recréation : première demande acceptée", PageReload.canRecreate(false, false, false));
        expect("recréation : déjà demandée (onResume puis showPage postée) : refusée", !PageReload.canRecreate(true, false, false));
        expect("recréation : activité en cours de fermeture : refusée", !PageReload.canRecreate(false, true, false));
        expect("recréation : activité détruite : refusée", !PageReload.canRecreate(false, false, true));
        boolean recreating = false;
        int asked = 0;
        for (int request = 0; request < 3; request++) {   // onResume, rappel de switchTo, showPage postée sur l'ancienne instance
            if (PageReload.canRecreate(recreating, false, false)) {
                recreating = true;
                asked++;
            }
        }
        expect("simulation : trois demandes, un seul recreate()", asked == 1);
        System.out.println(failures == 0 ? "PageReloadCheck OK" : "PageReloadCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
