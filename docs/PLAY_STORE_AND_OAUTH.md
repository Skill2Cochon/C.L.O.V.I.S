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

Le fichier prêt à téléverser est produit dans `apk/clovis-2.0.aab`.

---

## 4. Checklist Google Play Console

- **Compte développeur** : 25 $ une seule fois à vie ; hébergement & mises à jour automatiques illimitées et gratuites chez Google.
- **Target SDK** : `targetSdkVersion=35` (Android 15) — déjà configuré en 2.0.
- **Sécurité des données (Data Safety)** : déclarer « Aucune donnée collectée par le développeur » (serveur 100 % local sur le téléphone, politique sur `https://clovis-app.vercel.app/privacy.html`).
- **Service d'accessibilité (`BIND_ACCESSIBILITY_SERVICE`)** : fournir une courte vidéo montrant la divulgation visible avant activation et le pilotage d'écran à la voix uniquement sur demande.
- **Permissions SMS / Journal d'appels** : Google refuse presque toujours `READ_SMS`, `SEND_SMS` et `READ_CALL_LOG` pour les applis qui ne sont pas l'appli SMS/Téléphone par défaut. Si la revue Play Store les refuse, les utilisateurs garderont l'accès complet via le service d'accessibilité ou Google Contacts/Gmail sans ces 3 permissions.
- **Test fermé obligatoire (compte personnel)** : 12 testeurs inscrits sur le lien de test fermé pendant 14 jours consécutifs avant le passage en Production publique.
