#!/system/bin/sh
MODDIR="${0%/*}"
. "$MODDIR/common.sh"
ensure_data_dir
rm -f "$MODDIR/system/etc/sysconfig/com.sgs.next.xml" "$MODDIR/system/etc/sysconfig/com.sgs.next.xml.bak" "$MODDIR/system/etc/permissions/privapp-permissions-com.sgs.next.xml.bak" 2>/dev/null

MARK="$MODDIR/update_in_progress"
if [ -f "$MARK" ]; then
  STAGE=$(cat "$MARK" 2>/dev/null | tr -d '\r\n')
  RECOVER_OK=1
  if [ "$STAGE" = "preparing" ] || [ "$STAGE" = "rolling_back" ]; then
    BAK="$MODDIR/backup"
    if [ -f "$BAK/SgsNext.apk.bak" ]; then
      cp -f "$BAK/SgsNext.apk.bak" "$MODDIR/system/priv-app/SgsNext/SgsNext.apk" 2>/dev/null || RECOVER_OK=0
    else
      RECOVER_OK=0
    fi
    if [ -f "$BAK/privapp-permissions-com.sgs.next.xml.bak" ]; then
      cp -f "$BAK/privapp-permissions-com.sgs.next.xml.bak" "$MODDIR/system/etc/permissions/privapp-permissions-com.sgs.next.xml" 2>/dev/null || RECOVER_OK=0
    else
      RECOVER_OK=0
    fi
    if [ "$RECOVER_OK" = "0" ]; then
      touch "$MODDIR/disable"
    fi
  fi
  if [ "$RECOVER_OK" = "1" ]; then
    rm -f "$MARK" 2>/dev/null
  fi
fi

PRIV="$MODDIR/system/priv-app/$APP_DIR"
if [ ! -f "$PRIV/${APP_DIR}.apk" ]; then
  install_privapp "$PRIV"
fi
set_module_status "[模块载入中]"


ZN_DIR="/data/adb/modules/zygisksu"
ZN_SRC="$MODDIR/zygisknext"
if [ -d "$ZN_DIR" ] && [ ! -s "$ZN_DIR/module.prop" ]; then
  if [ -s "$ZN_SRC/module.prop" ]; then
    if [ ! -s "$ZN_DIR/module.prop.orig" ]; then
      cp -f "$ZN_SRC/module.prop" "$ZN_DIR/module.prop.orig" 2>/dev/null
    fi
    cp -f "$ZN_SRC/module.prop" "$ZN_DIR/module.prop" 2>/dev/null
    chmod 644 "$ZN_DIR/module.prop" "$ZN_DIR/module.prop.orig" 2>/dev/null
    rm -f "$ZN_DIR/disable" "$ZN_DIR/remove" 2>/dev/null
  fi
fi
