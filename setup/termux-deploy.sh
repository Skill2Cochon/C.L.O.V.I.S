#!/data/data/com.termux/files/usr/bin/bash
# Copie Clovis dans Termux, crée la commande `clovis` et fait un essai de démarrage à blanc.
# Lancé depuis le PC après :  adb push clovis /data/local/tmp/clovis-src
export PREFIX=/data/data/com.termux/files/usr
export HOME=/data/data/com.termux/files/home
export PATH=$PREFIX/bin
export TMPDIR=$PREFIX/tmp
export LD_PRELOAD=$PREFIX/lib/libtermux-exec.so
export LANG=en_US.UTF-8
APP="$HOME/clovis"

# Garde-fou : tant que ce fichier est frais (< 10 min), `clovis-server` ne relance rien (lancement automatique du copilote).
mkdir -p "$HOME/.clovis"
touch "$HOME/.clovis/no-autostart"
trap 'rm -f "$HOME/.clovis/no-autostart"' EXIT

echo "== copy"
mkdir -p "$APP" || exit 1
rm -rf "$APP/clovis"
cp -r /data/local/tmp/clovis-src "$APP/clovis" || exit 1
find "$APP/clovis" -name __pycache__ -type d -prune -exec rm -rf {} +
ls "$APP/clovis" "$APP/clovis/ui"

echo "== launcher"
cat > "$PREFIX/bin/clovis" <<'EOF'
#!/data/data/com.termux/files/usr/bin/bash
# Lance Clovis et ouvre son interface. Ctrl+C pour l'arrêter.
cd "$HOME/clovis" || exit 1
# 1.48 : plus de verrou de veille posé ici (réglage serveur `server_wakelock`, éteint par défaut).
python -m clovis --open
EOF
chmod 755 "$PREFIX/bin/clovis"

cat > "$PREFIX/bin/clovis-server" <<'EOF'
#!/data/data/com.termux/files/usr/bin/bash
# Démarre le serveur Clovis en tâche de fond s'il ne tourne pas déjà.
# Appelé par l'app Android Clovis (intent RUN_COMMAND), au lancement et au démarrage du téléphone.
cd "$HOME/clovis" || exit 1
# Déploiement en cours (fichier posé par termux-deploy.sh, moins de 10 minutes) : ne rien lancer.
if [ -n "$(find "$HOME/.clovis/no-autostart" -mmin -10 2>/dev/null)" ]; then exit 0; fi
if curl -s -o /dev/null -m 2 http://127.0.0.1:8765/; then exit 0; fi
LOG="$HOME/.clovis/server.log"
mkdir -p "$HOME/.clovis"
if [ -f "$LOG" ] && [ "$(wc -c <"$LOG")" -gt 1000000 ]; then : >"$LOG"; fi
exec python -m clovis >>"$LOG" 2>&1
EOF
chmod 755 "$PREFIX/bin/clovis-server"

# Lot 3 : commande d'enregistrement du secret du pont (appelée par l'app via RUN_COMMAND).
# À pousser avant :  adb push setup/clovis-bridge-register /data/local/tmp/clovis-bridge-register
if [ -f /data/local/tmp/clovis-bridge-register ]; then
  tr -d '\r' </data/local/tmp/clovis-bridge-register >"$PREFIX/bin/clovis-bridge-register"
  chmod 700 "$PREFIX/bin/clovis-bridge-register"
  echo "clovis-bridge-register installé"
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
python -c "import clovis.server, clovis.agent; print('import ok')" || exit 1
python -m clovis >"$TMPDIR/clovis-smoke.log" 2>&1 &
SERVER=$!
sleep 3
echo "page: $(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8765/)"
echo "api sans clé: $(curl -s -o /dev/null -w '%{http_code}' 'http://127.0.0.1:8765/api/events?since=0')"
kill "$SERVER" 2>/dev/null
wait "$SERVER" 2>/dev/null
tail -3 "$TMPDIR/clovis-smoke.log"
rm -f "$TMPDIR/clovis-smoke.log"
echo "config: $(ls -l "$HOME/.clovis/config.json" 2>&1 | cut -c1-10)"
echo "== done"
