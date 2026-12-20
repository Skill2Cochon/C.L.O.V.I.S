#!/usr/bin/env bash
# Compile l'APK Clovis sans Gradle : aapt2 -> javac -> d8 -> zipalign -> apksigner.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK="$(cd "${ANDROID_SDK:-$ROOT/../tools/android-sdk}" && pwd)"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
export JAVA_HOME="${JAVA_HOME:-/c/Program Files/Eclipse Adoptium/jdk-17.0.15.6-hotspot}"
JBIN="$JAVA_HOME/bin"

BUILD="$ROOT/build"
# Clé de signature : hors du dépôt si CLOVIS_KEYSTORE_DIR est donné (gardez-en une copie : sans elle, plus de mise à jour)
KS_DIR="${CLOVIS_KEYSTORE_DIR:-$ROOT/keystore}"
KS="$KS_DIR/clovis.jks"
PASS_FILE="$KS_DIR/pass.txt"
ALIAS="clovis"
ORT_AAR="$ROOT/libs/onnxruntime-android-1.31.1.aar"
VOSK_AAR="$ROOT/libs/vosk-android-0.3.75.aar"
JNA_AAR="$ROOT/libs/jna-5.19.1.aar"
SHERPA_JAR="$ROOT/libs/sherpa-onnx-jvm-2.0.1.jar"
SHERPA_AAR="$ROOT/libs/sherpa-onnx-static-link-onnxruntime-2.0.1.aar"

# Chemins au format Windows pour les outils natifs
win() { cygpath -m "$1"; }

# Numéro de version UNIQUE (30/11) : clovis/VERSION, le même pour l'app, le serveur et la page.
# versionCode = (majeur - 1) * 1000 + mineur, comme clovis/version.py (1.65 -> 65 ; 2.0 -> 1000).
VERSION_FILE="$ROOT/../clovis/VERSION"
[ -f "$VERSION_FILE" ] || { echo "ERREUR : clovis/VERSION manque (numéro de version unique)" >&2; exit 1; }
VERSION_NAME="$(tr -d ' \r\n' < "$VERSION_FILE")"
[[ "$VERSION_NAME" =~ ^([0-9]+)\.([0-9]+)$ ]] || { echo "ERREUR : clovis/VERSION mal formé (attendu majeur.mineur)" >&2; exit 1; }
VERSION_MAJOR=$((10#${BASH_REMATCH[1]})); VERSION_MINOR=$((10#${BASH_REMATCH[2]}))
{ [ "$VERSION_MAJOR" -ge 1 ] && [ "$VERSION_MINOR" -lt 1000 ]; } || { echo "ERREUR : clovis/VERSION hors bornes" >&2; exit 1; }
VERSION_CODE=$(( (VERSION_MAJOR - 1) * 1000 + VERSION_MINOR ))
echo "==> Version $VERSION_NAME (versionCode $VERSION_CODE)"
# Le manifeste suit le fichier de version (aucun numéro en dur dans ce script).
sed -i -E "s/android:versionCode=\"[0-9]+\"/android:versionCode=\"$VERSION_CODE\"/; s/android:versionName=\"[^\"]*\"/android:versionName=\"$VERSION_NAME\"/" "$ROOT/AndroidManifest.xml"

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$KS_DIR"

echo "==> Keystore"
if [ ! -f "$KS" ]; then
  head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n' > "$PASS_FILE"
  "$JBIN/keytool" -genkeypair -keystore "$(win "$KS")" -storetype PKCS12 \
    -storepass:file "$(win "$PASS_FILE")" -keypass:file "$(win "$PASS_FILE")" \
    -alias "$ALIAS" -keyalg RSA -keysize 3072 -validity 10000 \
    -dname "CN=Clovis, O=Clovis" >/dev/null
fi
[ -f "$PASS_FILE" ] || { echo "pass.txt manquant à côté du keystore" >&2; exit 1; }

echo "==> aapt2 compile"
"$BT/aapt2.exe" compile --dir "$(win "$ROOT/res")" -o "$(win "$BUILD/res.zip")"

MANIFEST_IN="$ROOT/AndroidManifest.xml"
OAUTH_JAVA_DIR=""
OAUTH_SCHEME=""
if [ -n "${CLOVIS_GOOGLE_CLIENT_ID:-}" ]; then
  [[ "$CLOVIS_GOOGLE_CLIENT_ID" =~ ^[0-9]{6,20}-[a-z0-9]{8,64}\.apps\.googleusercontent\.com$ ]] || { echo "ERREUR : CLOVIS_GOOGLE_CLIENT_ID mal formé" >&2; exit 1; }
  OAUTH_SCHEME="com.googleusercontent.apps.${CLOVIS_GOOGLE_CLIENT_ID%.apps.googleusercontent.com}"
  MANIFEST_IN="$BUILD/AndroidManifest.xml"
  sed "s/com\.googleusercontent\.apps\.123456789012-exempleexempleexempleexempleexem/$OAUTH_SCHEME/g" "$ROOT/AndroidManifest.xml" > "$MANIFEST_IN"
  OAUTH_JAVA_DIR="$BUILD/oauth_src/app/clovis/pocket"
  mkdir -p "$OAUTH_JAVA_DIR"
  sed "s/com\.googleusercontent\.apps\.123456789012-exempleexempleexempleexempleexem/$OAUTH_SCHEME/g" \
    "$ROOT/src/app/clovis/pocket/OAuthReturn.java" > "$OAUTH_JAVA_DIR/OAuthReturn.java"
  echo "==> OAuth Android client ID injecté dans le build (manifeste + OAuthReturn, hors git)"
fi

echo "==> aapt2 link"
"$BT/aapt2.exe" link -o "$(win "$BUILD/base.apk")" -I "$(win "$ANDROID_JAR")" \
  --manifest "$(win "$MANIFEST_IN")" --java "$(win "$BUILD/gen")" \
  --min-sdk-version 30 --target-sdk-version 35 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  "$(win "$BUILD/res.zip")"

echo "==> garde vie privée de la mesure (aucun nom ni adresse de périphérique)"
if grep -nE 'getProductName|getAddress|getDescription' "$ROOT"/src/app/clovis/pocket/WakeChain*.java "$ROOT"/src/app/clovis/pocket/WakeStats*.java; then
  echo "ERREUR : méthode interdite dans la mesure de l'éveil (nom ou adresse de périphérique)"; exit 1
fi

echo "==> gardes de la voix (1.45 : le flux part par morceau, jamais par un réglage persistant du moteur)"
POCKET="$ROOT/src/app/clovis/pocket"
# 1. Les attributs audio du moteur sont persistants et ne s'effacent pas : interdits partout dans les sources.
if grep -rn 'setAudioAttributes' "$ROOT/src" | grep -v '/TopoPlayer\.java:'; then
  echo "ERREUR : setAudioAttributes dans android/src (le flux de la voix passe par KEY_PARAM_STREAM, morceau par morceau)"; exit 1
fi
# 2. Toute voix qui parle passe par VoiceRoute : fichier par fichier, puis appel par appel.
SPEAKERS="$(grep -lE 'tts\.speak\(' "$POCKET"/*.java || true)"
[ -n "$SPEAKERS" ] || { echo "ERREUR : aucun appel à tts.speak trouvé (la garde de la voix ne vérifie plus rien)"; exit 1; }
while IFS= read -r f; do
  if ! grep -q 'VoiceRoute' "$f"; then
    echo "ERREUR : $(basename "$f") appelle tts.speak sans VoiceRoute"; exit 1
  fi
  if grep -nE 'tts\.speak\(' "$f" | grep -v 'params(route\.next())'; then
    echo "ERREUR : $(basename "$f") : un tts.speak ne prend pas son flux de VoiceRoute (params(route.next()))"; exit 1
  fi
done <<< "$SPEAKERS"
# 3. Le bip suit la voix : plus de flux multimédia en dur dans le service.
if grep -n 'STREAM_MUSIC' "$POCKET/WakeService.java"; then
  echo "ERREUR : STREAM_MUSIC en dur dans WakeService (le bip prend le flux de VoiceRoute.beepStream)"; exit 1
fi
# 4. Relecture du 23/11 : le branchement que les bancs ne voient pas (classes Android), tenu par le texte.
voice_guard() { echo "ERREUR : garde de la voix : $1"; exit 1; }
# Une seule pose de la clé de flux, avec le numéro rendu par VoiceRoute.Pure.streamKey (jamais 3 : multimédia sans clé).
KEY_PUTS="$(grep -rnE 'put[A-Za-z]*\([^;]*(PARAM_STREAM|"streamType")' "$ROOT/src" || true)"
[ "$(printf '%s\n' "$KEY_PUTS" | grep -c .)" = 1 ] || voice_guard "la clé de flux doit être posée une seule fois dans android/src"
printf '%s\n' "$KEY_PUTS" | grep -q 'VoiceLevelProbe\.java:[0-9]*: *bundle\.putInt(TextToSpeech\.Engine\.KEY_PARAM_STREAM, type);' \
  || voice_guard "la clé de flux doit être posée par VoiceLevelProbe, avec le numéro de streamKey"
grep -q 'Integer type = VoiceRoute\.Pure\.streamKey(stream);' "$POCKET/VoiceLevelProbe.java" || voice_guard "VoiceLevelProbe ne prend plus son flux de VoiceRoute.Pure.streamKey"
# Une session audio par flux (jamais deux flux sur une session : la piste serait refusée par le mélangeur).
grep -q 'sessionOf(VoiceRoute\.Pure\.sessionSlot(type))' "$POCKET/VoiceLevelProbe.java" || voice_guard "un morceau hors multimédia doit prendre la session de son flux (sessionSlot)"
# Le drapeau « spontané » : la question du copilote (service), la notification lue (page), le bip de la question ; rien d'autre.
grep -q 'route\.begin(PresenceGate\.isQuestion(text),' "$POCKET/ServiceVoice.java" || voice_guard "ServiceVoice ne passe plus le drapeau spontané (PresenceGate.isQuestion)"
grep -q 'route\.begin(VoiceStream\.pageSpontaneous(text),' "$POCKET/SpeechController.java" || voice_guard "SpeechController ne passe plus le drapeau spontané (VoiceStream.pageSpontaneous)"
[ "$(grep -rn 'route\.begin(' "$ROOT/src" | grep -c .)" = 2 ] || voice_guard "route.begin doit être appelé deux fois (voix du service, voix de la page)"
[ "$(grep -rn 'beep(true)' "$ROOT/src" | grep -c .)" = 4 ] || voice_guard "quatre bips spontanés attendus, tous pour la question du copilote (fil de veille : 2, micro court : 2)"
if grep -rln 'beep(true)' "$ROOT/src" | grep -vE '/(WakeService|ParleMic)\.java$'; then voice_guard "un bip spontané hors de WakeService et ParleMic"; fi
# Aucune autre voix ni aucun autre bip : le moteur de synthèse et le générateur de bip ne sont créés qu'aux endroits connus.
if grep -rlE 'new TextToSpeech\(' "$ROOT/src" | grep -vE '/(ServiceVoice|SpeechController|TopoSynth)\.java$'; then voice_guard "une voix (TextToSpeech) est créée hors de ServiceVoice, SpeechController et TopoSynth (échantillon du topo, exception nommée)"; fi; if grep -lE 'engine\.speak\(' "$POCKET"/*.java | grep -v '/TopoSynth\.java$'; then voice_guard "engine.speak hors de TopoSynth (exception nommée)"; fi
grep -rqE 'new ToneGenerator\(' "$ROOT/src" || voice_guard "aucun bip trouvé (la garde du bip ne vérifie plus rien)"
if grep -rnE 'new ToneGenerator\(' "$ROOT/src" | grep -v 'Beeper\.java:[0-9]*: .*new ToneGenerator(VoiceRoute\.beepStream('; then voice_guard "un bip ne prend pas son flux de VoiceRoute.beepStream"; fi
# Ne pas déranger et alarmes : la politique appliquée (consolidée), jamais celle par défaut de l'utilisateur.
grep -q 'getConsolidatedNotificationPolicy()' "$POCKET/VoiceRoute.java" || voice_guard "VoiceRoute doit lire la politique Ne pas déranger consolidée"
if grep -n '\.getNotificationPolicy()' "$POCKET"/VoiceRoute*.java; then voice_guard "VoiceRoute lit la politique par défaut au lieu de la politique appliquée"; fi
# Phrase coupée par un appel : pas d'écoute de suite derrière.
# 1.48 (lot A) : la voix est au cœur (CoreVoice), l'écoute de suite au service du mot d'éveil : les deux moitiés du branchement.
grep -q 'client\.onSpeechEnding(voice\.wasCutByCall());' "$POCKET/CoreVoice.java" || voice_guard "CoreVoice ne passe plus « coupée par un appel » au client du micro"
grep -q 'if (!cutByCall) WakeBus\.requestFollowUp();' "$POCKET/WakeService.java" || voice_guard "une phrase coupée par un appel ne doit pas ouvrir d'écoute de suite"
# Vie privée (même règle que la mesure de l'éveil) : la lecture des sorties audio ne prend que leur type.
if grep -nE 'getProductName|getAddress|getDescription' "$POCKET"/VoiceRoute*.java "$POCKET"/VoiceStream*.java; then
  echo "ERREUR : méthode interdite dans la voix (nom ou adresse de périphérique)"; exit 1
fi

echo "==> gardes du topo du matin (1.51 : branchements Android que les bancs ne voient pas, tenus par le texte)"
topo_guard() { echo "ERREUR : garde du topo : $1"; exit 1; }
# Seul TopoPlayer pose des attributs audio (MediaPlayer + focus) : flux MÉDIA, jamais le flux d'alarme, pas de verrou d'éveil.
grep -q 'setUsage(AudioAttributes.USAGE_MEDIA)' "$POCKET/TopoPlayer.java" || topo_guard "TopoPlayer doit lire sur le flux média (USAGE_MEDIA)"
if grep -rn 'USAGE_ALARM\|STREAM_ALARM' "$POCKET"/Topo*.java; then topo_guard "le topo ne passe jamais par le flux d'alarme"; fi
if grep -n 'setWakeMode\|WAKE_LOCK\|WakeLock' "$POCKET"/Topo*.java; then topo_guard "aucun verrou d'éveil (permission non ajoutée)"; fi
# Aucune écriture Google, aucune portée Drive dans l'app : le PC copie, le serveur local lit.
if grep -n 'googleapis\|drive\.readonly' "$POCKET"/Topo*.java; then topo_guard "l'app ne parle jamais à Google pour le topo"; fi
# Le topo ne part qu'au déverrouillage (USER_PRESENT) et la lecture ne vient que d'un play du serveur.
grep -q 'lockReporter.addUnlockCallback(topo::onUnlock);' "$POCKET/ClovisCore.java" || topo_guard "le déverrouillage n'est plus branché sur le topo"
[ "$(grep -c 'fireUnlock();' "$POCKET/DeviceLockReporter.java")" = 1 ] || topo_guard "fireUnlock doit être appelé une seule fois (USER_PRESENT)"
[ "$(grep -c 'startPlayback(' "$POCKET/TopoCoordinator.java")" = 4 ] || topo_guard "startPlayback : une définition et trois appels seulement (décision, accord, commande)"
if grep -n 'AlarmManager\|AlarmClock\|SET_ALARM' "$POCKET"/Topo*.java; then topo_guard "le topo ne touche jamais à l'alarme"; fi
# Permissions contrôlées : 17 (15 de la 2.0 + ACCESS_WIFI_STATE & CHANGE_WIFI_MULTICAST_STATE pour Cast local).
[ "$(grep -c '<uses-permission' "$ROOT/AndroidManifest.xml")" = 17 ] || topo_guard "le manifeste doit garder 17 permissions"
grep -q "android:versionCode=\"$VERSION_CODE\"" "$ROOT/AndroidManifest.xml" || topo_guard "versionCode du manifeste : $VERSION_CODE (clovis/VERSION)"
# 1.61 (relecture) : bump() (la page prend la main, STOP de la page, écoute muette) coupe aussi le suivi d'une routine.
grep -A2 'int bump()' "$POCKET/CoreRuns.java" | grep -q 'signalRuns.decrementAndGet()' || topo_guard "CoreRuns.bump doit couper le suivi de routine (signalRuns)"

echo "==> gardes de la télécommande média, du minuteur et du guidage (1.52 : branchements que les bancs ne voient pas)"
media_guard() { echo "ERREUR : garde média : $1"; exit 1; }
# Tout lancement d'activité depuis l'arrière-plan passe par le service d'accessibilité lié (current() + onWorker + launch), jamais un startActivity direct.
if grep -nE 'startActivity|PendingIntent' "$POCKET/AndroidMediaActions.java"; then media_guard "AndroidMediaActions ne lance rien lui-même : tout passe par ClovisAccessibilityService.launch"; fi
grep -q 'ClovisAccessibilityService.current();' "$POCKET/AndroidMediaActions.java" || media_guard "le lancement doit lire ClovisAccessibilityService.current() (nul = 503 a11y_off)"
grep -q 'service.onWorker(() -> {' "$POCKET/AndroidMediaActions.java" || media_guard "le lancement doit passer par onWorker"
grep -q 'ScreenRules.NODE_WAIT_MS' "$POCKET/AndroidMediaActions.java" || media_guard "le lancement doit attendre ScreenRules.NODE_WAIT_MS"
# La télécommande passe par le composant de MessageListener (aucune permission MEDIA_CONTENT_CONTROL).
grep -q 'new ComponentName(context, MessageListener.class)' "$POCKET/AndroidMediaActions.java" || media_guard "getActiveSessions doit prendre le ComponentName de MessageListener"
if grep -rn 'MEDIA_CONTENT_CONTROL' "$ROOT/AndroidManifest.xml"; then media_guard "aucune permission média : MEDIA_CONTENT_CONTROL est interdite"; fi
# Journal : jamais le contenu (titre, artiste, recherche, lieu, étiquette).
if grep -nE 'Log\.[a-z]\(.*(title|artist|query|label|METADATA)' "$POCKET/AndroidMediaActions.java"; then media_guard "un journal média cite un contenu (titre, artiste, recherche, lieu ou étiquette)"; fi
# ListenActions (l'écoute) n'est pas touchée : le minuteur direct vit dans ClockPlans.
if grep -n 'ClockPlans\|MediaActions' "$POCKET/ListenActions.java"; then media_guard "ListenActions ne dépend pas du minuteur direct"; fi
# Seules des déclarations <queries> s'ajoutent au manifeste : 5 entrées de la 1.52.
for q in 'package android:name="com.google.android.apps.youtube.music"' 'package android:name="com.google.android.apps.maps"' 'android.media.action.MEDIA_PLAY_FROM_SEARCH' 'android:scheme="geo"' 'android:scheme="google.navigation"'; do
  grep -qF "$q" "$ROOT/AndroidManifest.xml" || media_guard "<queries> : « $q » manque au manifeste"
done

echo "==> gardes de l'écoute (1.46 : les branchements Android que les bancs ne voient pas, tenus par le texte)"
listen_guard() { echo "ERREUR : garde de l'écoute : $1"; exit 1; }
# La trace durable : ouverte par le pilote, donnée à la boucle (sinon ecoute.log reste vide sans aucune erreur).
grep -q 'ListenTrace\.init(context\.getFilesDir());' "$POCKET/ListenDriver.java" || listen_guard "ListenDriver n'ouvre plus la trace (ListenTrace.init)"
grep -q 'this\.loop\.trace = ListenTrace\.shared();' "$POCKET/ListenDriver.java" || listen_guard "ListenDriver ne donne plus la trace à la boucle"
# Un micro rendu muet pendant un appel s'écrit (étape MUET) : c'est une des causes d'une fin d'appel sans texte.
grep -q 'ListenTrace\.shared()\.muet(now);' "$POCKET/ListenMic.java" || listen_guard "ListenMic n'écrit plus l'étape MUET"
# Les deux canaux de l'écoute, et eux seuls : ni son ni vibration. Le canal du bandeau est d'importance haute : sans cela il sonnerait.
[ "$(grep -c 'new NotificationChannel(' "$POCKET/ListenNotifier.java")" = 2 ] || listen_guard "ListenNotifier doit créer deux canaux (muet, bandeau du résultat)"
[ "$(grep -c 'c\.setSound(null, null);' "$POCKET/ListenNotifier.java")" = 2 ] || listen_guard "un canal de l'écoute n'est plus sans son"
[ "$(grep -c 'c\.enableVibration(false);' "$POCKET/ListenNotifier.java")" = 2 ] || listen_guard "un canal de l'écoute n'est plus sans vibration"
[ "$(grep -c 'NotificationManager\.IMPORTANCE_LOW);' "$POCKET/ListenNotifier.java")" = 1 ] || listen_guard "le canal muet de l'écoute doit rester d'importance basse"
[ "$(grep -c 'NotificationManager\.IMPORTANCE_HIGH);' "$POCKET/ListenNotifier.java")" = 1 ] || listen_guard "un seul canal d'importance haute attendu (le bandeau du résultat)"
# « Délai déjà passé. » : la phrase du serveur est montrée, à la place de « fait ».
grep -q 'notifier\.message(outcome\.notice);' "$POCKET/ListenDecider.java" || listen_guard "ListenDecider ne montre plus la notice du serveur"
# Relecture de la 1.46 : l'accord porte son heure, le minuteur part avec le reste du moment (jamais tard par la page).
grep -q 'ListenTrace\.shared(), SystemClock\.elapsedRealtime()));' "$POCKET/ListenDecider.java" || listen_guard "ListenDecider ne note plus l'heure de l'accord (horloge monotone)"
grep -q 'ListenAction due = action\.due(SystemClock\.elapsedRealtime());' "$POCKET/ListenActions.java" || listen_guard "ListenActions ne calcule plus le reste au lancement"
grep -q 'String cause = due == null ? Texts\.LATE : start(context, due);' "$POCKET/ListenActions.java" || listen_guard "ListenActions ne lance plus le minuteur avec son reste"
# Relecture de la 1.46 : téléphone verrouillé, le bandeau ne porte aucun mot du résumé.
grep -q 'boolean locked = guard == null || guard\.isKeyguardLocked();' "$POCKET/ListenResultNotice.java" || listen_guard "ListenResultNotice ne lit plus le verrou"
grep -q 'ListenResults\.Notice\.of(view, locked);' "$POCKET/ListenResultNotice.java" || listen_guard "ListenResultNotice ne passe plus le verrou au choix du texte"
# Décision D3 : l'Horloge s'ouvre toujours, jamais de minuteur ni d'alarme posés sans son écran.
if grep -rnE 'EXTRA_SKIP_UI, *true' "$ROOT/src"; then listen_guard "EXTRA_SKIP_UI doit rester faux"; fi
grep -q 'static final boolean SKIP_UI = false;' "$POCKET/ListenActions.java" || listen_guard "ListenActions.Plan.SKIP_UI doit rester faux"

echo "==> gardes du cœur (1.48, lot A : un hôte toujours présent, possédé par BridgeService)"
core_guard() { echo "ERREUR : garde du cœur : $1"; exit 1; }
for pat in 'new ListenDriver(' 'new OutboxWatcher(' 'new WaitWatcher(' 'PowerWatch.start(' 'new CopilotBridge(' 'new DeviceLockReporter(' 'new TopoCoordinator(' 'CommandGate.install('; do
  FOUND="$(grep -rlF "$pat" "$ROOT/src" || true)"
  [ "$(printf '%s\n' "$FOUND" | grep -c .)" = 1 ] && printf '%s\n' "$FOUND" | grep -q '/ClovisCore\.java$' \
    || core_guard "« $pat » doit n'apparaître que dans ClovisCore.java"
done
if grep -nE 'class (ListenHost|ServiceSide)\b' "$POCKET/WakeService.java"; then core_guard "WakeService ne doit plus contenir ListenHost ni ServiceSide"; fi
grep -q 'core = ClovisCore\.start(this);' "$POCKET/BridgeService.java" || core_guard "BridgeService ne crée plus le cœur"
grep -q 'core\.stop();' "$POCKET/BridgeService.java" || core_guard "BridgeService n'arrête plus le cœur"
[ "$(wc -l < "$POCKET/WakeService.java")" -lt 2500 ] || core_guard "WakeService dépasse 2 500 lignes"
# Reprise 2 : l'arrêt de l'écoute des appels tourne AVANT le removeCallbacksAndMessages(null) du cœur (fil principal).
grep -q 'if (android\.os\.Looper\.myLooper() == main\.getLooper()) {' "$POCKET/ListenCalls.java" || core_guard "ListenCalls.shutdown doit appeler stopAll tout de suite sur le fil principal"
# Reprise 2 : démarrage du cœur atomique (ce qui a démarré est arrêté sur échec) et retenté par le pont.
grep -q 'core\.stop();' "$POCKET/ClovisCore.java" || core_guard "ClovisCore.start doit arrêter un cœur à moitié démarré"
grep -q 'CoreRoute\.coreStartWanted(core != null, destroyed)' "$POCKET/BridgeService.java" || core_guard "BridgeService ne retente plus le cœur"
grep -q 'giveUp(MSG_NO_CORE, CoreRoute\.giveUpClearsSetting(true))' "$POCKET/WakeService.java" || core_guard "sans cœur, le réglage du mot d'éveil ne doit pas être effacé"
# Reprise 2 : widget Silence sans service = arrêt complet du cœur ; dictée : SttHolder seul propriétaire de son état.
grep -q 'coreHook\.onStopRequested();' "$POCKET/WidgetActionReceiver.java" || core_guard "le widget ne fait plus l'arrêt complet par le cœur"
if grep -n 'dictationState = WakeBus\.DICTATION_NONE' "$POCKET/WakeService.java"; then core_guard "WakeService ne doit plus écrire l'état de la dictée"; fi

echo "==> garde de l'apprentissage de la voix (1.49 : la trace des refus, branchement que les bancs ne voient pas)"
grep -q 'LearnTrace\.init(activity\.getFilesDir());' "$POCKET/VoiceEnroller.java" || { echo "ERREUR : VoiceEnroller n'ouvre plus la trace des refus (LearnTrace.init)"; exit 1; }
grep -q 'traceRefusal(kind, clip, maxRms, share, problem);' "$POCKET/VoiceEnroller.java" || { echo "ERREUR : VoiceEnroller n'écrit plus les refus d'étape"; exit 1; }
# Reprise 1.49 : judgeClip et problemOf sont testés par SpeechShareCheck sur un vrai Clip ; reste à vérifier qu'ils sont appelés.
grep -q 'SpeechShare\.judgeClip(clip)' "$POCKET/VoiceEnroller.java" || { echo "ERREUR : la lecture n'est plus jugée par SpeechShare.judgeClip"; exit 1; }
grep -q 'return SpeechShare\.problemOf(share, MSG_TOO_QUIET, MSG_TOO_SHORT);' "$POCKET/VoiceEnroller.java" || { echo "ERREUR : le refus de la lecture ne passe plus par SpeechShare.problemOf"; exit 1; }
grep -q ': isAlone ? checkAlone(clip, sessionName.display) : checkSpeech(share);' "$POCKET/VoiceEnroller.java" || { echo "ERREUR : l'étape de lecture n'appelle plus checkSpeech(share)"; exit 1; }
# Étape du mot (1.49) : jugée par WordShare (banc WordShareCheck), plus par 20 % du maximum.
grep -q 'WordShare\.judgeClip(clip, phrase)' "$POCKET/VoiceEnroller.java" || { echo "ERREUR : le mot n'est plus jugé par WordShare.judgeClip"; exit 1; }
grep -q 'checkWord(clip, sessionWord(), isPhrase())' "$POCKET/VoiceEnroller.java" || { echo "ERREUR : l'étape du mot n'appelle plus checkWord(clip, ...)"; exit 1; }
if grep -n 'SPEECH_BLOCK_RELATIVE\|speechBlocks(' "$POCKET/VoiceEnroller.java"; then echo "ERREUR : VoiceEnroller est revenu à la règle du mot « 20 % du maximum »"; exit 1; fi

echo "==> gardes de la fenêtre « parle » (1.48, lot B : micro court, grammaire seule, contrôle de voix)"
parle_guard() { echo "ERREUR : garde de « parle » : $1"; exit 1; }
grep -q 'ParleWindowPlan\.decide(' "$POCKET/CopilotCoordinator.java" || parle_guard "CopilotCoordinator ne décide plus la fenêtre par ParleWindowPlan.decide"
if grep -n 'presenceLearned\|presenceReady' "$POCKET/CopilotCoordinator.java"; then parle_guard "presenceLearned / presenceReady ont disparu du coordinateur"; fi
grep -q 'CommandGate\.run(' "$POCKET/PresenceTap.java" || parle_guard "PresenceTap ne passe plus par le contrôle de voix"
grep -q 'CommandGate\.run(' "$POCKET/ParleMic.java" || parle_guard "ParleMic ne passe plus par le contrôle de voix"
if grep -nE 'CommandGate\.run\([^,]+, *[^,]+, *(true|unlocked)' "$POCKET/PresenceTap.java" "$POCKET/ParleMic.java"; then parle_guard "un « parle » ne prend jamais le passage écran du contrôle de voix"; fi
grep -q 'ParleMic\.commandGate()' "$POCKET/WakeService.java" || parle_guard "la fenêtre « parle » du fil de veille ne passe plus par le contrôle de voix"
grep -q 'new ParleMic(this, context)' "$POCKET/ClovisCore.java" || parle_guard "le cœur ne crée plus le micro court"
grep -q 'core\.parle()\.open(mode)' "$POCKET/CoreCopilotSide.java" || parle_guard "le micro court n'est plus ouvert par le cœur"
# Reprise 2 : mode du micro réel (service arrêté compris), micro de la page, économiseur, fil de veille encore vivant.
grep -q 'ParleWindowPlan\.micModeAllows(mode, unlocked)' "$POCKET/CopilotCoordinator.java" || parle_guard "la fenêtre ne lit plus le mode du micro"
grep -q 'if (micModeNow() == MicMode\.ON_DEMAND) {' "$POCKET/CopilotCoordinator.java" || parle_guard "« à la demande » doit se lire hors du seul bus du service"
grep -q 'ParleWindowPlan\.mustStop(' "$POCKET/ParleMic.java" || parle_guard "ParleMic ne passe plus par ParleWindowPlan.mustStop"
grep -q 'WakeBus\.activityMic, PowerWatch\.saver());' "$POCKET/ParleMic.java" || parle_guard "ParleMic doit céder au micro de la page et à l'économiseur"
grep -q 'if (!awaitStandbyGone()) {' "$POCKET/ParleMic.java" || parle_guard "ParleMic doit attendre la mort du fil de veille"
grep -q '|| PowerWatch\.saver();' "$POCKET/WakeService.java" || parle_guard "la fenêtre par la veille doit se fermer sous l'économiseur"
if grep -nE 'FileOutputStream|FileWriter|RequestLog|WakeStatsBook|TraceFile' "$POCKET/ParleMic.java" "$POCKET/ParleSession.java"; then parle_guard "l'audio de « parle » ne va jamais sur disque ni dans une trace"; fi

echo "==> WakePhraseCheck (java)"
echo "==> garde des textes de l'interface (clés, variables, repli français = values-fr)"
"$ROOT/../.venv/Scripts/python.exe" -I "$(win "$ROOT/check/check_strings.py")" "$(win "$ROOT")"
# Textes de l'interface (2/12/2026) : les classes pures lisent AppLocale.t(R.string.x) ; les bancs n'ont pas d'Android,
# ce script écrit un R de substitution et la table des textes français (values-fr) pour eux.
BENCH_R="$BUILD/bench-r"
rm -rf "$BENCH_R"; mkdir -p "$BENCH_R"
"$ROOT/../.venv/Scripts/python.exe" -I "$(win "$ROOT/check/gen_bench_strings.py")" "$(win "$ROOT/res/values-fr/strings.xml")" "$(win "$BENCH_R")"

mkdir -p "$BUILD/check"
"$JBIN/javac" -encoding UTF-8 -d "$(win "$BUILD/check")"   "$(win "$ROOT/src/app/clovis/pocket/WakePhrase.java")"   "$(win "$ROOT/check/app/clovis/pocket/WakePhraseCheck.java")"
"$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check")" app.clovis.pocket.WakePhraseCheck

echo "==> bancs du copilote et du mot d'éveil (java pur ; android.jar seulement pour compiler CopilotWatcher, jamais chargé)"
for c in NotifLevelsCheck NotifSeenCheck NotifyQueueCheck WaitPlanCheck PowerPolicyCheck CallListenPolicyCheck AutoActionsCheck CommandGateCheck ParleWindowPlanCheck ParleAudioCheck UnansweredPolicyCheck CopilotTraceCheck PresenceGateCheck CopilotWatcherCheck CopilotQuietCheck PresenceDecisionCheck PresenceWindowCheck PresenceTapCheck PresenceFallbackCheck WakeDecisionCheck VoiceprintChoiceCheck WakeNameCheck MessageRulesCheck RunDeadlineCheck AppSettingsCheck SpokenLedgerCheck ReplyRulesCheck OutboxLedgerCheck LockSyncCheck LockPulseCheck CaptureNameCheck LevelMeterCheck UiCallCheck FollowUpHoldCheck FollowUpTimingCheck PhraseEndCheck VoiceTraceCheck EventFollowCheck LangGuardCheck RequestTraceCheck AttemptBookCheck TraceFileCheck TraceViewCheck WidgetDecisionCheck CommandParleCheck WorkDecisionCheck MediaRulesCheck MediaIntentsCheck ClockPlansCheck ListenTuningCheck ListenPhraseCheck SliceQueueCheck SliceCutterCheck ListenStateCheck CallRouteCheck ListenRulesCheck ListenActionCheck ListenWireCheck ListenProbeStatsCheck ListenPiecesCheck ListenOfferGateCheck CallPromptCheck RingPlacementCheck VoiceStreamCheck VoiceRouteCheck MicModeCheck MicPlanCheck BargeInCheck WakeGateCheck WakeStatsCheck WakeStatsLineCheck WakeScoreTallyCheck HeyDriftCheck WakeRejectCheck HeyCueCheck WakeRetryCheck WakeWindowCheck WakeVerdictLogCheck LevelLiftCheck SpeechShareCheck WordShareCheck AmbientNoiseCheckCheck LearnTraceCheck WakeChainCheck SpeakerDecisionCheck CardNoticeCheck VoiceCheckCheck SpeakerAudioCheck SpeakerPrintCheck SpeakerPrintMergeCheck SpeakerSessionCheck SpeakerGateCheck DeadMicGuardCheck WakeClipCheck WakeTailCheck EchoGateCheck WakeRecallCheck MicArbiterCheck SttLeasePlanCheck CoreRouteCheck OAuthReturnCheck TopoWireCheck TopoGateCheck TopoPlayStateCheck TopoEnvelopeCheck RoutineSignalsCheck LaunchProofCheck PythonFilesCheck CaFileCheck ServerLauncherCheck PendingFilesCheck PairingSlotsCheck PyLineCheck HostCheckCheck PageReloadCheck ChooserCheck TopoVoicesCheck MelSpectrumCheck BugReportCheck LicenseCatalogCheck CastRecordsCheck AuraSpecCheck BluetoothAssistPlanCheck; do
  "$JBIN/javac" -encoding UTF-8 -sourcepath "$(win "$BENCH_R");$(win "$ROOT/src");$(win "$ROOT/check")" -classpath "$(win "$ANDROID_JAR")" -d "$(win "$BUILD/check")" "$(win "$ROOT/check/app/clovis/pocket/$c.java")"
  "$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check")" "app.clovis.pocket.$c" | tail -1
done

echo "==> bancs de la boucle d'écoute muette (java pur, doubles de ListenFakes ; compilés SANS android.jar)"
mkdir -p "$BUILD/check-listen"
for c in ListenLoopCheck ListenLoopFaultCheck ListenWorkerCheck ListenTraceCheck; do
  "$JBIN/javac" -encoding UTF-8 -sourcepath "$(win "$BENCH_R");$(win "$ROOT/src")" -d "$(win "$BUILD/check-listen")" "$(win "$ROOT/check/app/clovis/pocket/$c.java")" "$(win "$ROOT/check/app/clovis/pocket/ListenFakes.java")"
  "$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check-listen")" "app.clovis.pocket.$c" | tail -1
done

echo "==> bancs du pont local (lot 3, L2 à L5 ; java pur, compilés SANS android.jar : aucune dépendance Android)"
mkdir -p "$BUILD/check-bridge"
for c in BridgeJsonCheck BridgeAuthCheck BridgeHttpCheck BridgeRouterCheck BridgeFormatCheck PhoneAccessStateCheck SmsRulesCheck ScreenDumpCheck ScreenRulesCheck BridgeScreenCheck BridgeContractCheck BridgeServeCheck SilenceOrderCheck HandoffWireCheck HandoffPlanCheck HandoffStoreCheck HandoffSessionCheck HandoffImportCheck; do
  "$JBIN/javac" -encoding UTF-8 -sourcepath "$(win "$BENCH_R");$(win "$ROOT/src");$(win "$ROOT/check")" -d "$(win "$BUILD/check-bridge")" "$(win "$ROOT/check/app/clovis/pocket/$c.java")"
done
for c in BridgeJsonCheck BridgeAuthCheck BridgeHttpCheck BridgeRouterCheck BridgeFormatCheck PhoneAccessStateCheck SmsRulesCheck ScreenDumpCheck ScreenRulesCheck BridgeScreenCheck HandoffStoreCheck HandoffSessionCheck HandoffImportCheck; do
  "$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check-bridge")" "app.clovis.pocket.$c" | tail -1
done
# Contrat figé (lu, jamais écrit). BridgeServeCheck est lancé par tests/test_bridge_java.py (dialogue Python <-> Java).
"$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check-bridge")" app.clovis.pocket.BridgeContractCheck "$(win "$ROOT/../tests/fixtures")" | tail -1
# 1.66 (B1) : l'ordre de silence, constantes et 40 cas égaux au contrat tests/fixtures/silence_contract.json.
"$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check-bridge")" app.clovis.pocket.SilenceOrderCheck "$(win "$ROOT/../tests/fixtures")" | tail -1
for c in HandoffWireCheck HandoffPlanCheck; do
  "$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check-bridge")" "app.clovis.pocket.$c" "$(win "$ROOT/../tests/fixtures")" | tail -1
done

echo "==> ONNX Runtime (AAR)"
[ -f "$ORT_AAR" ] || { echo "AAR manquant : $ORT_AAR" >&2; exit 1; }
mkdir -p "$BUILD/aar"
( cd "$BUILD/aar" && "$JBIN/jar" xf "$(win "$ORT_AAR")" classes.jar jni/arm64-v8a )
ORT_JAR="$BUILD/aar/classes.jar"
ls "$BUILD/aar/jni/arm64-v8a/"*.so >/dev/null

echo "==> Vosk + JNA (AAR)"
for aar in "$VOSK_AAR" "$JNA_AAR"; do
  [ -f "$aar" ] || { echo "AAR manquant : $aar" >&2; exit 1; }
done
mkdir -p "$BUILD/vosk" "$BUILD/jna"
( cd "$BUILD/vosk" && "$JBIN/jar" xf "$(win "$VOSK_AAR")" classes.jar jni/arm64-v8a )
( cd "$BUILD/jna" && "$JBIN/jar" xf "$(win "$JNA_AAR")" classes.jar jni/arm64-v8a )
VOSK_JAR="$BUILD/vosk/classes.jar"
JNA_JAR="$BUILD/jna/classes.jar"
ls "$BUILD/vosk/jni/arm64-v8a/libvosk.so" "$BUILD/jna/jni/arm64-v8a/libjnidispatch.so" >/dev/null

echo "==> banc de la capture de commande (1.33 ; CommandCapture référence Vosk et ONNX Runtime : jars à la compilation, android.jar jamais chargé)"
"$JBIN/javac" -encoding UTF-8 -sourcepath "$(win "$BENCH_R");$(win "$ROOT/src")" -classpath "$(win "$ANDROID_JAR");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR")" -d "$(win "$BUILD/check")" "$(win "$ROOT/check/app/clovis/pocket/CommandCaptureCheck.java")"
"$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR")" app.clovis.pocket.CommandCaptureCheck | tail -1

echo "==> banc d'équivalence du spectre (MelEquivalenceCheck : ancien modèle de référence contre MelSpectrum, puis vrai HotwordDetector ; jar ONNX Runtime bureau, hors APK)"
DESKTOP_ORT="$ROOT/../tools/onnxruntime-desktop/onnxruntime-1.31.1.jar"
MEL_REFERENCE="$ROOT/../tools/spectre-reference"  # référence de banc PC (licence inconnue) : jamais dans l'APK ni dans le dépôt public
# JDK propre à ce banc (ORT_JDK_BIN, sinon Temurin 17 ou 21, sinon JBIN) ; un plantage natif de la JVM est ignoré (ort-bench.sh)
source "$ROOT/ort-bench.sh"
if [ -f "$DESKTOP_ORT" ] && [ -d "$ROOT/assets/wake" ] && [ -f "$MEL_REFERENCE/melspectrogram.onnx" ]; then
  mkdir -p "$BUILD/check-mel"; ORT_JBIN="$(ort_jdk_bin "$JBIN")"; echo "(JDK du banc : $ORT_JBIN)"
  "$ORT_JBIN/javac" -encoding UTF-8 -sourcepath "$(win "$BENCH_R");$(win "$ROOT/src");$(win "$ROOT/check")" -classpath "$(win "$DESKTOP_ORT")" -d "$(win "$BUILD/check-mel")" "$(win "$ROOT/check/app/clovis/pocket/MelEquivalenceCheck.java")"
  run_ort_bench "$ORT_JBIN" "$(win "$BUILD/check-mel");$(win "$DESKTOP_ORT")" "$BUILD" "$(win "$MEL_REFERENCE")" "$(win "$ROOT/assets/wake")"
else
  echo "(ignoré : jar ONNX Runtime bureau, assets/wake ou tools/spectre-reference/melspectrogram.onnx absent ; la référence n'est pas dans le dépôt public)"
fi

echo "==> banc de la grammaire oui / non et des mots SILENCE (1.66, B2 ; cas texte seulement, sans modèle Vosk)"
"$JBIN/javac" -encoding UTF-8 -sourcepath "$(win "$BENCH_R");$(win "$ROOT/src");$(win "$ROOT/check")" -classpath "$(win "$ANDROID_JAR");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR")" -d "$(win "$BUILD/check")" "$(win "$ROOT/check/app/clovis/pocket/VerdictCheck.java")"; "$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR")" app.clovis.pocket.VerdictCheck | tail -1
"$JBIN/javac" -encoding UTF-8 -sourcepath "$(win "$BENCH_R");$(win "$ROOT/src");$(win "$ROOT/check")" -classpath "$(win "$ANDROID_JAR");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR");$(win "$SHERPA_JAR")" -d "$(win "$BUILD/check")" "$(win "$ROOT/check/app/clovis/pocket/VerdictVoiceCheck.java")"; "$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR");$(win "$SHERPA_JAR")" app.clovis.pocket.VerdictVoiceCheck | tail -1

echo "==> banc de l'étage 2 de « parle » (1.33 bis ; cas texte et chaîne PresenceTap.judge, sans modèle ; le mode avec modèle et WAV reste hors build)"
"$JBIN/javac" -encoding UTF-8 -sourcepath "$(win "$BENCH_R");$(win "$ROOT/src");$(win "$ROOT/check")" -classpath "$(win "$ANDROID_JAR");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR")" -d "$(win "$BUILD/check")" "$(win "$ROOT/check/app/clovis/pocket/PresenceVerifyCheck.java")"
"$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR")" app.clovis.pocket.PresenceVerifyCheck | tail -1

echo "==> banc de l'aiguillage original / copie de l'étage 2 (1.57, D9 D10 D11 ; sans modèle Vosk)"
"$JBIN/javac" -encoding UTF-8 -sourcepath "$(win "$BENCH_R");$(win "$ROOT/src");$(win "$ROOT/check")" -classpath "$(win "$ANDROID_JAR");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR")" -d "$(win "$BUILD/check")" "$(win "$ROOT/check/app/clovis/pocket/WakeRouteCheck.java")"
"$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR")" app.clovis.pocket.WakeRouteCheck | tail -3

echo "==> banc de la fenêtre « parle » en grammaire seule (1.48, lot B ; ParleSession référence PresenceTap et Vosk : jars à la compilation)"
"$JBIN/javac" -encoding UTF-8 -sourcepath "$(win "$BENCH_R");$(win "$ROOT/src");$(win "$ROOT/check")" -classpath "$(win "$ANDROID_JAR");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR")" -d "$(win "$BUILD/check")" "$(win "$ROOT/check/app/clovis/pocket/ParleSessionCheck.java")"
"$JBIN/java" -Dfile.encoding=UTF-8 -cp "$(win "$BUILD/check");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR")" app.clovis.pocket.ParleSessionCheck | tail -1

echo "==> sherpa-onnx (API Java + bibliothèque native liée statiquement à ONNX Runtime)"
for f in "$SHERPA_JAR" "$SHERPA_AAR"; do
  [ -f "$f" ] || { echo "fichier manquant : $f" >&2; exit 1; }
done
mkdir -p "$BUILD/sherpa"
( cd "$BUILD/sherpa" && "$JBIN/jar" xf "$(win "$SHERPA_AAR")" jni/arm64-v8a )
ls "$BUILD/sherpa/jni/arm64-v8a/libsherpa-onnx-jni.so" >/dev/null
# Garde-fou (1.80) : le modèle du locuteur doit porter la normalisation par la moyenne, et l'ancien ne doit pas revenir
if [ "$(sha256sum "$ROOT/assets/speaker/campplus-cmn.onnx" | cut -c1-64)" != "00eddc01af58afef93d870df1138e41711619b4b7c1c505b48106ee003daa833" ] || [ "$(ls "$ROOT/assets/speaker" | grep -c onnx)" != 1 ]; then
  echo "ERREUR : assets/speaker doit contenir campplus-cmn.onnx (feature_normalize_type = global-mean) et lui seul" >&2; exit 1
fi
# Garde-fou : le paquet « static-link » ne doit apporter aucune libonnxruntime.so (elle écraserait celle du mot d'éveil)
if ls "$BUILD/sherpa/jni/arm64-v8a/"libonnxruntime*.so >/dev/null 2>&1; then
  echo "ERREUR : le paquet sherpa-onnx apporte une libonnxruntime.so (conflit avec ONNX Runtime 1.31.1)" >&2; exit 1
fi

echo "==> javac"
if [ -n "$OAUTH_JAVA_DIR" ]; then
  { find "$ROOT/src" "$BUILD/gen" -name '*.java' ! -name 'OAuthReturn.java'; echo "$OAUTH_JAVA_DIR/OAuthReturn.java"; } \
    | while read -r f; do win "$f"; done > "$BUILD/sources.txt"
else
  find "$ROOT/src" "$BUILD/gen" -name '*.java' | while read -r f; do win "$f"; done > "$BUILD/sources.txt"
fi
"$JBIN/javac" -source 11 -target 11 -Xlint:-options -encoding UTF-8 \
  -classpath "$(win "$ANDROID_JAR");$(win "$ORT_JAR");$(win "$VOSK_JAR");$(win "$JNA_JAR");$(win "$SHERPA_JAR")" -d "$(win "$BUILD/classes")" "@$(win "$BUILD/sources.txt")"
if [ -n "$OAUTH_SCHEME" ]; then
  "$JBIN/javap" -constants -cp "$(win "$BUILD/classes")" app.clovis.pocket.OAuthReturn | grep -q "\"$OAUTH_SCHEME\"" \
    || { echo "ERREUR : OAuthReturn.SCHEME compilé ne correspond pas à $OAUTH_SCHEME" >&2; exit 1; }
fi

echo "==> d8"
find "$BUILD/classes" -name '*.class' | while read -r f; do win "$f"; done > "$BUILD/classes.txt"
"$BT/d8.bat" --lib "$(win "$ANDROID_JAR")" --min-api 30 --output "$(win "$BUILD/dex")" "@$(win "$BUILD/classes.txt")" "$(win "$ORT_JAR")" "$(win "$VOSK_JAR")" "$(win "$JNA_JAR")" "$(win "$SHERPA_JAR")"

echo "==> ajout de classes.dex"
cp "$BUILD/base.apk" "$BUILD/unaligned.apk"
( cd "$BUILD/dex" && "$JBIN/jar" uMf "$(win "$BUILD/unaligned.apk")" classes.dex )

echo "==> bibliothèques natives (arm64-v8a seulement)"
mkdir -p "$BUILD/apkroot/lib/arm64-v8a"
cp "$BUILD/aar/jni/arm64-v8a/"*.so "$BUILD/vosk/jni/arm64-v8a/"*.so "$BUILD/jna/jni/arm64-v8a/"*.so "$BUILD/sherpa/jni/arm64-v8a/"*.so   "$BUILD/apkroot/lib/arm64-v8a/"
# Les assets sont ajoutés avec jar (aapt2 -A écrit des « \ » dans les chemins sous Windows)
[ ! -e "$ROOT/assets/wake/melspectrogram.onnx" ] || { echo "ERREUR : assets/wake/melspectrogram.onnx (licence inconnue) ne doit plus exister : tools/spectre-reference/" >&2; exit 1; }
cp -r "$ROOT/assets" "$BUILD/apkroot/assets"
# Licences tierces dans l'APK (Apache-2.0 §4a, MIT, CC BY) : textes du dépôt et avis, à la place de l'ancien LISEZMOI Python
rm -f "$BUILD/apkroot/assets/licences/python/LISEZMOI.txt"
mkdir -p "$BUILD/apkroot/assets/licences"
cp "$ROOT/../licenses/"*.txt "$ROOT/../THIRD-PARTY-NOTICES.md" "$BUILD/apkroot/assets/licences/"
cp "$ROOT/../LICENSE" "$BUILD/apkroot/assets/licences/LICENSE-Clovis.txt"
# Le zip du modèle Vosk est déjà compressé : stocké tel quel (-0), le reste est compressé normalement
mkdir -p "$BUILD/apkstored/assets"
mv "$BUILD/apkroot/assets/stt" "$BUILD/apkstored/assets/stt"

echo "==> Python 3.14 embarqué (1.69 : bibliothèque standard + serveur dans assets/py, libpython et dépendances dans lib/arm64-v8a)"
PYEMB="$ROOT/../tools/python-embarque"
PYPKG="$ROOT/libs/python-3.14.10-android"
PROJECT_PY="$ROOT/../.venv/Scripts/python.exe"
[ -x "$PROJECT_PY" ] || { echo "ERREUR : Python du projet introuvable ($PROJECT_PY) : il faut .venv pour découper le Python embarqué" >&2; exit 1; }
[ -f "$PYPKG/python-3.14.10-aarch64-linux-android.tar.gz" ] && [ -d "$PYPKG/extrait/prefix" ] || { echo "ERREUR : paquet Python Android absent ($PYPKG)" >&2; exit 1; }
PYOUT="$BUILD/python169"
CLOVIS_PY_SRC="$ROOT/../clovis"
if [ -n "${CLOVIS_GOOGLE_CLIENT_ID:-}" ]; then
  CLOVIS_PY_SRC="$BUILD/clovis_src"
  rm -rf "$CLOVIS_PY_SRC"
  cp -r "$ROOT/../clovis" "$CLOVIS_PY_SRC"
  sed -i -E "s|^CLIENT_ID = \"\"|CLIENT_ID = \"$CLOVIS_GOOGLE_CLIENT_ID\"|" "$CLOVIS_PY_SRC/google_client.py"
  sed -i -E "s|^VERIFIED_ONLY = False|VERIFIED_ONLY = True|" "$CLOVIS_PY_SRC/google_client.py"
fi
"$PROJECT_PY" -I "$(win "$PYEMB/decoupe_stdlib.py")" "$(win "$PYPKG/extrait/prefix")" "$(win "$CLOVIS_PY_SRC")" "$(win "$PYOUT")" "$(win "$PYPKG/python-3.14.10-aarch64-linux-android.tar.gz")"
# Alignement 16 Ko et architecture : chaque .so ajouté (bibliothèques natives, puis extensions de lib-dynload relues dans l'archive)
PYSO=()
for f in "$PYOUT/lib/arm64-v8a/"*.so; do PYSO+=("$(win "$f")"); done
"$PROJECT_PY" -I "$(win "$PYEMB/elf_align.py")" "${PYSO[@]}"
mkdir -p "$BUILD/pycheck"
( cd "$BUILD/pycheck" && "$JBIN/jar" xf "$(win "$PYOUT/py/runtime.zip")" lib/python3.14/lib-dynload )
PYEXT=()
while IFS= read -r f; do PYEXT+=("$(win "$f")"); done < <(find "$BUILD/pycheck/lib/python3.14/lib-dynload" -name '*.so')
[ "${#PYEXT[@]}" -gt 0 ] || { echo "ERREUR : aucune extension dans runtime.zip" >&2; exit 1; }
"$PROJECT_PY" -I "$(win "$PYEMB/elf_align.py")" "${PYEXT[@]}"
cp "$PYOUT/lib/arm64-v8a/"*.so "$BUILD/apkroot/lib/arm64-v8a/"
# Garde-fou : chaque bibliothèque native livrée doit figurer dans THIRD-PARTY-NOTICES.md (aucune bibliothèque exclue ne revient)
for so in "$BUILD/apkroot/lib/arm64-v8a/"*.so; do
  case "$(basename "$so")" in
    libcrypto_python.so|libssl_python.so|libpython3.14.so|libjnidispatch.so|libonnxruntime.so|libonnxruntime4j_jni.so|libsherpa-onnx-jni.so|libvosk.so) ;;
    *) echo "ERREUR : bibliothèque native non déclarée dans THIRD-PARTY-NOTICES.md : $(basename "$so")" >&2; exit 1 ;;
  esac
done
# runtime.zip est déjà compressé : stocké tel quel avec le manifeste et le tampon
mkdir -p "$BUILD/apkstored/assets/py"
cp "$PYOUT/py/runtime.zip" "$PYOUT/py/MANIFEST.sha256" "$PYOUT/py/STAMP" "$BUILD/apkstored/assets/py/"
( cd "$BUILD/apkroot" && "$JBIN/jar" uMf "$(win "$BUILD/unaligned.apk")" lib assets )
( cd "$BUILD/apkstored" && "$JBIN/jar" uM0f "$(win "$BUILD/unaligned.apk")" assets )

echo "==> zipalign"
"$BT/zipalign.exe" -f 4 "$(win "$BUILD/unaligned.apk")" "$(win "$BUILD/aligned.apk")"

echo "==> apksigner sign"
"$BT/apksigner.bat" sign --ks "$(win "$KS")" --ks-key-alias "$ALIAS" \
  --ks-pass "file:$(win "$PASS_FILE")" \
  --out "$(win "$BUILD/clovis.apk")" "$(win "$BUILD/aligned.apk")"

echo "==> vérification"
"$BT/apksigner.bat" verify --verbose "$(win "$BUILD/clovis.apk")"
"$BT/aapt2.exe" dump badging "$(win "$BUILD/clovis.apk")" | grep -E "^package:|uses-permission"
echo "==> garde de l'APK final (Python embarqué ; aucun melspectrogram : le spectre est calculé en Java)"
APK_LIST="$("$JBIN/jar" tf "$(win "$BUILD/clovis.apk")")"
# V10 : liste lue UNE fois dans une variable, puis grep -q sur here-string (printf | grep -q rend 141 sous pipefail)
for entry in assets/py/runtime.zip assets/py/MANIFEST.sha256 assets/py/STAMP lib/arm64-v8a/libpython3.14.so lib/arm64-v8a/libssl_python.so lib/arm64-v8a/libcrypto_python.so; do
  grep -qx -- "$entry" <<<"$APK_LIST" || { echo "ERREUR : $entry manque dans l'APK final (Python embarqué)" >&2; exit 1; }
done
! grep -q 'melspectrogram' <<<"$APK_LIST" || { echo "ERREUR : melspectrogram présent dans l'APK final (le spectre est calculé en Java, la référence reste hors APK)" >&2; exit 1; }
ls -l "$BUILD/clovis.apk"
echo "Taille finale de l'APK : $(stat -c %s "$BUILD/clovis.apk") octets"
