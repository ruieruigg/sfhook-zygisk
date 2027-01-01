#!/system/bin/sh
MODDIR="${0%/*}"
. "$MODDIR/common.sh"
ensure_data_dir

if [ -f "$MODDIR/integrity.sha256" ]; then
  if ! (cd "$MODDIR" && sha256sum -c integrity.sha256 >/dev/null 2>&1); then
    set_module_status "[×模块完整性失败]"
    exit 0
  fi
fi

for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22 23 24 25 26 27 28 29 30; do
  if [ "$(getprop sys.boot_completed)" = "1" ]; then
    break
  fi
  sleep 2
done

PRIV="$MODDIR/system/priv-app/$APP_DIR"
if [ ! -f "$PRIV/${APP_DIR}.apk" ]; then
  install_privapp "$PRIV"
fi

chmod 644 "$MODDIR/WebUiServer.dex" 2>/dev/null

if [ ! -s "$MODDIR/webui.token" ]; then
  cat /proc/sys/kernel/random/uuid 2>/dev/null | tr -d '-' > "$MODDIR/webui.token"
fi
TOKEN=$(cat "$MODDIR/webui.token" 2>/dev/null)
printf 'window.SFHOOK_WEBUI_TOKEN = "%s";\n' "$TOKEN" > "$MODDIR/webroot/token.js"
printf 'http://127.0.0.1:8787/\n' > "$MODDIR/webui.url"
chmod 644 "$MODDIR/webroot/token.js" "$MODDIR/webui.url"

if [ -z "$(getprop persist.sfhook.enabled)" ]; then
  setprop persist.sfhook.enabled 1
fi

start_webui() {
  oldpid=$(cat "$MODDIR/webui.pid" 2>/dev/null)
  if [ -n "$oldpid" ] && kill -0 "$oldpid" 2>/dev/null && grep -q "WebUiBootstrap" "/proc/$oldpid/cmdline" 2>/dev/null; then
    return 0
  fi
  ANDROID_DATA=/data ANDROID_ROOT=/system CLASSPATH="$MODDIR/WebUiBootstrap.dex" \
    setsid app_process -Djava.class.path="$MODDIR/WebUiBootstrap.dex" /system/bin \
    com.xhr.sfhook.boot.WebUiBootstrap "$MODDIR" >> "$MODDIR/webui.log" 2>&1 < /dev/null &
  echo $! > "$MODDIR/webui.pid"
}

start_webui
sleep 1
sh "$MODDIR/relay_ctl.sh"

start_call_monitor() {
  if [ -f "$MODDIR/callmon.pid" ]; then
    kill $(cat "$MODDIR/callmon.pid" 2>/dev/null) 2>/dev/null
  fi
  setsid sh "$MODDIR/callmon.sh" >/dev/null 2>&1 < /dev/null &
  echo $! > "$MODDIR/callmon.pid"
}
webui_pid=$(cat "$MODDIR/webui.pid" 2>/dev/null)
if [ -n "$webui_pid" ] && kill -0 "$webui_pid" 2>/dev/null; then
  MODE=$(sed -n 's/.*"mode"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$DATA_DIR/config.json" 2>/dev/null | head -n 1)
  SDK=$(getprop ro.build.version.sdk 2>/dev/null)
  if [ -n "$SDK" ] && [ "$SDK" -le 33 ] 2>/dev/null; then
    [ -n "$MODE" ] || MODE=hook
  else
    [ -n "$MODE" ] || MODE=relay
  fi
  if [ "$(getprop persist.sfhook.licensed)" = "1" ] && [ "$(getprop persist.sfhook.enabled)" = "1" ]; then
    if [ "$MODE" = "hook" ]; then
      set_module_status "[Hook模式]"
    else
      set_module_status "[中继模式]"
    fi
  else
    set_module_status "[未启用]"
  fi
else
  set_module_status "[未启用]"
fi

pm grant "$PKG" android.permission.RECORD_AUDIO >/dev/null 2>&1
pm grant "$PKG" android.permission.READ_PHONE_STATE >/dev/null 2>&1
pm grant "$PKG" android.permission.READ_CALL_LOG >/dev/null 2>&1
pm grant "$PKG" android.permission.CALL_PHONE >/dev/null 2>&1
pm grant "$PKG" android.permission.PROCESS_OUTGOING_CALLS >/dev/null 2>&1
pm grant "$PKG" android.permission.READ_EXTERNAL_STORAGE >/dev/null 2>&1
pm grant "$PKG" android.permission.WRITE_EXTERNAL_STORAGE >/dev/null 2>&1
pm grant "$PKG" android.permission.MANAGE_EXTERNAL_STORAGE >/dev/null 2>&1
pm grant "$PKG" android.permission.READ_MEDIA_IMAGES >/dev/null 2>&1
pm grant "$PKG" android.permission.READ_MEDIA_VIDEO >/dev/null 2>&1

appops set "$PKG" RECORD_AUDIO allow >/dev/null 2>&1
appops set "$PKG" PHONE_CALL_MICROPHONE allow >/dev/null 2>&1
appops set "$PKG" PROJECT_MEDIA allow >/dev/null 2>&1
appops set "$PKG" READ_EXTERNAL_STORAGE allow >/dev/null 2>&1
appops set "$PKG" WRITE_EXTERNAL_STORAGE allow >/dev/null 2>&1
appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1
appops set "$PKG" LEGACY_STORAGE allow >/dev/null 2>&1
appops set "$PKG" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1
appops set "$PKG" WRITE_SETTINGS allow >/dev/null 2>&1
