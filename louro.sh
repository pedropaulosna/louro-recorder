#!/system/bin/sh
# Louro Recorder: liga/desliga o gravador que roda como shell. Uso: louro.sh [status|parar]
D=/sdcard/Louro
T=/data/local/tmp
CP=$T/louro.jar:$T/louro-scrcpy.jar
mkdir -p "$D"
ativo() { pgrep -f "app_process / louro.Main" >/dev/null; }
case "$1" in
  parar) touch "$D/parar"; rm -f "$T/louro.laco"; echo "parada pedida"; exit 0;;
  status) if ativo; then echo "Louro: LIGADO"; else echo "Louro: desligado"; fi
    tail -n 8 "$D/louro.log" 2>/dev/null; exit 0;;
esac
if ativo; then echo "Louro ja estava ligado"; exit 0; fi
rm -rf "$D/parar"
ID="$$-$(date +%s)"
echo "$ID" > "$T/louro.laco"
# o laco so continua enquanto for o laco atual (evita dois gravadores depois de uma troca)
setsid sh -c "while [ ! -e '$D/parar' ] && [ \"\$(cat '$T/louro.laco' 2>/dev/null)\" = '$ID' ]; do CLASSPATH=$CP app_process / louro.Main '$D' 0 >> '$D/louro.log' 2>&1; sleep 5; done" </dev/null >/dev/null 2>&1 &
echo "Louro ligado"
