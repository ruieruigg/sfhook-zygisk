SKIPUNZIP=0

ui_print "- 顺丰小哥录音 Hook"
. "$MODPATH/common.sh"
MODDIR="$MODPATH"

if ! $BOOTMODE; then
  abort "! 请在 Magisk、KernelSU 或 APatch 管理器中安装"
fi

ui_print "- 检测顺丰小哥 App ($PKG)"
SGS_APK=$(find_sgs_apk) || true
if [ -z "$SGS_APK" ]; then
  abort "! 未检测到顺丰小哥 App，请先安装 $PKG"
fi
ui_print "- 已找到: $SGS_APK"

ENV=$(root_env)
ui_print "- Root 环境: $ENV"
if [ "$ENV" = "unknown" ]; then
  abort "! 未识别 Root 环境"
fi

case "${ARCH:-}" in
  arm64|arm) ;;
  *) abort "! 仅支持 arm64/arm 设备" ;;
esac

ui_print "- 检测 Zygisk 环境"
PROVIDER=$(detect_zygisk_provider 2>/dev/null || true)
if [ -n "$PROVIDER" ]; then
  P_ID=$(printf '%s' "$PROVIDER" | cut -d'|' -f1)
  P_NAME=$(printf '%s' "$PROVIDER" | cut -d'|' -f2)
  P_DIR=$(printf '%s' "$PROVIDER" | cut -d'|' -f3)
  P_DISABLED=$(printf '%s' "$PROVIDER" | cut -d'|' -f4)
  ui_print "- 检测到 Zygisk 实现: ${P_NAME:-$P_ID} ($P_ID)"
  if [ "$P_DISABLED" = "1" ]; then
    ui_print "! 该实现模块当前被禁用: $P_DIR"
  fi
  if [ "$ENV" = "magisk" ] && magisk_zygisk_enabled 2>/dev/null; then
    ui_print "! 已检测到独立 Zygisk 实现，Magisk 内置 Zygisk 可能冲突"
  fi
else
  if [ "$ENV" = "magisk" ]; then
    if magisk_zygisk_enabled; then
      ui_print "- Magisk Zygisk 已开启"
    elif enable_magisk_zygisk; then
      ui_print "- Magisk Zygisk 未开启，已开启，重启生效"
    else
      abort "! Magisk Zygisk 开启失败"
    fi
  elif [ "$ENV" = "kernelsu" ] || [ "$ENV" = "apatch" ]; then
    if install_zygisknext; then
      ui_print "- 未检测到 Zygisk 实现，已安装 Zygisk Next，重启生效"
    else
      abort "! Zygisk Next 安装失败"
    fi
  fi
fi

ui_print "- 检测挂载元模块"
if [ "$ENV" = "kernelsu" ] || [ "$ENV" = "apatch" ]; then
  META=$(detect_metamodule 2>/dev/null || true)
  if [ -n "$META" ]; then
    M_ID=$(printf '%s' "$META" | cut -d'|' -f1)
    M_NAME=$(printf '%s' "$META" | cut -d'|' -f2)
    M_DIR=$(printf '%s' "$META" | cut -d'|' -f3)
    M_DIS=$(printf '%s' "$META" | cut -d'|' -f4)
    ui_print "- 检测到元模块: ${M_NAME:-$M_ID} ($M_ID)"
    if [ "$M_DIS" = "1" ]; then
      ui_print "! 元模块当前被禁用: $M_DIR"
    fi
  else
    ui_print "- 未检测到元模块，安装自带 Hybrid Mount"
    if install_metamodule; then
      ui_print "- 已安装 Hybrid Mount 元模块，重启生效"
    else
      abort "! 元模块安装失败"
    fi
  fi
else
  ui_print "- 当前 Root 使用内置挂载，无需元模块"
fi

PRIV="$MODPATH/system/priv-app/$APP_DIR"
if install_privapp "$PRIV"; then
  ui_print "- 已系统化到 priv-app"
else
  abort "! 复制顺丰小哥 APK 失败"
fi
if generate_privapp_xml "$MODPATH"; then
  ui_print "- 已按小哥 APK Manifest 动态生成 privapp 白名单"
else
  abort "! 解析小哥 APK Manifest 权限失败，已中止安装（避免白名单不完整导致卡第一屏）"
fi

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/common.sh" 0 0 0755

ui_print "- 安装完成，重启设备"
ui_print "- WebUI 地址写入模块目录 webui.url"
