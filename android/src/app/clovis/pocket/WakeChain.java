package app.clovis.pocket;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 1.43 : chaîne du micro en CLASSES FERMÉES calculées depuis des entiers et des booléens seulement (ligne V du fichier de
 * mesure). Aucun nom, aucune adresse, aucune description de périphérique n'entre ici. Java pur.
 */
final class WakeChain {
    // Constantes d'Android recopiées (MediaRecorder.AudioSource, AudioDeviceInfo.TYPE_*) pour rester hors d'Android.
    static final int SOURCE_MIC = 1;
    static final int SOURCE_VOICE_RECOGNITION = 6;
    static final int SOURCE_UNPROCESSED = 9;
    static final int TYPE_BUILTIN_MIC = 15;
    static final int TYPE_WIRED_HEADSET = 3;
    static final int TYPE_WIRED_HEADPHONES = 4;
    static final int TYPE_BLUETOOTH_SCO = 7;
    static final int TYPE_BLUETOOTH_A2DP = 8;
    static final int TYPE_USB_DEVICE = 11;
    static final int TYPE_USB_ACCESSORY = 12;
    static final int TYPE_USB_HEADSET = 22;
    static final int TYPE_BLE_HEADSET = 26;
    static final int TYPE_BLE_BROADCAST = 27;
    /** MicrophoneInfo.LOCATION_*. */
    static final int LOCATION_MAINBODY = 1;
    static final int LOCATION_MAINBODY_MOVABLE = 2;
    static final int LOCATION_PERIPHERAL = 3;
    /** Position verticale absente (aucune lecture). */
    static final int NO_POSITION = Integer.MIN_VALUE;
    /** Seuil, en millimètres, entre « bas », « milieu » et « haut » (choix à confirmer sur le téléphone d'essai). */
    static final int VERTICAL_BAND_MM = 20;

    /** Les clés de la ligne V qui viennent du micro, valeurs fermées. */
    static final class Chain {
        final String src;
        final String dev;
        final String pos;
        final int fxAgcAvailable;
        final int fxNsAvailable;
        final int fxAecAvailable;
        final int fxActive;
        final int silencedByOs;

        Chain(String src, String dev, String pos, int agc, int ns, int aec, int active, int silenced) {
            this.src = src;
            this.dev = dev;
            this.pos = pos;
            this.fxAgcAvailable = agc;
            this.fxNsAvailable = ns;
            this.fxAecAvailable = aec;
            this.fxActive = active;
            this.silencedByOs = silenced;
        }

        /** Clés de la ligne V, dans son ordre. */
        Map<String, String> toValues() {
            Map<String, String> out = new LinkedHashMap<>();
            out.put("src", src);
            out.put("dev", dev);
            out.put("pos", pos);
            out.put("fx_agc_dispo", Integer.toString(fxAgcAvailable));
            out.put("fx_ns_dispo", Integer.toString(fxNsAvailable));
            out.put("fx_aec_dispo", Integer.toString(fxAecAvailable));
            out.put("fx_actifs", Integer.toString(fxActive));
            out.put("muet_os", Integer.toString(silencedByOs));
            return out;
        }
    }

    private WakeChain() {
    }

    static Chain of(int audioSource, int deviceType, int location, int verticalMm, boolean agcAvailable,
                    boolean nsAvailable, boolean aecAvailable, int activeEffects, boolean silencedByOs) {
        return new Chain(source(audioSource), device(deviceType), position(location, verticalMm), bit(agcAvailable),
                bit(nsAvailable), bit(aecAvailable), Math.max(0, Math.min(99, activeEffects)), bit(silencedByOs));
    }

    static String source(int audioSource) {
        switch (audioSource) {
            case SOURCE_VOICE_RECOGNITION:
                return "vr";
            case SOURCE_MIC:
                return "mic";
            case SOURCE_UNPROCESSED:
                return "unp";
            default:
                return "autre";
        }
    }

    static String device(int type) {
        switch (type) {
            case TYPE_BUILTIN_MIC:
                return "builtin";
            case TYPE_WIRED_HEADSET:
            case TYPE_WIRED_HEADPHONES:
                return "wired";
            case TYPE_USB_DEVICE:
            case TYPE_USB_ACCESSORY:
            case TYPE_USB_HEADSET:
                return "usb";
            case TYPE_BLUETOOTH_SCO:
            case TYPE_BLUETOOTH_A2DP:
            case TYPE_BLE_HEADSET:
            case TYPE_BLE_BROADCAST:
                return "bt";
            case 0:
                return "inconnu";
            default:
                return "autre";
        }
    }

    /** {@code verticalMm} = ordonnée du micro en millimètres (arrondie), {@link #NO_POSITION} si non lue. */
    static String position(int location, int verticalMm) {
        if (location == LOCATION_PERIPHERAL) {
            return "peripherique";
        }
        if (location != LOCATION_MAINBODY && location != LOCATION_MAINBODY_MOVABLE) {
            return "inconnu";
        }
        if (verticalMm == NO_POSITION) {
            return "inconnu";
        }
        if (verticalMm < -VERTICAL_BAND_MM) {
            return "bas";
        }
        return verticalMm > VERTICAL_BAND_MM ? "haut" : "milieu";
    }

    /** Mode d'écoute : nom d'un {@code MicMode} ; toute autre chaîne devient « autre » (jamais recopiée). */
    static String mode(String micModeName) {
        if (micModeName == null) {
            return "autre";
        }
        String s = micModeName.toLowerCase(Locale.ROOT);
        return s.equals("continuous") || s.equals("conditional") || s.equals("on_demand") ? s : "autre";
    }

    /** Forme de l'empreinte : « name » (ancienne), « hey_name », « aucune » (pas d'empreinte), sinon « autre ». */
    static String form(String printForm) {
        if (printForm == null || printForm.isEmpty()) {
            return "aucune";
        }
        return printForm.equals("name") || printForm.equals("hey_name") ? printForm : "autre";
    }

    /** Séparation : bonne, moyenne, faible, sinon inconnue. */
    static String separation(String label) {
        if (label == null) {
            return "inconnue";
        }
        return label.equals("bonne") || label.equals("moyenne") || label.equals("faible") ? label : "inconnue";
    }

    private static int bit(boolean value) {
        return value ? 1 : 0;
    }
}
