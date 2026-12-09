#!/usr/bin/env bash
# Instala o Louro Recorder num Android ligado pelo ADB (cabo USB ou depuracao sem fio) e liga o gravador.
# Antes: ./build.sh. Uso: ./instalar.sh [serial do aparelho, se houver mais de um]
set -euo pipefail
cd "$(dirname "$0")"
export MSYS_NO_PATHCONV=1   # Git Bash: nao trocar /data/... e /sdcard/... por caminhos do Windows
SERIAL=${1:-}
adb() { command adb ${SERIAL:+-s "$SERIAL"} "$@"; }
caminho_local() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else printf '%s\n' "$1"; fi; }
T=/data/local/tmp

for f in build/louro.jar build/LouroRecorder.apk; do
  [ -f "$f" ] || { echo "Falta $f: rode ./build.sh antes."; exit 1; }
done

# scrcpy-server: vem com o scrcpy (https://github.com/Genymobile/scrcpy). Testado com o 5.0.1.
SERVER=${SCRCPY_SERVER:-}
if [ -z "$SERVER" ] && command -v scrcpy >/dev/null 2>&1; then
  d=$(dirname "$(readlink -f "$(command -v scrcpy)")")
  for c in "$d/scrcpy-server" "$d/../share/scrcpy/scrcpy-server" /usr/local/share/scrcpy/scrcpy-server \
           /usr/share/scrcpy/scrcpy-server; do
    if [ -f "$c" ]; then SERVER=$c; break; fi
  done
fi
if [ -z "$SERVER" ] || [ ! -f "$SERVER" ]; then
  echo "Nao achei o scrcpy-server. Instale o scrcpy ou defina SCRCPY_SERVER=/caminho/do/scrcpy-server."
  exit 1
fi

echo "O Louro Recorder grava as ligacoes deste aparelho (WhatsApp e operadora), com as duas vozes."
echo "Instale so no seu proprio celular, ou no de alguem que saiba e concorde."
read -r -p "O dono do celular sabe e concorda? Digite sim para continuar: " ok
[ "$ok" = "sim" ] || { echo "Cancelado."; exit 1; }

adb get-state >/dev/null
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
[ "$SDK" -ge 33 ] 2>/dev/null || { echo "Precisa de Android 13 ou mais novo (este aparelho: API $SDK)."; exit 1; }
echo "Aparelho: $(adb shell getprop ro.product.model | tr -d '\r'), API $SDK"

# gravador ja ligado: nao interrompe uma gravacao; para e espera desligar antes de trocar os arquivos
if adb shell "[ -f $T/louro.sh ] && sh $T/louro.sh status" 2>/dev/null | grep -q LIGADO; then
  ultimo=$(adb shell "grep -E 'gravando| fim: ' /sdcard/Louro/louro.log 2>/dev/null | tail -n 1" | tr -d '\r')
  case "$ultimo" in
    *gravando*) echo "Tem uma ligacao sendo gravada agora. Rode de novo quando ela acabar."; exit 1;;
  esac
  echo "Desligando o gravador antigo..."
  adb shell sh $T/louro.sh parar >/dev/null
  for _ in $(seq 1 60); do
    adb shell sh $T/louro.sh status | grep -q LIGADO || break
    sleep 2
  done
fi

echo "Instalando o app..."
adb install -r build/LouroRecorder.apk
adb shell appops set com.louro.recorder MANAGE_EXTERNAL_STORAGE allow

echo "Enviando o gravador..."
tr -d '\r' < louro.sh > build/louro.sh
adb push build/louro.jar $T/louro.jar
adb push "$(caminho_local "$SERVER")" $T/louro-scrcpy.jar
adb push build/louro.sh $T/louro.sh
adb shell sh $T/louro.sh
sleep 3
adb shell sh $T/louro.sh status

cat <<FIM

Pronto. As gravacoes ficam em Armazenamento interno/Louro e aparecem no app Louro Recorder.
Opcional (veja o README):
  - nome do contato nas chamadas do WhatsApp: ligar o Louro Recorder em "Acesso a notificacoes"
  - transcricao: chave da OpenRouter em $T/louro_openrouter.key
Depois de reiniciar o celular, ligue o gravador de novo: adb shell sh $T/louro.sh
FIM
