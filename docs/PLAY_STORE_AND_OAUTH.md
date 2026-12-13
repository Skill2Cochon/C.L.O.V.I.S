# Guide de publication — Google OAuth vérifié & Google Play Store (C.L.O.V.I.S. 2.0)

Ce guide résume les étapes exactes pour :
1. **Supprimer l'écran « Application non vérifiée / À vos risques et périls »** lors de la connexion Google OAuth (gratuit, sans audit CASA).
2. **Publier C.L.O.V.I.S. sur le Google Play Store** (format `.aab`, Android 15 `targetSdk 35`, mises à jour automatiques hébergées gratuitement par Google).

---

## 1. Créer le Client ID OAuth Android dans Google Cloud Console

1. Ouvre [Google Cloud Console](https://console.cloud.google.com/) et crée (ou sélectionne) le projet **C.L.O.V.I.S.**.
2. Active les API Google utilisées par les connecteurs 2.0 :
   - **Google Calendar API**
   - **Google Tasks API**
   - **Google People API** *(Contacts)*
   - **Google Drive API** & **Google Sheets API** *(Docs/Sheets dans `Clovis/` via `drive.file`)*
   - **YouTube Data API v3**
   - *(Optionnel, uniquement si tu veux aussi Gmail / Drive lecture complète : **Gmail API**)*
3. Récupère l'empreinte **SHA-1** de ton keystore de signature (localement, sans la publier) :
   ```bash
   keytool -list -v -keystore ~/.clovis-signature/clovis-release.jks -alias clovis
   ```
   *(Pour le Play Store avec Play App Signing activé, ajoute aussi le SHA-1 de la clé de signature Google Play affichée dans Play Console → Configuration → Intégrité de l'application.)*
4. Dans **API et services → Identifiants → Créer des identifiants → ID client OAuth** :
   - Type : **Android**
   - Nom du package : `app.clovis.pocket`
   - Empreinte SHA-1 : colle le SHA-1 obtenu ci-dessus.
   - Note l'ID client obtenu : `<chiffres>-<chaine>.apps.googleusercontent.com`.

---

## 2. Faire vérifier l'application par Google (supprimer « À vos risques et périls »)

Dans **Écran de consentement OAuth** (Type : **Externe**) :
- **Nom de l'application** : `C.L.O.V.I.S.`
- **Page d'accueil** : `https://clovis-app.vercel.app/`
- **Politique de confidentialité** : `https://clovis-app.vercel.app/privacy.html`
- **Conditions d'utilisation** : `https://clovis-app.vercel.app/terms.html`
- **Domaine autorisé** : `clovis-app.vercel.app`

### Choix des portées (important pour éviter l'audit CASA payant !)
- **Validation GRATUITE et rapide (3–7 jours, zéro audit CASA)** : déclare uniquement les portées **Non sensibles + Sensibles** (`VERIFIED_SERVICES` dans `clovis/google_auth.py`) :
  - `openid`, `userinfo.email`, `userinfo.profile` *(Non sensible)*
  - `https://www.googleapis.com/auth/drive.file` *(Non sensible — Docs, Sheets, Topos créés par Clovis)*
  - `https://www.googleapis.com/auth/calendar.events` & `calendar.readonly` *(Sensible)*
  - `https://www.googleapis.com/auth/tasks` *(Sensible)*
  - `https://www.googleapis.com/auth/contacts.readonly` *(Sensible)*
  - `https://www.googleapis.com/auth/youtube.readonly` *(Sensible)*
- **Ne coche PAS** `gmail.modify` ni `drive.readonly` sur le client public tant que tu ne souhaites pas financer un **audit CASA Tier 2** annuel.
- **Courte vidéo YouTube (non répertoriée, 1–2 min)** demandée par Google : filme l'écran du téléphone montrant l'ouverture de C.L.O.V.I.S. → *Réglages → Connexions → Se connecter avec Google* (en montrant le Client ID dans l'URL du navigateur) → lecture d'un événement Agenda / d'une tâche / création d'une note dans `Clovis/Notes`.

---

## 3. Compiler l'APK et l'AAB avec ton Client ID (sans rien exposer dans git)

```bash
CLOVIS_KEYSTORE_DIR=/c/Users/fadi_/.clovis-signature \
CLOVIS_GOOGLE_CLIENT_ID="123456789012-tonclientid.apps.googleusercontent.com" \
bash android/build.sh
```

Puis générer l'Android App Bundle (`.aab`) signé pour le Play Store (après avoir téléchargé `bundletool-all.jar` depuis GitHub `google/bundletool`) :

```bash
CLOVIS_KEYSTORE_DIR=/c/Users/fadi_/.clovis-signature \
CLOVIS_BUNDLETOOL_JAR=/chemin/vers/bundletool-all.jar \
bash android/build_aab.sh
```

Le fichier prêt à téléverser est produit dans `apk/clovis-<version>.aab` (par ex. `apk/clovis-2.17.aab`).

---

## 4. Checklist Google Play Console

- **Compte développeur** : 25 $ une seule fois à vie ; hébergement & mises à jour automatiques illimitées et gratuites chez Google.
- **Target SDK** : `targetSdkVersion=35` (Android 15) — déjà configuré en 2.0.
- **Sécurité des données (Data Safety)** : déclarer « Aucune donnée collectée par le développeur » (serveur 100 % local sur le téléphone, politique sur `https://clovis-app.vercel.app/privacy.html`).
- **Service d'accessibilité (`BIND_ACCESSIBILITY_SERVICE`)** : fournir une courte vidéo montrant la divulgation visible avant activation et le pilotage d'écran à la voix uniquement sur demande.
- **Permissions SMS / Journal d'appels** : **déjà retirées en 2.0** (`READ_SMS`, `SEND_SMS` et `READ_CALL_LOG` supprimées du manifeste — 15 permissions au total, aucune permission SMS/Call Log restreinte). Clovis passe par l'accès aux notifications, le service d'accessibilité et Google Contacts/Gmail.
- **Test fermé obligatoire (compte personnel)** : 12 testeurs inscrits sur le lien de test fermé pendant 14 jours consécutifs avant le passage en Production publique.

---

## 5. Publier gratuitement sur le Samsung Galaxy Store (supprime le « Bloqueur automatique »)

Sur les Samsung Galaxy récents (One UI 6.1.1 / 7 / 8+), le **Bloqueur automatique** (*Auto Blocker*) est activé par défaut et bloque tout APK hors Google Play Store et **Galaxy Store**. Publier l'APK signé sur le Galaxy Store rend l'installation directe possible en 1 clic sans câble ni manipulation de sécurité.

- **Compte développeur Samsung** : [Samsung Galaxy Store Seller Portal](https://seller.samsungapps.com) — **100 % gratuit** pour les apps gratuites (aucun test fermé de 12 testeurs pendant 14 jours).
- **Binaire & manifeste déjà prêts** : `apk/clovis-2.17.apk` (signé v3 par `clovis-release.jks`, `arm64-v8a`, `minSdkVersion 30`, `targetSdkVersion 35`, même signature que l'APK GitHub).
- **Visuels & textes prêts dans le dépôt** :
  - Icône 512×512 : `site/img/icon-512.png`
  - Bannière promotionnelle : `site/img/clovis-banner.png`
  - Capture d'écran mobile : `site/img/screen-home.png`
  - Politique de confidentialité : `https://clovis-app.vercel.app/privacy.html`
- **Note pour l'équipe de revue Samsung** : préciser que le serveur Python embarqué tourne en localhost (`127.0.0.1`), que le service d'Accessibilité et l'écoute de notifications sont optionnels et déclenchés uniquement par consentement explicite dans l'application, et que l'interface de configuration peut être testée librement (ou avec une clé API de test).

---

## 6. Vérification développeur Android (déploiement Europe / Belgique dès janvier 2027)

À partir de janvier 2027 en Europe (dont la Belgique), les appareils Android certifiés Google imposent la **vérification d'identité du développeur** pour les applications distribuées hors Play Store ; à défaut, l'installation manuelle déclenche un mode avancé avec **redémarrage et délai obligatoire de 24 h**.

- **Ce qu'il faut enregistrer (même sans publier sur le Play Store)** :
  1. Ouvrir un compte **Android Developer Console / Google Play Console** (\$25 une seule fois) et finaliser la vérification d'identité.
  2. Déclarer le nom de package `app.clovis.pocket` dans la console et l'associer à l'empreinte **SHA-256** du certificat de signature (`~/.clovis-signature/clovis-release.jks`) :
     ```bash
     keytool -list -v -keystore ~/.clovis-signature/clovis-release.jks -alias clovis
     ```
  3. L'APK distribué sur GitHub Releases ou `https://clovis-app.vercel.app/` reste ainsi installable librement et sans câble, sans blocage de 24 h.
