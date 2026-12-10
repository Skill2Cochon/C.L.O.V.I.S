package app.clovis.pocket;

import java.util.Arrays;
import java.util.List;

/**
 * Banc pure Java (sans Android) pour {@link CastRecords}.
 * Vérifie le filtrage SSRF RFC 1918, les bornes de port Cast et la sérialisation JSON.
 */
public final class CastRecordsCheck {
    private CastRecordsCheck() {
    }

    public static void main(String[] args) {
        expect("192.168 ok", CastRecords.isLanIpv4("192.168.1.42"));
        expect("10.x ok", CastRecords.isLanIpv4("10.0.0.15"));
        expect("172.16-31 ok", CastRecords.isLanIpv4("172.16.4.8") && CastRecords.isLanIpv4("172.31.255.1"));
        expect("loopback refusé", !CastRecords.isLanIpv4("127.0.0.1"));
        expect("link-local refusé", !CastRecords.isLanIpv4("169.254.10.1"));
        expect("public refusé", !CastRecords.isLanIpv4("8.8.8.8") && !CastRecords.isLanIpv4("172.15.0.1") && !CastRecords.isLanIpv4("172.32.0.1"));
        expect("ipv6 refusé", !CastRecords.isLanIpv4("::1"));
        expect("ports Cast", CastRecords.validPort(8009) && !CastRecords.validPort(80) && !CastRecords.validPort(8007));

        List<CastRecords.Device> clean = CastRecords.sanitize(Arrays.asList(
                new CastRecords.Device("Boucle", "Fake", "127.0.0.1", 8009, "bad"),
                new CastRecords.Device("  Projecteur\nAndroid  ", "Google TV", "192.168.1.50", 8009, "id1"),
                new CastRecords.Device("Doublon", "TV", "192.168.1.50", 8009, "id1b"),
                new CastRecords.Device("Google \"Hub\" 2", "Nest Hub", "10.0.0.22", 8009, "id2")
        ));
        expect("2 appareils gardés", clean.size() == 2);
        expect("nom nettoyé", "Projecteur Android".equals(clean.get(0).name));
        String json = CastRecords.toJsonPayload(clean);
        expect("json valide échappé", json.contains("\"Google \\\"Hub\\\" 2\"") && json.contains("\"192.168.1.50\""));
        System.out.println("CastRecordsCheck OK");
    }

    private static void expect(String label, boolean ok) {
        if (!ok) {
            throw new AssertionError("CastRecordsCheck échec : " + label);
        }
    }
}
