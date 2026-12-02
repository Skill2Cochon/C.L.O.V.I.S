package app.jarvis.pocket;

import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;

/** Banc PC (java pur) de {@link PairingSlots} : créneau du mode, PAIR ignoré en mode app, forme et création de clé. */
public final class PairingSlotsCheck {
    private static int failures;

    public static void main(String[] args) {
        slots();
        pair();
        shape();
        creation();
        System.out.println(failures == 0 ? "PairingSlotsCheck OK" : "PairingSlotsCheck : " + failures + " échec(s)");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void slots() {
        expect("créneaux : « key » (Termux, inchangé) et « key_app », distincts", PairingSlots.SLOT_TERMUX.equals("key")
                && PairingSlots.SLOT_APP.equals("key_app") && !PairingSlots.SLOT_APP.equals(PairingSlots.SLOT_TERMUX));
        expect("mode absent ou inconnu : clé Termux", PairingSlots.pick(null, "T", "A").equals("T")
                && PairingSlots.pick("App", "T", "A").equals("T") && PairingSlots.pick("", "T", "A").equals("T"));
        expect("clé du mode : termux lit la clé Termux", PairingSlots.pick("termux", "T", "A").equals("T"));
        expect("clé du mode : app lit la clé app", PairingSlots.pick("app", "T", "A").equals("A"));
        // Constat 10 : le magasin de clés passe par pick ; en mode app la clé de Termux ne sort jamais, et inversement.
        expect("clé du mode : app, clé app encore absente : vide, jamais celle de Termux", PairingSlots.pick("app", "TERMUX", "").isEmpty()
                && PairingSlots.pick("app", "TERMUX", null).isEmpty());
        expect("clé du mode : termux, clé Termux absente : vide, jamais celle de l'app", PairingSlots.pick("termux", "", "APP").isEmpty()
                && PairingSlots.pick("termux", null, "APP").isEmpty());
        expect("clé du mode : jamais l'autre si vide", PairingSlots.pick("app", "T", "").isEmpty()
                && PairingSlots.pick("termux", "", "A").isEmpty() && PairingSlots.pick("app", "T", null).isEmpty());
    }

    private static void pair() {
        expect("PAIR accepté en termux", PairingSlots.pairAllowed("termux"));
        expect("PAIR ignoré en app", !PairingSlots.pairAllowed("app"));
        expect("PAIR : mode inconnu = termux", PairingSlots.pairAllowed(null));
        expect("rejet noté en termux", PairingSlots.rejectAllowed("termux"));
        expect("rejet : rien écrit en app", !PairingSlots.rejectAllowed("app"));
    }

    private static void shape() {
        String ok = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-aBcDe";
        expect("forme : 43 car. base64 url", PairingSlots.wellFormed(ok) && ok.length() == 43);
        expect("forme : 42 ou 44 refusés", !PairingSlots.wellFormed(ok.substring(1)) && !PairingSlots.wellFormed(ok + "a"));
        expect("forme : « = » refusé", !PairingSlots.wellFormed(ok.substring(1) + "="));
        expect("forme : « + » et « / » refusés", !PairingSlots.wellFormed(ok.substring(1) + "+")
                && !PairingSlots.wellFormed(ok.substring(1) + "/"));
        expect("forme : null, vide, saut de ligne refusés", !PairingSlots.wellFormed(null) && !PairingSlots.wellFormed("")
                && !PairingSlots.wellFormed(ok.substring(1) + "\n"));
        expect("à créer : absente ou mal formée, pas une bonne", PairingSlots.needsCreation(null)
                && PairingSlots.needsCreation("court") && !PairingSlots.needsCreation(ok));
    }

    private static void creation() {
        SecureRandom rnd = new SecureRandom();
        Set<String> seen = new HashSet<>();
        boolean shaped = true;
        for (int i = 0; i < 50; i++) {
            String k = PairingSlots.create(rnd);
            shaped &= PairingSlots.wellFormed(k);
            seen.add(k);
        }
        expect("création : 43 car. bien formés", shaped);
        expect("création : 50 clés toutes différentes", seen.size() == 50);
        byte[] zeros = new byte[32];
        String fixed = PairingSlots.fromBytes(zeros);
        expect("32 octets nuls : 43 « A », sans « = »", fixed.equals("A".repeat(43)));
        byte[] ff = new byte[32];
        java.util.Arrays.fill(ff, (byte) 0xFB);
        expect("alphabet url (« - » et « _ », pas « + » ni « / »)", PairingSlots.fromBytes(ff).matches("[A-Za-z0-9_-]{43}")
                && PairingSlots.fromBytes(ff).contains("-"));
        boolean refused = false;
        try {
            PairingSlots.fromBytes(new byte[31]);
        } catch (IllegalArgumentException e) {
            refused = true;
        }
        expect("moins de 32 octets : refusé", refused);
    }

    private static void expect(String label, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.printf("%-66s %s%n", label, ok ? "OK" : "ECHEC");
    }
}
