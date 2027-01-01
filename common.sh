PKG="com.sgs.next"
APP_DIR="SgsNext"
DATA_DIR="/data/adb/sfhook"

ensure_data_dir() {
  mkdir -p "$DATA_DIR"
  chmod 700 "$DATA_DIR" 2>/dev/null
  for f in license.json license.receipt config.json device_id; do
    src="${MODDIR:-${MODPATH:-${0%/*}}}/$f"
    dst="$DATA_DIR/$f"
    if [ -f "$src" ] && [ ! -f "$dst" ]; then
      cp -f "$src" "$dst"
      chmod 600 "$dst" 2>/dev/null
    fi
  done
  return 0
}

set_module_status() {
  prop="${MODDIR:-${MODPATH:-${0%/*}}}/module.prop"
  [ -f "$prop" ] || return 0
  tmp="$prop.tmp"
  sed "s/^description=.*/description=$1/" "$prop" > "$tmp" || return 0
  mv -f "$tmp" "$prop"
  chmod 644 "$prop" 2>/dev/null
  return 0
}

is_ksu() {
  [ -n "$KSU" ] && [ "$KSU" != "0" ] && [ "$KSU" != "false" ] && return 0
  [ -d /data/adb/ksu ] && return 0
  [ -f /data/adb/ksud ] && return 0
  [ -x /data/adb/ksu/bin/ksud ] && return 0
  return 1
}

is_apatch() {
  [ -n "$APATCH" ] && [ "$APATCH" != "0" ] && [ "$APATCH" != "false" ] && return 0
  [ -d /data/adb/apatch ] && return 0
  [ -d /data/adb/ap ] && return 0
  return 1
}

is_magisk() {
  [ -n "$MAGISK_VER" ] && return 0
  [ -n "$MAGISK_VER_CODE" ] && ! is_ksu && ! is_apatch && return 0
  [ -d /data/adb/magisk ] && ! is_ksu && ! is_apatch && return 0
  command -v magisk >/dev/null 2>&1 && ! is_ksu && ! is_apatch && return 0
  return 1
}

root_env() {
  if is_ksu; then
    echo "kernelsu"
  elif is_apatch; then
    echo "apatch"
  elif is_magisk; then
    echo "magisk"
  else
    echo "unknown"
  fi
}

pm_path() {
  pm path "$1" 2>/dev/null | head -n 1 | sed 's/^package://'
}

find_sgs_apk() {
  apk=$(pm_path "$PKG")
  if [ -n "$apk" ] && [ -f "$apk" ]; then
    echo "$apk"
    return 0
  fi
  for dir in /data/app/~~*~~/${PKG}-* /data/app/${PKG}-* /data/app/*/${PKG}-*; do
    if [ -f "$dir/base.apk" ]; then
      echo "$dir/base.apk"
      return 0
    fi
  done
  return 1
}

install_privapp() {
  dest_dir="$1"
  apk=$(find_sgs_apk) || return 1
  mkdir -p "$dest_dir"
  cp -f "$apk" "$dest_dir/${APP_DIR}.apk"
  chmod 644 "$dest_dir/${APP_DIR}.apk"
  return 0
}
generate_privapp_xml() {
  moddir="$1"
  base="$moddir/system/etc/permissions/privapp-permissions-com.sgs.next.xml"
  apk="$moddir/system/priv-app/SgsNext/SgsNext.apk"
  tool="$moddir/ManifestTool.dex"
  [ -f "$base" ] && [ -f "$apk" ] || return 1
  tmp=""
  if [ -f "$tool" ] && command -v app_process >/dev/null 2>&1; then
    tmp=$(mktemp "$moddir/.manifest.XXXXXX" 2>/dev/null) || return 1
    ANDROID_DATA=/data ANDROID_ROOT=/system CLASSPATH="$tool" \
      app_process -Djava.class.path="$tool" /system/bin \
      com.xhr.sfhook.tool.ManifestTool "$apk" > "$tmp" 2>/dev/null || { rm -f "$tmp"; return 1; }
  else
    return 1
  fi
  pkg=$(sed -n 's/^PKG=//p' "$tmp" | head -n 1)
  vc=$(sed -n 's/^VC=//p' "$tmp" | head -n 1)
  perms="$moddir/.perms.$$"
  {
    sed -n 's/.*<permission name="\([^"]*\)".*/\1/p' "$base"
    sed -n 's/^PERM=//p' "$tmp"
  } | LC_ALL=C sort -u > "$perms"
  rm -f "$tmp"
  if [ "$pkg" != "com.sgs.next" ] || [ -z "$vc" ] || [ "$vc" = "0" ] || [ ! -s "$perms" ]; then
    rm -f "$perms"; return 1
  fi
  bakdir="$moddir/backup"
  mkdir -p "$bakdir"
  cp -f "$base" "$bakdir/privapp-permissions-com.sgs.next.xml.bak" 2>/dev/null || true
  rm -f "$base.bak" "$moddir/system/etc/sysconfig/com.sgs.next.xml" "$moddir/system/etc/sysconfig/com.sgs.next.xml.bak" 2>/dev/null || true
  btmp="${base}.new"
  {
    echo '<?xml version="1.0" encoding="utf-8"?>'
    echo '<permissions>'
    echo '    <privapp-permissions package="com.sgs.next">'
    while IFS= read -r perm; do
      case "$perm" in (*[!A-Za-z0-9_.]*|'') continue ;; esac
      echo "        <permission name=\"$perm\" />"
    done < "$perms"
    echo '    </privapp-permissions>'
    echo '</permissions>'
  } > "$btmp"
  chmod 644 "$btmp"
  mv -f "$btmp" "$base" || {
    cp -f "$bakdir/privapp-permissions-com.sgs.next.xml.bak" "$base" 2>/dev/null
    rm -f "$perms" "$btmp"
    return 1
  }
  rm -f "$perms"
  return 0
}

magisk_bin() {
  for p in /data/adb/magisk/magisk /data/adb/magisk/magisk64 /data/adb/magisk/magisk32 /system/bin/magisk; do
    [ -x "$p" ] && { echo "$p"; return 0; }
  done
  command -v magisk 2>/dev/null || return 1
}

magisk_zygisk_enabled() {
  b=$(magisk_bin) || return 1
  "$b" --sqlite "SELECT value FROM settings WHERE key='zygisk';" 2>/dev/null | tr -d '\r' | grep -q '1'
}

enable_magisk_zygisk() {
  b=$(magisk_bin) || return 1
  "$b" --sqlite "INSERT OR REPLACE INTO settings (key,value) VALUES('zygisk',1);" >/dev/null 2>&1
  magisk_zygisk_enabled
}

is_zygisk_provider_dir() {
  dir="$1"
  [ -f "$dir/module.prop" ] || return 1
  id=$(sed -n 's/^id=//p' "$dir/module.prop" 2>/dev/null | head -n1 | tr -d '\r')
  name=$(sed -n 's/^name=//p' "$dir/module.prop" 2>/dev/null | head -n1 | tr -d '\r')
  desc=$(sed -n 's/^description=//p' "$dir/module.prop" 2>/dev/null | head -n1 | tr -d '\r')
  case "$id" in
    sfhook_zygisk|zygisk_lsposed|zygisk_vector|zygisk-vector|zygisk-sui|zygisk-assistant|zygisk-detach|znnext) return 1 ;;
    zygisksu|rezygisk|zygisk_mod|zygisk-mod|zygisk_su|zygisk-su|neozygisk|nyazygisk|zygisknext) return 0 ;;
  esac
  case "$name" in
    *"Zygisk Next"*|*"NeoZygisk"*|*"NyaZygisk"*|*"ReZygisk"*|*"Zygisk_mod"*|*"Zygisk Mod"*|*"ZygiskSU"*) return 0 ;;
  esac
  case "$desc" in
    *"Standalone implementation of Zygisk"*|*"Zygote injection with ptrace"*) return 0 ;;
  esac
  return 1
}

detect_zygisk_provider() {
  root="${ZYGISK_MODULES_DIR:-/data/adb/modules}"
  for d in "$root"/*; do
    [ -d "$d" ] || continue
    is_zygisk_provider_dir "$d" || continue
    id=$(sed -n 's/^id=//p' "$d/module.prop" 2>/dev/null | head -n1 | tr -d '\r')
    name=$(sed -n 's/^name=//p' "$d/module.prop" 2>/dev/null | head -n1 | tr -d '\r')
    disabled=0
    if [ -f "$d/disable" ] || [ -f "$d/remove" ]; then
      disabled=1
    fi
    printf '%s|%s|%s|%s\n' "$id" "$name" "$d" "$disabled"
    return 0
  done
  return 1
}

is_metamodule_dir() {
  dir="$1"
  [ -f "$dir/module.prop" ] && [ ! -f "$dir/remove" ] || return 1
  if grep -qE '^metamodule=([[:space:]]*(1|true|TRUE|True))[[:space:]]*\r?$' "$dir/module.prop" 2>/dev/null; then
    return 0
  fi
  id=$(sed -n 's/^id=//p' "$dir/module.prop" 2>/dev/null | head -n1 | tr -d '\r')
  case "$id" in
    hybrid_mount|meta-hybrid_mount|meta-overlayfs|overlayfs|meta-overlayfsx|mountify|meta-mm|magic_mount_rs|meta-magic_mount|meta-magic_mount-rs|meta-magicmount|meta-zeromount|zeromount|nomount|meta-nomount|meta-mount|metamodulesuite|meta-suite) return 0 ;;
  esac
  return 1
}

detect_metamodule() {
  modules_dir="${METAMODULE_MODULES_DIR:-/data/adb/modules}"
  link="${METAMODULE_LINK:-/data/adb/metamodule}"
  if [ -L "$link" ] || [ -e "$link" ]; then
    target=$(readlink "$link" 2>/dev/null || true)
    if [ -n "$target" ]; then
      case "$target" in
        /*) resolved="$target" ;;
        *) resolved="$(dirname "$link")/$target" ;;
      esac
      if [ -f "$resolved/module.prop" ]; then
        id=$(sed -n 's/^id=//p' "$resolved/module.prop" | head -n1 | tr -d '\r')
        name=$(sed -n 's/^name=//p' "$resolved/module.prop" | head -n1 | tr -d '\r')
        disabled=0
        if [ -f "$resolved/disable" ] || [ -f "$resolved/remove" ]; then disabled=1; fi
        printf '%s|%s|%s|%s\n' "${id:-unknown}" "${name:-$id}" "$resolved" "$disabled"
        return 0
      fi
    fi
  fi
  for d in "$modules_dir"/*; do
    [ -d "$d" ] || continue
    is_metamodule_dir "$d" || continue
    id=$(sed -n 's/^id=//p' "$d/module.prop" 2>/dev/null | head -n1 | tr -d '\r')
    name=$(sed -n 's/^name=//p' "$d/module.prop" 2>/dev/null | head -n1 | tr -d '\r')
    disabled=0
    if [ -f "$d/disable" ] || [ -f "$d/remove" ]; then disabled=1; fi
    printf '%s|%s|%s|%s\n' "${id:-unknown}" "${name:-$id}" "$d" "$disabled"
    return 0
  done
  return 1
}

install_metamodule() {
  modules_dir="${METAMODULE_MODULES_DIR:-/data/adb/modules}"
  link="${METAMODULE_LINK:-/data/adb/metamodule}"
  if detect_metamodule >/dev/null 2>&1; then
    return 0
  fi
  base="${MODPATH:-${MODDIR:-${0%/*}}}"
  src=""
  for cand in "$base/metamodules/hybrid_mount" "$base/metamodules/meta-overlayfs" "$base/metamodules/mountify"; do
    if [ -f "$cand/module.prop" ]; then src="$cand"; break; fi
  done
  if [ -z "$src" ]; then
    for cand in "$base"/metamodules/*; do
      if [ -f "$cand/module.prop" ]; then src="$cand"; break; fi
    done
  fi
  [ -n "$src" ] || return 1
  id=$(sed -n 's/^id=//p' "$src/module.prop" 2>/dev/null | head -n1 | tr -d '\r')
  [ -n "$id" ] || id="hybrid_mount"
  dst="$modules_dir/$id"
  mkdir -p "$dst" || return 1
  cp -rf "$src/." "$dst/" || return 1
  rm -f "$dst/disable" "$dst/remove" "$dst/skip_mount"
  chmod 755 "$dst"/*.sh 2>/dev/null
  chmod 755 "$dst/hybrid-mount" 2>/dev/null
  chmod 644 "$dst/module.prop" "$dst/config.toml" "$dst/module_blacklist.toml" 2>/dev/null
  chmod 755 "$dst/vfs" 2>/dev/null
  [ -d "$dst/vfs/binaries" ] && chmod 644 "$dst"/vfs/binaries/* 2>/dev/null
  chmod 755 "$dst"/vfs/*.sh 2>/dev/null
  if [ ! -e "$link" ] || [ -L "$link" ]; then
    ln -sfn "$dst" "$link" 2>/dev/null || true
  fi
  return 0
}

install_zygisknext() {
  src="$MODPATH/zygisknext"
  dst="/data/adb/modules/zygisksu"
  [ -d "$src" ] || return 1
  if detect_zygisk_provider >/dev/null 2>&1; then
    return 0
  fi
  if [ -f "$dst/module.prop" ]; then
    rm -f "$dst/disable" "$dst/remove"
    return 0
  fi
  mkdir -p "$dst" || return 1
  cp -rf "$src/." "$dst/" || return 1
  [ -f "$dst/module.prop" ] && cp -f "$dst/module.prop" "$dst/module.prop.orig"
  if [ ! -f "$dst/machikado" ]; then
    arch="${ARCH:-$(getprop ro.product.cpu.abi 2>/dev/null)}"
    case "$arch" in
      arm64)
        if [ -f "$dst/machikado.arm64_32" ] && [ -n "$(getprop ro.product.cpu.abilist32 2>/dev/null)" ]; then
          cp -f "$dst/machikado.arm64_32" "$dst/machikado" || return 1
        elif [ -f "$dst/machikado.arm64" ]; then
          cp -f "$dst/machikado.arm64" "$dst/machikado" || return 1
        else
          return 1
        fi
        ;;
      arm)
        [ -f "$dst/machikado.arm" ] || return 1
        cp -f "$dst/machikado.arm" "$dst/machikado" || return 1
        ;;
      *) return 1 ;;
    esac
  fi
  rm -f "$dst"/machikado.arm* "$dst"/machikado.x64* "$dst"/machikado.riscv64* "$dst"/*.sha256
  rm -f "$dst/disable" "$dst/remove" "$dst/skip_mount"
  chmod 755 "$dst/bin/zygiskd64" "$dst/bin/zygiskd32" 2>/dev/null
  chmod 644 "$dst/action.sh" "$dst/cleanup.sh" "$dst/post-fs-data.sh" "$dst/service.sh" "$dst/uninstall.sh" "$dst/emulated-soft-reboot.sh" 2>/dev/null
  chmod 644 "$dst"/lib/*.so "$dst"/lib64/*.so "$dst/module.prop" "$dst/module.prop.orig" "$dst/sepolicy.rule" "$dst/mazoku" "$dst/machikado" 2>/dev/null
  ln -sf ./zygiskd64 "$dst/bin/zygiskd"
  mkdir -p /data/adb/zygisksu /data/adb/service.d
  cp -f "$dst/cleanup.sh" /data/adb/service.d/.zn_cleanup.sh 2>/dev/null
  chmod 755 /data/adb/service.d/.zn_cleanup.sh 2>/dev/null
  if is_ksu; then
    mkdir -p /data/adb/ksu/bin
    ln -sf "$dst/bin/zygiskd" /data/adb/ksu/bin/znctl
  elif is_apatch; then
    mkdir -p /data/adb/ap/bin
    ln -sf "$dst/bin/zygiskd" /data/adb/ap/bin/znctl
  fi
  return 0
}
