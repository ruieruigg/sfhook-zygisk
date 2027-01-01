#!/system/bin/sh
# 卸载清理：停止本模块进程，清理数据目录、WebUI 临时文件和投放到目标 App 的库文件。
MODDIR="${0%/*}"
DATA_DIR="/data/adb/sfhook"
PKG="com.sgs.next"

# 1. 按命令行特征安全停止模块进程（先 TERM，再 KILL；不盲信 pid 文件）
stop_matching() {
  pattern="$1"
  for round in 1 2 3 4 5; do
    found=0
    for p in /proc/[0-9]*; do
      [ -r "$p/cmdline" ] || continue
      pid="${p#/proc/}"
      [ "$pid" = "$$" ] && continue
      cmd=$(tr '\0' ' ' < "$p/cmdline" 2>/dev/null)
      case "$cmd" in
        *"$pattern"*)
          found=1
          kill "$pid" 2>/dev/null
          ;;
      esac
    done
    [ "$found" = 0 ] && return 0
    sleep 1
  done
  for p in /proc/[0-9]*; do
    [ -r "$p/cmdline" ] || continue
    pid="${p#/proc/}"
    [ "$pid" = "$$" ] && continue
    cmd=$(tr '\0' ' ' < "$p/cmdline" 2>/dev/null)
    case "$cmd" in
      *"$pattern"*) kill -9 "$pid" 2>/dev/null ;;
    esac
  done
}

for pattern in \
  "com.xhr.sfhook.boot.WebUiBootstrap" \
  "com.xhr.micrelay.RelayMain" \
  "com.xhr.sfhook.boot.RelayBootstrap" \
  "$MODDIR/callmon.sh" \
  "$MODDIR/relay_ctl.sh" \
  "sgs_update_monitor.sh" \
  "sgsmon" \
  "RECORD_AUDIO allow"; do
  stop_matching "$pattern"
done

# 2. 强制停止小哥，清理注入 lib、Hook 缓存；不动 App 自身数据
for u in 0 $(ls /data/user 2>/dev/null | grep -E '^[0-9]+$'); do
  am force-stop --user "$u" "$PKG" 2>/dev/null
done
am force-stop "$PKG" 2>/dev/null

for app_dir in /data/app/~~*/$PKG-* /data/app/$PKG-* /data/app/*/$PKG-*; do
  [ -d "$app_dir/lib" ] || continue
  for abi_dir in "$app_dir/lib"/*; do
    [ -d "$abi_dir" ] || continue
    rm -f "$abi_dir/libsfhook_core.so" "$abi_dir/libsfhook_lsplant.so" \
      "$abi_dir/liblsplant.so" "$abi_dir/libsfhook.dex.enc" \
      "$abi_dir/libsfhook.receipt" 2>/dev/null
  done
done

for f in /data/user/*/com.sgs.next/files/sgs-update.json \
         /data/user_de/*/com.sgs.next/files/sgs-update.json; do
  [ -n "$f" ] && rm -f "$f" 2>/dev/null
done

# 3. 删除模块根目录新增运行文件；不删除 disable 与 system overlay 文件
rm -rf "$MODDIR/backup" 2>/dev/null
rm -f "$MODDIR/update_in_progress" "$MODDIR/ManifestTool.dex" \
  "$MODDIR/sgsmon.pid" "$MODDIR/webui.token" "$MODDIR/webui.pid" \
  "$MODDIR/webui.url" "$MODDIR/webui.log" "$MODDIR/callmon.pid" \
  "$MODDIR/webroot/token.js" 2>/dev/null

# 4. 删除临时文件、旧版残留和运行数据
rm -f /data/local/tmp/sf-sgs-update-*.apk /data/local/tmp/privapp.* 2>/dev/null
rm -rf /data/adb/sfhook_lib_backup /data/adb/sfhook_manual_safe 2>/dev/null
rm -f /data/adb/sfhook_priv.log 2>/dev/null
rm -rf "$DATA_DIR" /data/adb/sf-mic-relay

# 5. 清理属性（有 resetprop 时删除，否则清空）
for k in licensed enabled log device expire; do
  if command -v resetprop >/dev/null 2>&1; then
    resetprop -d "persist.sfhook.$k" 2>/dev/null
  else
    setprop "persist.sfhook.$k" "" 2>/dev/null
  fi
done
if command -v resetprop >/dev/null 2>&1; then
  resetprop -d persist.sfmicrelay.mode 2>/dev/null
else
  setprop persist.sfmicrelay.mode "" 2>/dev/null
fi

sync
exit 0
