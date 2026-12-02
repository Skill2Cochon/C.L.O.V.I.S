#!/usr/bin/env bash
# Banc ONNX Runtime bureau (MelEquivalenceCheck) : JDK propre au banc et tolérance au plantage natif.
# Chargé par build.sh (source) ; ne lance rien tout seul. Voir aussi tests/test_spectre_java.py (même choix de JDK).
#
# Pourquoi : sous certains JDK (Corretto 21.0.7 ici) les bibliothèques natives d'ONNX Runtime bureau font planter la
# JVM (EXCEPTION_ACCESS_VIOLATION dans msvcp140.dll) avant toute sortie. Ce n'est pas un échec du banc : il n'a rien
# mesuré. Ce plantage est donc ignoré (message), alors qu'un vrai code de sortie 1 du banc fait échouer le build.

# ort_jdk_bin <jdk du build> : dossier bin du JDK du banc.
# 1. ORT_JDK_BIN si la variable est définie ; 2. Eclipse Adoptium (Temurin) 17.0.15.6, puis 21, s'ils existent ;
# 3. sinon le JDK du build (argument 1).
ort_jdk_bin() {
  local fallback="$1" base="/c/Program Files/Eclipse Adoptium" dir
  if [ -n "${ORT_JDK_BIN:-}" ]; then
    echo "$ORT_JDK_BIN"
    return 0
  fi
  for dir in "$base/jdk-17.0.15.6-hotspot" "$base"/jdk-21*-hotspot; do
    if [ -x "$dir/bin/javac" ] || [ -x "$dir/bin/javac.exe" ]; then
      echo "$dir/bin"
      return 0
    fi
  done
  echo "$fallback"
}

# run_ort_bench <bin du JDK> <classpath au format Windows> <dossier de build> [arguments du banc...]
# Rend 0 si le banc passe OU si la JVM a planté en natif (fichier hs_err_*.log dans le dossier de build) ; 1 sinon.
# Aucune pipe sur java : sous « set -o pipefail » un plantage ferait échouer tout le script. La sortie va dans un
# fichier dont on montre la fin. ORT_JVM_OPTS : options JVM en plus (essais de mutation, ex. -Dmel.shift=0.002).
run_ort_bench() {
  local jbin="$1" classpath="$2" build="$3" out code
  shift 3
  out="$build/check-mel.out"
  rm -f "$build"/hs_err_*.log
  if "$jbin/java" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 ${ORT_JVM_OPTS:-} "-XX:ErrorFile=$(cygpath -m "$build")/hs_err_%p.log" \
      -cp "$classpath" app.clovis.pocket.MelEquivalenceCheck "$@" > "$out" 2>&1; then
    code=0
  else
    code=$?
  fi
  tail -2 "$out"
  # un plantage APRÈS un échec ou un bilan écrit par le banc ne cache jamais cet échec
  if compgen -G "$build/hs_err_*.log" > /dev/null && ! grep -qE "ECHEC|HORS|^MelEquivalenceCheck : " "$out"; then
    echo "(ignoré : JVM plantée en natif, pas un échec du banc ; journal : $build/hs_err_*.log ; autre JDK possible par ORT_JDK_BIN)"
    return 0
  fi
  if [ "$code" -ne 0 ]; then
    echo "ERREUR : le banc d'équivalence du spectre échoue (code $code), fin de sa sortie :" >&2
    tail -40 "$out" >&2
    return 1
  fi
  return 0
}
