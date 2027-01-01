#!/system/bin/sh
MODDIR=${0%/*}
DATA=/data/adb/sf-mic-relay
CONFIG=/data/adb/sfhook/config.json
mkdir -p "$DATA"

if [ -f "$DATA/daemon.pid" ]; then
  kill "$(cat "$DATA/daemon.pid")" 2>/dev/null
fi
for p in $(ps -A -o PID,ARGS 2>/dev/null | grep -E 'com.xhr.micrelay.RelayMain|RelayBootstrap' | grep -v grep | awk '{print $1}'); do
  kill "$p" 2>/dev/null
done
if [ -f "$DATA/appops.pid" ]; then
  kill "$(cat "$DATA/appops.pid")" 2>/dev/null
fi
setsid sh -c 'while true; do
  appops set com.sgs.next RECORD_AUDIO allow >/dev/null 2>&1
  appops set com.sgs.next PHONE_CALL_MICROPHONE allow >/dev/null 2>&1
  sleep 5
done' >/dev/null 2>&1 < /dev/null &
echo $! > "$DATA/appops.pid"
sleep 1

MODE=$(sed -n 's/.*"mode"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$CONFIG" 2>/dev/null | head -n 1)
SOURCES=$(sed -n 's/.*"inject_sources"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$CONFIG" 2>/dev/null | head -n 1)
SDK=$(getprop ro.build.version.sdk 2>/dev/null)
if [ -n "$SDK" ] && [ "$SDK" -le 33 ] 2>/dev/null; then DEF_MODE=hook; else DEF_MODE=relay; fi
[ -n "$MODE" ] || MODE=$DEF_MODE
[ -n "$SOURCES" ] || SOURCES=4
case "$MODE" in hook|relay) ;; *) MODE=$DEF_MODE ;; esac
echo "$SOURCES" | grep -qE '^[0-9]+(,[0-9]+)*$' || SOURCES=4

setprop persist.sfmicrelay.mode "$MODE"
cat > "$DATA/config.properties" <<EOC
mode=$MODE
inject_sources=$SOURCES
exclude_uids=0
call_source=4
capture_rate=16000
mix_rate=48000
debug_wav=0
EOC

i=0
while [ -z "$(getprop persist.sfhook.licensed)" ] && [ "$i" -lt 10 ]; do
  sleep 1
  i=$((i + 1))
done
if [ "$MODE" = "relay" ] && [ "$(getprop persist.sfhook.licensed)" = "1" ] && [ "$(getprop persist.sfhook.enabled)" = "1" ]; then
  setsid sh -c '
MODDIR="$1"; DATA="$2"
while true; do
  ANDROID_DATA=/data ANDROID_ROOT=/system CLASSPATH="$MODDIR/RelayBootstrap.dex" \
    app_process -Djava.class.path="$MODDIR/RelayBootstrap.dex" /system/bin \
    com.xhr.sfhook.boot.RelayBootstrap "$MODDIR" >> "$DATA/relay.log" 2>&1 < /dev/null
  sleep 2
done
' _ "$MODDIR" "$DATA" >> "$DATA/relay.log" 2>&1 < /dev/null &
  echo $! > "$DATA/daemon.pid"
fi
