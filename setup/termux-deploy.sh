#!/data/data/com.termux/files/usr/bin/bash
# Copie Jarvis dans Termux, crée la commande `jarvis` et fait un essai de démarrage à blanc.
# Lancé depuis le PC après :  adb push jarvis /data/local/tmp/jarvis-src
export PREFIX=/data/data/com.termux/files/usr
export HOME=/data/data/com.termux/files/home
export PATH=$PREFIX/bin
export TMPDIR=$PREFIX/tmp
export LD_PRELOAD=$PREFIX/lib/libtermux-exec.so
export LANG=en_US.UTF-8
APP="$HOME/clovis"

# Garde-fou : tant que ce fichier est frais (< 10 min), `jarvis-server` ne relance rien (lancement automatique du copilote).
mkdir -p "$HOME/.jarvis"
touch "$HOME/.jarvis/no-autostart"
trap 'rm -f "$HOME/.jarvis/no-autostart"' EXIT

echo "== copy"
mkdir -p "$APP" || exit 1
rm -rf "$APP/jarvis"
cp -r /data/local/tmp/jarvis-src "$APP/jarvis" || exit 1
find "$APP/jarvis" -name __pycache__ -type d -prune -exec rm -rf {} +
ls "$APP/jarvis" "$APP/jarvis/ui"

echo "== launcher"
cat > "$PREFIX/bin/jarvis" <<'EOF'
#!/data/data/com.termux/files/usr/bin/bash
# Lance Jarvis et ouvre son interface. Ctrl+C pour l'arrêter.
cd "$HOME/clovis" || exit 1
# 1.48 : plus de verrou de veille posé ici (réglage serveur `server_wakelock`, éteint par défaut).
python -m jarvis --open
EOF
chmod 755 "$PREFIX/bin/jarvis"

cat > "$PREFIX/bin/jarvis-server" <<'EOF'
#!/data/data/com.termux/files/usr/bin/bash
# Démarre le serveur Jarvis en tâche de fond s'il ne tourne pas déjà.
# Appelé par l'app Android Jarvis (intent RUN_COMMAND), au lancement et au démarrage du téléphone.
cd "$HOME/clovis" || exit 1
# Déploiement en cours (fichier posé par termux-deploy.sh, moins de 10 minutes) : ne rien lancer.
if [ -n "$(find "$HOME/.jarvis/no-autostart" -mmin -10 2>/dev/null)" ]; then exit 0; fi
if curl -s -o /dev/null -m 2 http://127.0.0.1:8765/; then exit 0; fi
LOG="$HOME/.jarvis/server.log"
mkdir -p "$HOME/.jarvis"
if [ -f "$LOG" ] && [ "$(wc -c <"$LOG")" -gt 1000000 ]; then : >"$LOG"; fi
exec python -m jarvis >>"$LOG" 2>&1
EOF
chmod 755 "$PREFIX/bin/jarvis-server"

# Lot 3 : commande d'enregistrement du secret du pont (appelée par l'app via RUN_COMMAND).
# À pousser avant :  adb push setup/jarvis-bridge-register /data/local/tmp/jarvis-bridge-register
if [ -f /data/local/tmp/jarvis-bridge-register ]; then
  tr -d '\r' </data/local/tmp/jarvis-bridge-register >"$PREFIX/bin/jarvis-bridge-register"
  chmod 700 "$PREFIX/bin/jarvis-bridge-register"
  echo "jarvis-bridge-register installé"
fi

echo "== termux.properties"
mkdir -p "$HOME/.termux"
PROPS="$HOME/.termux/termux.properties"
touch "$PROPS"
if ! grep -qE '^\s*allow-external-apps\s*=\s*true' "$PROPS"; then
  echo "allow-external-apps = true" >>"$PROPS"
fi
grep -E '^\s*allow-external-apps' "$PROPS"

echo "== smoke"
cd "$APP" || exit 1
python -c "import jarvis.server, jarvis.agent; print('import ok')" || exit 1
python -m jarvis >"$TMPDIR/jarvis-smoke.log" 2>&1 &
SERVER=$!
sleep 3
echo "page: $(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8765/)"
echo "api sans clé: $(curl -s -o /dev/null -w '%{http_code}' 'http://127.0.0.1:8765/api/events?since=0')"
kill "$SERVER" 2>/dev/null
wait "$SERVER" 2>/dev/null
tail -3 "$TMPDIR/jarvis-smoke.log"
rm -f "$TMPDIR/jarvis-smoke.log"
echo "config: $(ls -l "$HOME/.jarvis/config.json" 2>&1 | cut -c1-10)"
echo "== done"
