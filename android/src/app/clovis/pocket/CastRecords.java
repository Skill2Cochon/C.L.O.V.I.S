package app.clovis.pocket;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Représentation et validation pure Java des appareils Google Cast découverts sur le Wi-Fi local.
 * Garde SSRF stricte : seules les adresses IPv4 privées RFC 1918 et les ports 8008..8015 sont acceptés.
 * Aucune dépendance Android : vérifiable hors téléphone par CastRecordsCheck.
 */
final class CastRecords {
    static final int PORT_MIN = 8008;
    static final int PORT_MAX = 8015;
    static final int MAX_DEVICES = 24;
    static final int MAX_LABEL = 64;

    private CastRecords() {
    }

    static final class Device {
        final String name;
        final String model;
        final String host;
        final int port;
        final String id;

        Device(String name, String model, String host, int port, String id) {
            this.name = name;
            this.model = model;
            this.host = host;
            this.port = port;
            this.id = id;
        }
    }

    static boolean isLanIpv4(String host) {
        if (host == null || host.isEmpty() || host.length() > 15) {
            return false;
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            if (parts[i].isEmpty() || parts[i].length() > 3) {
                return false;
            }
            for (int j = 0; j < parts[i].length(); j++) {
                char c = parts[i].charAt(j);
                if (c < '0' || c > '9') {
                    return false;
                }
            }
            int v = Integer.parseInt(parts[i]);
            if (v < 0 || v > 255) {
                return false;
            }
            octets[i] = v;
        }
        if (octets[0] == 10) {
            return true;
        }
        if (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31) {
            return true;
        }
        return octets[0] == 192 && octets[1] == 168;
    }

    static boolean validPort(int port) {
        return port >= PORT_MIN && port <= PORT_MAX;
    }

    static String cleanText(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_LABEL));
        for (int i = 0; i < raw.length() && sb.length() < MAX_LABEL; i++) {
            char c = raw.charAt(i);
            if (c >= 32 && c != 127) {
                sb.append(c);
            } else if (c == ' ' || c == '\t' || c == '\n') {
                sb.append(' ');
            }
        }
        String trimmed = sb.toString().trim().replaceAll("\\s+", " ");
        return trimmed.isEmpty() ? fallback : trimmed;
    }

    static List<Device> sanitize(List<Device> raw) {
        Map<String, Device> unique = new LinkedHashMap<>();
        if (raw == null) {
            return new ArrayList<>();
        }
        for (Device item : raw) {
            if (item == null || !isLanIpv4(item.host) || !validPort(item.port)) {
                continue;
            }
            String host = item.host.trim();
            String name = cleanText(item.name, "Appareil Cast");
            String model = cleanText(item.model, "");
            String id = cleanText(item.id, host);
            unique.putIfAbsent(host, new Device(name, model, host, item.port, id));
            if (unique.size() >= MAX_DEVICES) {
                break;
            }
        }
        return new ArrayList<>(unique.values());
    }

    static String toJsonPayload(List<Device> devices) {
        List<Device> clean = sanitize(devices);
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"devices\":[");
        for (int i = 0; i < clean.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            Device d = clean.get(i);
            sb.append("{\"name\":\"").append(escapeJson(d.name))
              .append("\",\"model\":\"").append(escapeJson(d.model))
              .append("\",\"host\":\"").append(escapeJson(d.host))
              .append("\",\"port\":").append(d.port)
              .append(",\"id\":\"").append(escapeJson(d.id))
              .append("\"}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String escapeJson(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 32) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
