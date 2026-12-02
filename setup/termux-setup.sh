#!/data/data/com.termux/files/usr/bin/bash
# Prépare Termux pour Jarvis : met à jour les paquets, installe Python et les commandes Termux:API.
# Lancé depuis le PC :  adb shell run-as com.termux /data/data/com.termux/files/usr/bin/bash /data/local/tmp/termux-setup.sh
export PREFIX=/data/data/com.termux/files/usr
export HOME=/data/data/com.termux/files/home
export PATH=$PREFIX/bin
export TMPDIR=$PREFIX/tmp
export LD_PRELOAD=$PREFIX/lib/libtermux-exec.so
export LANG=en_US.UTF-8
export DEBIAN_FRONTEND=noninteractive
cd "$HOME" || exit 1

echo "== update"
apt-get update 2>&1 | tail -4
echo "== upgrade"
apt-get -y -o Dpkg::Options::=--force-confnew full-upgrade 2>&1 | tail -6
echo "== install"
apt-get -y -o Dpkg::Options::=--force-confnew install python termux-api 2>&1 | tail -6
echo "== check"
python --version 2>&1
command -v termux-notification-list termux-telephony-call termux-wallpaper termux-open-url 2>&1
echo "== done"
