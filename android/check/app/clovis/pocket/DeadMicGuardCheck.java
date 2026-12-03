package app.clovis.pocket;

/** Banc PC de {@link DeadMicGuard} : zéros continus, backoff exponentiel borné, remise à zéro sur son réel. */
public final class DeadMicGuardCheck {
    private static int failures;
    private static int cases;

    public static void main(String[] args) {
        DeadMicGuard g = new DeadMicGuard();
        long t = 1_000_000L;
        for (int i = 0; i < DeadMicGuard.ZERO_BLOCKS_TRIGGER - 1; i++) {
            expect("pas avant 100 blocs (" + i + ")", !g.onBlock(0, t));
            t += 80;
        }
        expect("déclenche au 100e bloc à 0", g.onBlock(0, t));
        expect("compteur remis à 0 après déclenchement", g.zeroBlocks() == 0 && g.attempts() == 1);

        // Pendant le cooldown (30 s pour la 2e tentative), même 100 blocs à 0 ne redéclenchent pas
        long next = t + 10_000L;
        boolean firedEarly = false;
        for (int i = 0; i < DeadMicGuard.ZERO_BLOCKS_TRIGGER + 20; i++) {
            firedEarly |= g.onBlock(0, next);
            next += 80;
        }
        expect("pas de réouverture pendant le cooldown", !firedEarly);

        // Après expiration du cooldown de 30 s, déclenche à nouveau
        expect("réouverture après cooldown 30 s", g.onBlock(0, t + 30_001L));
        expect("attempts passe à 2", g.attempts() == 2);

        // Un seul échantillon non nul réinitialise le compteur et le backoff
        expect("un bloc sonore remet tout à zéro", !g.onBlock(12, t + 31_000L));
        expect("zeroBlocks=0 et attempts=0 après son réel", g.zeroBlocks() == 0 && g.attempts() == 0);

        // Du bruit ambiant normal (niveau 1..50) ne déclenche jamais
        boolean firedLive = false;
        for (int i = 0; i < 500; i++) {
            firedLive |= g.onBlock(i % 7 == 0 ? 0 : 1, t + 40_000L + i * 80L);
        }
        expect("micro vivant avec pauses ponctuelles ne déclenche jamais", !firedLive);

        // Plafond de backoff borné à 120 s
        expect("backoff borné à 120 s", DeadMicGuard.cooldownMs(99) == 120_000L);

        System.out.println(failures == 0 ? "DeadMicGuardCheck OK (" + cases + " cas)"
                : "DeadMicGuardCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(String name, boolean ok) {
        cases++;
        if (!ok) {
            failures++;
            System.out.println("ÉCHEC : " + name);
        }
    }
}
