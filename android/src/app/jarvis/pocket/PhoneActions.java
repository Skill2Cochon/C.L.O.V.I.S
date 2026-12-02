package app.jarvis.pocket;

import java.util.List;
import java.util.Map;

/**
 * Gestes du téléphone servis par le pont (sous-lot L2 : fonctions sans risque ; L3 : lectures ; L4 : envoi de SMS). Interface pure : le routeur et les
 * bancs ne dépendent pas d'Android ; {@code AndroidPhoneActions} est l'implémentation réelle.
 * Les arguments sont déjà validés par {@link BridgeRouter}.
 */
interface PhoneActions {

    /** Refus explicite (permission, Ne pas déranger, aucune lampe…) rendu tel quel dans l'enveloppe d'erreur. */
    final class Failure extends Exception {
        final String code;
        final String text;
        /** Id d'accès manquant (lot 4, champ `need` de l'enveloppe d'erreur) ; null s'il se déduit du code. */
        final String need;

        Failure(String code, String text) {
            this(code, text, null);
        }

        Failure(String code, String text, String need) {
            super(code, null, false, false);
            this.code = code;
            this.text = text;
            this.need = need;
        }
    }

    /** {percentage, status, plugged, health, temperature} (formats Termux, voir BridgeFormat.battery). */
    Map<String, Object> battery() throws Failure;

    /** `streamType` = AudioManager.STREAM_*, `level` >= 0, borné au maximum du flux ; rend {level, max}. */
    Map<String, Object> setVolume(int streamType, int level) throws Failure;

    /** Lampe du dos d'abord ; rend {on}. */
    Map<String, Object> torch(boolean on) throws Failure;

    /** Écrit le presse-papiers (étiquette « Jarvis »). Aucune lecture n'existe. */
    void setClipboard(String text) throws Failure;

    /** Image déjà décodée du base64 ; écran de verrouillage si `lockscreen`, sinon écran d'accueil. */
    void setWallpaper(byte[] image, boolean lockscreen) throws Failure;

    // ---- lectures (L3). Lignes brutes ; tri, limite et format Termux dans BridgeFormat. Permission absente :
    // Failure("permission", nom lisible) ; accès aux notifications non relié : Failure("listener_off", null).
    // Jamais de liste vide à la place d'un refus ou d'une lecture impossible.

    /** Tous les numéros du carnet (READ_CONTACTS). */
    List<PhoneRows.Contact> contacts() throws Failure;

    /** Les `limit` appels les plus récents au moins (READ_CALL_LOG) ; `limit` déjà borné à 1..500. */
    List<PhoneRows.Call> callLog(int limit) throws Failure;

    /** Les `limit` SMS les plus récents au moins, tous types (READ_SMS) ; `limit` déjà borné à 1..500. */
    List<PhoneRows.Sms> smsList(int limit) throws Failure;

    /** Instantané des notifications actives, lu par l'instance reliée de MessageListener. */
    List<PhoneRows.Notice> notifications() throws Failure;

    // ---- écriture (L4). Une seule tentative, jamais de nouvel essai : une erreur ou un délai remonte tel quel.

    /**
     * Envoie `parts` (déjà découpé par SmsRules.split, non vide) à `number` (déjà nettoyé et validé), puis attend
     * l'accusé d'envoi de chaque partie (20 s). Rend le nombre de parties confirmées. Permission absente :
     * Failure("permission", nom lisible) ; refus du réseau : Failure("internal", phrase) ; pas d'accusé :
     * Failure("timeout", phrase).
     */
    int sendSms(String number, List<String> parts) throws Failure;

    /** {nom de permission Android : accordée} pour les routes servies. */
    Map<String, Boolean> permissions();

    /** Service d'accessibilité de Jarvis relié (L5). Les routes d'écran passent par {@link ScreenActions}. */
    boolean accessibilityConnected();

    /** Accès aux notifications de Jarvis relié (L3 ; faux avant). */
    boolean listenerConnected();
}
