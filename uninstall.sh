#!/system/bin/sh
# 卸载清理：停止本模块进程，清理数据目录、WebUI 临时文件和投放到目标 App 的库文件。
MODDIR="${0%/*}"
DATA_DIR="/data/adb/sfhook"
PKG="com.sgs.next"

# 1. 停止 WebUI / callmon 进程
for pf in "$MODDIR/webui.pid" "$MODDIR/callmon.pid"; do
  if [ -f "$pf" ]; then
    kill "$(cat "$pf" 2>/dev/null)" 2>/dev/null
  fi
done
for p in /proc/[0-9]*; do
  [ -r "$p/cmdline" ] || continue
  cmd=$(tr '\0' ' ' < "$p/cmdline" 2>/dev/null)
  case "$cmd" in
    *com.xhr.sfhook.boot.WebUiBootstrap*|*"$MODDIR/callmon.sh"*)
      kill "${p#/proc/}" 2>/dev/null
      ;;
  esac
done

# 2. 删除 companion 投放到目标 App lib 目录的文件
for app_dir in /data/app/~~*/$PKG-* /data/app/$PKG-* /data/app/*/$PKG-*; do
  [ -d "$app_dir/lib" ] || continue
  for abi_dir in "$app_dir/lib"/*; do
    [ -d "$abi_dir" ] || continue
    rm -f "$abi_dir/libsfhook_core.so" "$abi_dir/libsfhook_lsplant.so" \
      "$abi_dir/liblsplant.so" "$abi_dir/libsfhook.dex.enc" \
      "$abi_dir/libsfhook.receipt" 2>/dev/null
  done
done

# 3. 删除运行数据、日志和 WebUI 临时文件
rm -rf "$DATA_DIR"
rm -f "$MODDIR/webui.token" "$MODDIR/webui.pid" "$MODDIR/webui.url" \
  "$MODDIR/webui.log" "$MODDIR/callmon.pid" "$MODDIR/webroot/token.js" 2>/dev/null

# 4. 清理属性（有 resetprop 时删除，否则清空）
for k in licensed enabled log device expire; do
  if command -v resetprop >/dev/null 2>&1; then
    resetprop -d "persist.sfhook.$k" 2>/dev/null
  else
    setprop "persist.sfhook.$k" "" 2>/dev/null
  fi
done

exit 0
