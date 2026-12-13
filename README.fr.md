<p align="center"><img src="docs/clovis-banner.png" alt="Clovis, une boule vivante prise dans un réseau de nœuds" width="820"></p>

<p align="center">
  <a href="https://github.com/Skill2Cochon/C.L.O.V.I.S/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/Skill2Cochon/C.L.O.V.I.S/ci.yml?branch=main&style=for-the-badge&label=CI" alt="CI status"></a>
  <a href="https://github.com/Skill2Cochon/C.L.O.V.I.S/releases/latest"><img src="https://img.shields.io/github/v/release/Skill2Cochon/C.L.O.V.I.S?style=for-the-badge&label=APK&color=8e1b3e" alt="Latest release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-d4a017?style=for-the-badge" alt="License Apache 2.0"></a>
  <img src="https://img.shields.io/badge/Python-stdlib%20only-3776AB?style=for-the-badge&logo=python&logoColor=white" alt="Python standard library only">
  <img src="https://img.shields.io/badge/Android-11%2B%20arm64-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 11+ arm64">
  <a href="https://discord.gg/HxCMQZFzDc"><img src="https://img.shields.io/badge/Discord-Join%20the%20community-5865F2?style=for-the-badge&logo=discord&logoColor=white" alt="Join the Clovis Discord"></a>
</p>

# Clovis

<sub><b>C</b>lever <b>L</b>ittle <b>O</b>pen <b>V</b>alet <b>I</b>n your <b>S</b>martphone (« petit valet ouvert et malin, dans ton téléphone »)</sub>

**Clovis, un assistant vocal dans ton téléphone.** Tu lui parles, il agit dans tes applications. Gratuit, libre, avec le modèle d'IA que tu choisis.

*« Réponds à Paul que j'ai dix minutes de retard. » « Lance mon topo du matin. » « Ajoute Google et Claude à ma veille du matin. » « Silence. »*

[English version](README.md) · **[Site officiel](https://clovis-app.vercel.app/)** ([Fonctionnalités](https://clovis-app.vercel.app/features.html) · [Vie privée & Architecture](https://clovis-app.vercel.app/architecture.html) · [Installation & FAQ](https://clovis-app.vercel.app/install.html))

Vote pour la suite dans **#roadmap**, propose tes idées dans **#ideas-and-votes**.

<p align="center">
  <img src="docs/screens/screen-home.png" alt="Écran d'accueil Clovis et carte d'accord" width="185">&nbsp;
  <img src="docs/screens/screen-topo.png" alt="Topo podcast matinal Clovis avec mails importants filtrés" width="185">&nbsp;
  <img src="docs/screens/screen-privacy.png" alt="Vie privée locale Clovis et zéro serveur cloud" width="185">&nbsp;
  <img src="docs/screens/screen-voice.png" alt="Réglages voix studio Chirp 3 HD et sujets ciblés Clovis" width="185">
</p>

> **Version jeune, on cherche des testeurs.** Il n'a tourné que sur un seul téléphone. Le tien est différent et peut le faire planter : c'est justement ce qu'on veut savoir. [Signale un problème](#aide-nous-à-tester), ou lis d'abord [ce qui manque](#ce-qui-manque). À utiliser [à tes risques et périls](#à-tes-risques-et-périls).

## Ce qu'il fait

- **Il entend sur place.** Le mot d'éveil et la vérification de la voix tournent sur le téléphone, et la dictée aussi avec les moteurs de l'application. S'ils manquent, elle se replie sur la reconnaissance d'Android (ou du navigateur), qui peut envoyer l'audio à son fournisseur.
- **Topo podcast du matin (v2.9).** Un débriefing à deux voix façon NotebookLM couvrant Google Agenda, Google Tasks, la météo, tes sujets Google News ciblés (ex. Google, Claude Anthropic) et tes **mails humains importants filtrés** (publicités, robots no-reply, notifications et courriers sensibles restent protégés). Tu peux ensuite débattre du topo avec Clovis.
- **Il agit dans tes applications.** Il lit l'écran, appuie, écrit, ouvre, appelle, envoie des messages, lance la musique et les minuteurs.
- **Il demande d'abord.** Dès qu'il a lu le message d'un tiers, tout envoi que tu n'as pas dicté attend ton accord, avec le texte entier. Quelques gestes y échappent : recherche de musique, cartes et presse-papiers.
- **Voix studio & auto-configuration vocale.** Personnalité majordome anglais avec parité FR/EN, voix studio Google Cloud TTS Chirp 3 HD `Charon` en option gratuite (plafond 900 000 car./mois), et outil `clovis_settings` pour régler tes options à la voix.
- **Ta clé, ton modèle — ou un modèle local sur le téléphone.** DeepSeek par défaut, ou Claude, Mistral, Gemini, OpenAI, Groq, OpenRouter, ou un serveur local sans clé sur `http://127.0.0.1:<port>/v1`.
- **10 langues intégrées.** Français, anglais, espagnol, allemand, portugais (Brésil), hindi, indonésien, japonais, russe et chinois simplifié.
- **Il sait se taire.** Dis « silence » : il s'arrête, ne répond rien et ferme le micro.

## Bien commencer

L'application suit la langue de ton téléphone (10 langues incluses). Les noms de boutons ci-dessous correspondent à la version française.

1. **Télécharge** l'APK depuis la [dernière version](https://github.com/Skill2Cochon/C.L.O.V.I.S/releases/latest). Android 11 ou plus, arm64.
2. **Vérifie-le.** La page de la version donne le SHA-256 de l'APK. Compare avec le tien : `sha256sum clovis-*.apk` (Linux, macOS, Git Bash) ou `certutil -hashfile clovis-2.17.apk SHA256` (Windows). S'ils diffèrent, supprime le fichier.
3. **Autorise l'installation (sans câble).** Android demande de laisser l'application que tu as utilisée (navigateur, Fichiers) installer des applis inconnues. Autorise, reviens en arrière, puis installe.
   - **Samsung Galaxy (One UI) :** désactive d'abord *Bloqueur automatique* (*Paramètres → Sécurité et confidentialité → Bloqueur automatique → Désactiver*), touche *Plus de détails → Installer quand même* sur Play Protect si demandé, puis *⋮ → Autoriser les paramètres restreints* sur la fiche *Applications → Clovis* avant d'activer l'accessibilité ([guide Samsung](https://clovis-app.vercel.app/install.html#samsung)).
4. **Ouvre Clovis.** Un écran d'accueil (*Bonjour*) dit ce qui reste sur le téléphone et ce qui en sort. Touche *Continuer*.
5. **Entre ta clé d'API** (écran *Mon cerveau*). DeepSeek est choisi par défaut. Touche *Où trouver ma clé* ([platform.deepseek.com/api_keys](https://platform.deepseek.com/api_keys)), crée une clé, colle-la dans *Clé de DeepSeek*, touche *Essayer la clé*, attends *Clé valide*, puis *Continuer*. Le fournisseur facture ta propre carte : fixe-y une limite de dépense. DeepSeek traite tes demandes en Chine ; choisis un autre fournisseur dans la même liste si tu préfères. Tu pourras le changer dans *Réglages > Modèle et clé*.
6. **Accorde les deux permissions obligatoires** (écran suivant). Choisis un mode d'écoute (*En continu* par défaut), puis touche *Autoriser* à côté de *Micro*, puis de *Notifications de l'app*. Android demande chacune (la demande de notifications n'existe que depuis Android 13). Les deux sont nécessaires pour continuer. Si Android en a bloqué une, touche *Ouvrir les réglages*, puis *Autorisations*.
7. **Dis le mot d'éveil.** L'écran d'essai te demande de dire « Hey Jarvis » (le mot d'éveil est toujours Jarvis, voir [ce qui manque](#ce-qui-manque)). Le téléphone répond par un bip. Touche *C'est parti*.
8. **Active le service d'accessibilité.** Sans lui, Clovis ne peut ni lire l'écran ni appuyer. Ouvre *Réglages* (en haut de l'écran principal) *> Ce que je sais faire*, repère *Agir à l'écran* et touche *Ouvrir la page*. Android ouvre ses réglages d'accessibilité : trouve **Clovis**, active-le et accepte. Si l'interrupteur est grisé, reviens, touche *Paramètres restreints d'Android* puis *Ouvrir la fiche de l'app*, autorise les paramètres restreints depuis le menu de cette page Android, puis réessaie. Contacts, appels, SMS et batterie sont sur la même page, facultatifs.
9. **Essaie un premier ordre.** Dis « Hey Jarvis », attends le bip, puis : *« Ouvre l'horloge. »*
10. **Ça ne marche pas ?** Demande sur [Discord](https://discord.gg/HxCMQZFzDc), salon **#install-help**, ou [ouvre une issue](https://github.com/Skill2Cochon/C.L.O.V.I.S/issues/new/choose). Dans l'appli, *Réglages > Avancés > À propos > Signaler un problème* prépare un rapport que tu relis avant de le publier.

## Briques open source réutilisables

Au-delà de l'application Android, C.L.O.V.I.S. publie sous licence Apache-2.0 des briques d'ingénierie **sans aucune dépendance Python externe** et couvertes par **plus de 8 400 tests automatisés** (`pytest` + bancs Java purs) :

- **CPython 3.14 embarqué dans un APK Java pur sans Gradle ni Chaquopy** ([`tools/python-embarque/`](tools/python-embarque/), `ServerService.java` via JNA).
- **DSP audio `MelSpectrum` en Java pur** (`MelSpectrum.java`, 72 contrôles unitaires), remplaçant `melspectrogram.onnx`.
- **Garde-fous déterministes contre les injections de prompt** (`clovis/policy.py`, `clovis/agent_provenance.py`, `clovis/privacy.py`, `clovis/llm_failover.py`) — cloisonnement par nonce, porte de provenance, cartes d'accord, listes noires bancaires/auth et bascule multi-fournisseurs (**Claude / Anthropic**, DeepSeek, Mistral, Gemini, OpenAI, Groq, OpenRouter, serveur local).
- **Connecteurs Google OAuth 2.0 + PKCE & Workspace en bibliothèque standard** (`clovis/google_auth.py`, `gcal.py`, `gtasks.py`, `gcontacts.py`, `gdocs_sheets.py`, `gmail.py`, `gyoutube.py`).

Installable en paquet Python standard (`pip install -e .`) via [`pyproject.toml`](pyproject.toml).

## Ce qui sort du téléphone

- **Vers le fournisseur de modèle choisi :** le texte de ta demande, et ce que les outils ont lu pour elle (écran, notifications, contacts, pièces jointes).
- **Vers Google, seulement si tu le relies :** Agenda, Tâches, Contacts, Profil, YouTube, Docs/Sheets (`drive.file`), et Gmail/Drive optionnels, avec les droits accordés. Voir la [Politique de confidentialité](https://clovis-app.vercel.app/privacy.html) et le [guide Play Store & OAuth](docs/PLAY_STORE_AND_OAUTH.md).
- **Pour le topo du matin, éteint par défaut :** ta ville, saisie ou devinée du fuseau horaire, va à Open-Meteo, et le texte du topo à Gemini si tu ajoutes une clé pour ses voix.
- **Pour un fond d'écran :** l'image est téléchargée du site nommé par toi ou par le modèle.

Le serveur local n'écoute que sur `127.0.0.1`, et les requêtes du pont sont signées.

## Aide-nous à tester

1. Construis-le, ou installe un APK de confiance, et sers-t'en une journée.
2. Un souci ? Ouvre **Réglages > À propos > Signaler un problème**.
3. Relis le rapport, corrige-le, puis publie-le sur GitHub.

Après un plantage, l'application propose le rapport d'elle-même. **Elle n'envoie jamais rien seule.** Le rapport contient les versions de l'application et d'Android, la marque, le modèle, les arrêts récents et les piles d'appels : aucun texte de message, nom, numéro ni clé. Les corrections sont bienvenues aussi : voir [CONTRIBUTING.md](CONTRIBUTING.md).

## Ce qui manque

- **Le mot d'éveil est toujours « Hey Jarvis »**, même si l'assistant s'appelle Clovis : le modèle « Hey Clovis » n'existe pas encore.
- **Son modèle, `hey_jarvis_v0.1.onnx`, est sous CC BY-NC-SA 4.0** (usage non commercial). Il n'est pas dans ce dépôt.
- **Une installation neuve n'est pas encore prouvée.** Le serveur tourne maintenant dans l'application par défaut, sans Termux, mais il n'a été prouvé que sur un téléphone venant d'une version plus ancienne.
- **Un seul téléphone.** Android 11 ou plus, arm64 (cible Android 15 / `targetSdk 35`). Les autres marques ne sont pas encore essayées.
- **Ce qui risque de casser sur les autres marques** (signale-le) : l'écoute coupée par l'économiseur de batterie du fabricant (Samsung, Xiaomi, Huawei, Oppo, OnePlus), l'écoute pendant un appel (écrite pour l'application Téléphone de Google), la voix française sans le moteur de Google, la pastille mal placée, trop peu de mémoire pour le grand modèle de dictée.
- **La validation Google OAuth est en cours.** Les APK officiels intègrent déjà le client OAuth Android (Agenda, Tâches, Contacts, Profil et `drive.file`), et tu peux aussi configurer ton propre client Google Cloud dans les Réglages.
- **La construction ne marche que sous Windows avec Git Bash.**

## Construire

Il faut JDK 17, Python 3.13, le SDK Android (build-tools 35.0.0, plateforme 35), et les bibliothèques et modèles listés avec leur SHA-256 dans [`android/libs/SOURCES.txt`](android/libs/SOURCES.txt). Rien de cela n'est dans ce dépôt.

```bash
python -m pytest -q
bash android/build.sh
```

## À tes risques et périls

Clovis est un projet personnel, **écrit presque entièrement par des modèles d'IA** (« vibe coding »), partagé tel quel et gratuitement. À lire avant d'installer :

- **Une IA pilote ton téléphone.** Elle lit l'écran, les notifications, les messages et les contacts, touche, écrit et envoie. Elle peut mal comprendre, agir dans la mauvaise appli ou envoyer le mauvais texte. Les règles de sécurité ci-dessous réduisent ce risque ; elles ne le suppriment pas.
- **Tu choisis le modèle et le fournisseur.** Tes demandes et ce que l'appli lit pour y répondre partent chez le fournisseur choisi, selon ses conditions. Ce que tu demandes, ce que le modèle répond et ce que le téléphone fait ensuite relèvent de ta responsabilité.
- **Ne l'utilise pas sur un téléphone qui contient des données que tu ne peux pas risquer d'exposer ou de perdre** (travail, santé, argent, secrets d'autrui). Dans ce cas, nous déconseillons ce type de technologie.
- **Aucune garantie, aucune responsabilité.** Comme le disent les sections 7 et 8 de la [licence Apache-2.0](LICENSE), le logiciel est fourni « tel quel », sans garantie d'aucune sorte, et ses auteurs et contributeurs ne sont responsables d'aucun dommage, perte de données, message envoyé, frais ou autre conséquence de son usage.

Tout le monde est le bienvenu pour l'essayer, à ses risques et périls. Cette mention n'est pas un avis juridique.

## Règles de sécurité

Elles sont dans le code, pas dans le modèle : liste noire (banque, crypto, authentification), mots de passe jamais lus ni écrits, cartes d'accord, texte d'un tiers traité comme une donnée. La liste noire est incomplète hors Google et Xiaomi. Pour signaler une faille : [SECURITY.md](SECURITY.md).

## Licences

Clovis est sous licence [Apache-2.0](LICENSE). Les composants tiers gardent la leur ; les modèles actuels du mot d'éveil sont réservés à l'usage non commercial, donc un APK qui les contient aussi. Composants tiers et leurs textes : [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

Sans lien avec Marvel ni Disney.
