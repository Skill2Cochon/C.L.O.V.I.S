package app.clovis.pocket;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.SecureRandom;

/**
 * Bout en bout (banc, hors de build.sh) : le VRAI client {@link HandoffSession} et le VRAI transport {@link HandoffClient}
 * (HttpURLConnection : ses en-têtes Host, Connection, Accept-Encoding, User-Agent, Content-Length affrontent
 * handoff_auth.precheck) contre le vrai serveur Python de passation. Lancé par tests/test_handoff_e2e.py.
 * Usage : HandoffE2E port secretDuPont cleDAppairage dossierHome [place|rien]. Données factices seulement.
 * Sortie : une ligne « RESULT ok=… raison=… fichiers=… octets=… ignores=… google=… » (jamais un nom de fichier).
 */
public final class HandoffE2E {
    private HandoffE2E() {
    }

    public static void main(String[] args) throws Exception {
        final int port = Integer.parseInt(args[0]);
        final boolean noSpace = args.length > 4 && "rien".equals(args[4]);
        HandoffStore store = new HandoffStore(Files.createDirectories(Paths.get(args[3])), new HandoffKit.NioFs());
        final SecureRandom random = new SecureRandom();
        HandoffSession session = new HandoffSession(new HandoffClient(port),
                new HandoffSession.Clock() {
                    @Override
                    public long nowMs() {
                        return System.currentTimeMillis();
                    }
                },
                new HandoffSession.Nonces() {
                    @Override
                    public String next() {
                        byte[] raw = new byte[16];
                        random.nextBytes(raw);
                        StringBuilder hex = new StringBuilder();
                        for (byte b : raw) {
                            hex.append(String.format("%02x", b));
                        }
                        return hex.toString();
                    }
                },
                store, args[1], args[2],
                new HandoffSession.FreeSpace() {
                    @Override
                    public long bytes() {
                        return noSpace ? 0 : Long.MAX_VALUE / 4;
                    }
                });
        HandoffSession.Result r = session.run();
        if (r.ok && store.markComplete(r.manifest)) {   // la session ne marque plus rien : l'appelant pose `.complet`, puis met en place
            store.promote(System.currentTimeMillis());
        }
        System.out.println("RESULT ok=" + r.ok + " raison=" + r.reason + " fichiers=" + r.files + " octets=" + r.bytes
                + " ignores=" + r.ignored + " google=" + r.google);
        System.exit(r.ok ? 0 : 1);
    }
}
