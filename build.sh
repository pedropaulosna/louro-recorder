#!/usr/bin/env bash
# Compila o Louro Recorder sem o Android SDK.
# Precisa de: JDK 17 ou mais novo, Python 3 e curl (para baixar o r8 do Google na primeira vez).
# Gera: build/louro.jar (o gravador, roda no celular como shell) e build/LouroRecorder.apk (o app).
# Uso: ./build.sh
set -euo pipefail
cd "$(dirname "$0")"

R8_VERSAO=8.13.25
R8=tools/r8-$R8_VERSAO.jar
R8_URL=https://dl.google.com/android/maven2/com/android/tools/r8/$R8_VERSAO/r8-$R8_VERSAO.jar

# JDK: JAVA_HOME ou o javac do PATH
if [ -z "${JAVA_HOME:-}" ]; then
  JAVAC=$(command -v javac || true)
  [ -n "$JAVAC" ] || { echo "Instale o JDK 17 ou mais novo, ou defina JAVA_HOME."; exit 1; }
  JAVA_HOME=$(cd "$(dirname "$(readlink -f "$JAVAC")")/.." && pwd)
fi
command -v cygpath >/dev/null 2>&1 && JAVA_HOME=$(cygpath -u "$JAVA_HOME")
J="$JAVA_HOME/bin"

# Python 3 (no Windows, "python3" pode ser so o atalho da Microsoft Store)
PY=
for p in python3 python; do
  if "$p" -c "import sys; assert sys.version_info >= (3, 6)" >/dev/null 2>&1; then PY=$p; break; fi
done
[ -n "$PY" ] || { echo "Instale o Python 3."; exit 1; }

sha1() { if command -v sha1sum >/dev/null 2>&1; then sha1sum "$1"; else shasum -a 1 "$1"; fi | cut -c1-40; }

# r8 (contem o D8, que transforma .class em .dex)
mkdir -p tools
if [ ! -f "$R8" ]; then
  echo "Baixando o r8 $R8_VERSAO do repositorio Maven do Google..."
  curl -fL -o "$R8.tmp" "$R8_URL"
  mv "$R8.tmp" "$R8"
fi
if [ "$(sha1 "$R8")" != "$(cut -c1-40 "$R8.sha1")" ]; then
  echo "O $R8 nao confere com $R8.sha1. Apague o arquivo e rode de novo."; exit 1
fi

JAVAC_OPC=(--release 8 -nowarn -Xlint:-options -encoding UTF-8)
d8() {  # d8 <min-api> <saida> <pasta de classes>
  mkdir -p "$2"
  "$J/java" -cp "$R8" com.android.tools.r8.D8 --release --min-api "$1" --lib "$JAVA_HOME" \
    --lib build/stubs.jar --output "$2" $(find "$3" -name "*.class")
}

rm -rf build/stubs build/main build/app build/tools
mkdir -p build/stubs build/main/classes build/app/classes build/tools

echo "1/4 stubs do Android (so para compilar; o celular usa as classes dele)"
"$J/javac" "${JAVAC_OPC[@]}" -d build/stubs $(find stubs -name "*.java")
"$J/jar" cfM build/stubs.jar -C build/stubs .

echo "2/4 gravador (build/louro.jar)"
"$J/javac" "${JAVAC_OPC[@]}" -cp build/stubs -d build/main/classes src/louro/*.java
d8 33 build/main/dex build/main/classes
"$J/jar" cfM build/louro.jar -C build/main/dex classes.dex

echo "3/4 app (APK sem assinatura)"
"$J/javac" "${JAVAC_OPC[@]}" -cp build/stubs -d build/app/classes app/src/com/louro/recorder/*.java
d8 29 build/app/dex build/app/classes
"$PY" tools/mkapk.py build/app app/icone > build/app/mkapk.log

echo "4/4 assinatura (keys/louro.jks)"
if [ ! -f keys/louro.jks ]; then
  echo "Criando a chave de assinatura em keys/ (guarde-a: o Android so aceita atualizar o app com a mesma chave)."
  mkdir -p keys
  [ -f keys/senha.txt ] || "$PY" -c "import secrets; print(secrets.token_urlsafe(24))" > keys/senha.txt
  "$J/keytool" -genkeypair -keystore keys/louro.jks -storetype PKCS12 -storepass:file keys/senha.txt \
    -alias louro -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Louro Recorder" >/dev/null
fi
"$J/javac" -nowarn -d build/tools tools/ApkSignV2.java
"$J/java" -cp build/tools ApkSignV2 build/app/louro-unsigned.apk build/LouroRecorder.apk \
  keys/louro.jks keys/senha.txt louro

echo
echo "Pronto:"
ls -l build/louro.jar build/LouroRecorder.apk | awk '{print "  " $NF " (" $5 " bytes)"}'
