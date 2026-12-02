<p align="center"><img src="docs/clovis-banner.png" alt="Clovis, une boule vivante prise dans un réseau de nœuds" width="820"></p>

# Clovis

**Un Jarvis, dans ton téléphone.** Tu lui parles, il agit dans tes applications. Gratuit, libre, avec le modèle d'IA que tu choisis.

*« Réponds à Paul que j'ai dix minutes de retard. » « Qu'est-ce que j'ai raté ? » « Silence. »*

[English version](README.md)

> **Version jeune, on cherche des testeurs.** Il n'a tourné que sur un seul téléphone. Le tien est différent et peut le faire planter : c'est justement ce qu'on veut savoir. [Signale un problème](#aide-nous-à-tester), ou lis d'abord [ce qui manque](#ce-qui-manque). À utiliser [à tes risques et périls](#à-tes-risques-et-périls).

## Ce qu'il fait

- **Il entend sur place.** Le mot d'éveil et la vérification de la voix tournent sur le téléphone, et la dictée aussi avec les moteurs de l'application. S'ils manquent, elle se replie sur la reconnaissance d'Android (ou du navigateur), qui peut envoyer l'audio à son fournisseur.
- **Il agit dans tes applications.** Il lit l'écran, appuie, écrit, ouvre, appelle, envoie des messages, lance la musique et les minuteurs.
- **Il demande d'abord.** Dès qu'il a lu le message d'un tiers, tout envoi que tu n'as pas dicté attend ton accord, avec le texte entier. Quelques gestes y échappent : recherche de musique, cartes et presse-papiers.
- **Ta clé, ton modèle.** DeepSeek par défaut, ou Claude, Mistral, Gemini, OpenAI, Groq, OpenRouter, ou ton propre serveur.
- **Il sait se taire.** Dis « silence » : il s'arrête, ne répond rien et ferme le micro.

## Ce qui sort du téléphone

- **Vers le fournisseur de modèle choisi :** le texte de ta demande, et ce que les outils ont lu pour elle (écran, notifications, contacts, pièces jointes).
- **Vers Google, seulement si tu le relies :** Gmail, Agenda, Tâches et Drive, avec les droits accordés.
- **Pour le topo du matin, éteint par défaut :** ta ville, saisie ou devinée du fuseau horaire, va à Open-Meteo, et le texte du topo à Gemini si tu ajoutes une clé pour ses voix.
- **Pour un fond d'écran :** l'image est téléchargée du site nommé par toi ou par le modèle.

Le serveur local n'écoute que sur `127.0.0.1`, et les requêtes du pont sont signées.

## Aide-nous à tester

1. Construis-le, ou installe un APK de confiance, et sers-t'en une journée.
2. Un souci ? Ouvre **Réglages > À propos > Signaler un problème**.
3. Relis le rapport, corrige-le, puis publie-le sur GitHub.

Après un plantage, l'application propose le rapport d'elle-même. **Elle n'envoie jamais rien seule.** Le rapport contient les versions de l'application et d'Android, la marque, le modèle, les arrêts récents et les piles d'appels : aucun texte de message, nom, numéro ni clé. Les corrections sont bienvenues aussi : voir [CONTRIBUTING.md](CONTRIBUTING.md).

## Ce qui manque

- **Le mot d'éveil est toujours « Hey Jarvis »**, comme le nom que l'assistant se donne. « Hey Clovis » n'existe pas encore.
- **Son modèle, `hey_jarvis_v0.1.onnx`, est sous CC BY-NC-SA 4.0** (usage non commercial). Il n'est pas dans ce dépôt.
- **Une installation neuve n'est pas encore prouvée.** Le serveur tourne maintenant dans l'application par défaut, sans Termux, mais il n'a été prouvé que sur un téléphone venant d'une version plus ancienne.
- **Un seul téléphone.** Android 11 ou plus, arm64. Les autres marques ne sont pas essayées ; l'interface est en français.
- **Ce qui risque de casser sur les autres marques** (signale-le) : l'écoute coupée par l'économiseur de batterie du fabricant (Samsung, Xiaomi, Huawei, Oppo, OnePlus), l'écoute pendant un appel (écrite pour l'application Téléphone de Google), la voix française sans le moteur de Google, la pastille mal placée, trop peu de mémoire pour le grand modèle de dictée.
- **Aucun client Google fourni.** Il faut créer le sien.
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
