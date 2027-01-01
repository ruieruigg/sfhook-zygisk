#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
OUT="$ROOT/../dist"
VERSION=$(sed -n 's/^version=//p' "$ROOT/module.prop")
BUILD="$ROOT/build"
SDK="${ANDROID_HOME:-/root/android-sdk}"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
D8="$SDK/build-tools/34.0.0/d8"
CLANG21="${CLANG21:-/tmp/clang21root/usr/lib/llvm21/bin}"
CLANG_LIB="${CLANG_LIB:-/tmp/clang21root/usr/lib:/tmp/clang21root/lib}"
SYSROOT="${SYSROOT:-/tmp/ndk30/android-ndk-r30/toolchains/llvm/prebuilt/linux-x86_64/sysroot}"
RESDIR="${RESDIR:-$(dirname "$SYSROOT")/lib/clang/21}"
LLD="${LLD:-/tmp/clang21root/usr/bin/ld.lld}"

[ -f "$ANDROID_JAR" ] || { echo "missing android.jar: $ANDROID_JAR" >&2; exit 1; }
[ -x "$D8" ] || { echo "missing d8: $D8" >&2; exit 1; }
[ -x "$CLANG21/clang" ] || { echo "missing clang21: $CLANG21/clang" >&2; exit 1; }
[ -d "$SYSROOT/usr/include" ] || { echo "missing sysroot: $SYSROOT" >&2; exit 1; }
[ -d "$RESDIR/include" ] || { echo "missing clang resource dir: $RESDIR" >&2; exit 1; }

export LD_LIBRARY_PATH="$CLANG_LIB${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
CC="$CLANG21/clang"
CXX="$CLANG21/clang++"
CXXINC="-isystem $SYSROOT/usr/include/c++/v1"

rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/boot" "$BUILD/bootdex" \
         "$BUILD/hookclasses" "$BUILD/hookdex" "$BUILD/relayboot" "$BUILD/relaybootdex" "$BUILD/fakelibs" \
         "$BUILD/obj64" "$BUILD/obj32" "$OUT"
ar rcs "$BUILD/fakelibs/libssp_nonshared.a" 2>/dev/null || true

rc4() {
python3 - "$1" "$2" <<'PY'
import sys
key=b"SfHook-Core-Key1"
data=open(sys.argv[1],'rb').read()
s=list(range(256)); j=0
for i in range(256):
    j=(j+s[i]+key[i%16])&255; s[i],s[j]=s[j],s[i]
i=j=0; out=bytearray(data)
for k in range(len(out)):
    i=(i+1)&255; j=(j+s[i])&255; s[i],s[j]=s[j],s[i]; out[k]^=s[(s[i]+s[j])&255]
open(sys.argv[2],'wb').write(out)
PY
}

# ---- WebUI dex ----
javac -source 8 -target 8 -classpath "$ANDROID_JAR" -d "$BUILD/classes" \
  "$ROOT/java/com/xhr/sfhook/webui/WebUiServer.java"
"$D8" --release --lib "$ANDROID_JAR" --output "$BUILD/dex" \
  "$BUILD/classes"/com/xhr/sfhook/webui/*.class
rc4 "$BUILD/dex/classes.dex" "$ROOT/WebUiServer.dex.enc"

mkdir -p "$BUILD/toolclasses" "$BUILD/tooldex"
javac -source 8 -target 8 -classpath "$ANDROID_JAR" -d "$BUILD/toolclasses" \
  "$ROOT/java/com/xhr/sfhook/tool/ManifestTool.java"
"$D8" --release --lib "$ANDROID_JAR" --output "$BUILD/tooldex" \
  "$BUILD/toolclasses"/com/xhr/sfhook/tool/*.class
cp -f "$BUILD/tooldex/classes.dex" "$ROOT/ManifestTool.dex"
chmod 644 "$ROOT/ManifestTool.dex"

javac -source 8 -target 8 -classpath "$ANDROID_JAR" -d "$BUILD/boot" \
  "$ROOT/java/com/xhr/sfhook/boot/WebUiBootstrap.java"
"$D8" --release --lib "$ANDROID_JAR" --output "$BUILD/bootdex" \
  "$BUILD/boot"/com/xhr/sfhook/boot/*.class
cp -f "$BUILD/bootdex/classes.dex" "$ROOT/WebUiBootstrap.dex"

javac -source 8 -target 8 -classpath "$ANDROID_JAR" -d "$BUILD/relayboot" \
  "$ROOT/java/com/xhr/sfhook/boot/RelayBootstrap.java"
"$D8" --release --lib "$ANDROID_JAR" --output "$BUILD/relaybootdex" \
  "$BUILD/relayboot"/com/xhr/sfhook/boot/*.class
cp -f "$BUILD/relaybootdex/classes.dex" "$ROOT/RelayBootstrap.dex"
chmod 644 "$ROOT/RelayBootstrap.dex"

# ---- hook dex ----
javac -source 8 -target 8 -classpath "$ANDROID_JAR" -d "$BUILD/hookclasses" \
  "$ROOT"/java/pine/*.java
"$D8" --release --lib "$ANDROID_JAR" --output "$BUILD/hookdex" \
  "$BUILD/hookclasses"/com/xhr/sfhook/pine/*.class
rc4 "$BUILD/hookdex/classes.dex" "$ROOT/SfHook.dex.enc"

# ---- relay dex ----
mkdir -p "$BUILD/relayclasses" "$BUILD/relaydex"
javac -source 8 -target 8 -classpath "$ANDROID_JAR" -d "$BUILD/relayclasses" \
  "$ROOT"/java/com/xhr/micrelay/*.java
"$D8" --release --lib "$ANDROID_JAR" --output "$BUILD/relaydex" \
  "$BUILD/relayclasses"/com/xhr/micrelay/*.class
rc4 "$BUILD/relaydex/classes.dex" "$ROOT/RelayMain.dex.enc"
rm -f "$ROOT/RelayMain.dex"

DEX_MD5=$(md5sum "$ROOT/SfHook.dex.enc" | cut -d' ' -f1)
WEBUI_MD5=$(md5sum "$ROOT/WebUiServer.dex.enc" | cut -d' ' -f1)
RELAY_MD5=$(md5sum "$ROOT/RelayMain.dex.enc" | cut -d' ' -f1)

# ---- native ----
compile_xz() {
  target=$1
  outdir=$2
  for f in xz_dec_stream xz_dec_lzma2 xz_dec_bcj xz_crc32 xz_crc64; do
    "$CC" --target="$target" --sysroot="$SYSROOT" -resource-dir "$RESDIR" -O2 -fPIC \
      -I "$ROOT/native/xz" -c "$ROOT/native/xz/$f.c" -o "$outdir/$f.o"
  done
}

build_arm64() {
  target=aarch64-linux-android28
  abi=arm64-v8a
  compile_xz "$target" "$BUILD/obj64"
  "$CXX" --target="$target" --sysroot="$SYSROOT" -resource-dir "$RESDIR" -O2 -fPIC -std=c++20 \
    -Wl,--strip-all --ld-path="$LLD" $CXXINC -I "$ROOT/native/lsplant/include" -I "$ROOT/native" \
    -I "$ROOT/native/xz" -I "$ROOT/native/dobby" -nostdlib++ \
    -shared -Wl,-Bsymbolic -Wl,--pack-dyn-relocs=none -o "$ROOT/lib/$abi/libsfhook_lsplant.so" "$ROOT/native/lsplant_bridge.cpp" \
    "$BUILD/obj64"/*.o -L"$ROOT/lib/$abi" -llsplant -L"$BUILD/fakelibs" \
    "$ROOT/native/dobby/$abi/libdobby.a" \
    "$SYSROOT/usr/lib/aarch64-linux-android/libc++_static.a" \
    "$SYSROOT/usr/lib/aarch64-linux-android/libc++abi.a" -llog -ldl
  BRIDGE_MD5=$(md5sum "$ROOT/lib/$abi/libsfhook_lsplant.so" | cut -d' ' -f1)
  PLANT_MD5=$(md5sum "$ROOT/lib/$abi/liblsplant.so" | cut -d' ' -f1)
  "$CXX" --target="$target" --sysroot="$SYSROOT" -resource-dir "$RESDIR" -O2 -fPIC -shared \
    -DSFHOOK_DEX_MD5=\""$DEX_MD5"\" -DSFHOOK_WEBUI_MD5=\""$WEBUI_MD5"\" -DSFHOOK_RELAY_MD5=\""$RELAY_MD5"\" \
    -DSFHOOK_BRIDGE_MD5=\""$BRIDGE_MD5"\" -DSFHOOK_LSPLANT_MD5=\""$PLANT_MD5"\" \
    -Wl,--pack-dyn-relocs=none -o "$ROOT/lib/$abi/libsfhook_core.so" "$ROOT/native/sfhook_core.cpp" \
    -L"$BUILD/fakelibs" -llog -ldl
  "$CXX" --target="$target" --sysroot="$SYSROOT" -resource-dir "$RESDIR" -O2 -fPIC -shared \
    --ld-path="$LLD" -I "$ROOT/native" -std=c++17 -Wl,--strip-all -nostdlib++ \
    -Wl,--pack-dyn-relocs=none -o "$ROOT/zygisk/$abi.so" "$ROOT/native/zygisk.cpp" \
    "$SYSROOT/usr/lib/aarch64-linux-android/libc++_static.a" \
    "$SYSROOT/usr/lib/aarch64-linux-android/libc++abi.a" \
    -L"$BUILD/fakelibs" -llog -ldl
}

build_arm() {
  target=armv7a-linux-androideabi28
  abi=armeabi-v7a
  compile_xz "$target" "$BUILD/obj32"
  "$CXX" --target="$target" --sysroot="$SYSROOT" -resource-dir "$RESDIR" -O2 -fPIC -std=c++20 \
    -Wl,--strip-all --ld-path="$LLD" $CXXINC -I "$ROOT/native/lsplant/include" -I "$ROOT/native" \
    -I "$ROOT/native/xz" -I "$ROOT/native/dobby" -nostdlib++ \
    -shared -Wl,-Bsymbolic -Wl,--pack-dyn-relocs=none -o "$ROOT/lib/$abi/libsfhook_lsplant.so" "$ROOT/native/lsplant_bridge.cpp" \
    "$BUILD/obj32"/*.o -L"$ROOT/lib/$abi" -llsplant -L"$BUILD/fakelibs" \
    "$ROOT/native/dobby/$abi/libdobby.a" \
    "$SYSROOT/usr/lib/arm-linux-androideabi/libc++_static.a" \
    "$SYSROOT/usr/lib/arm-linux-androideabi/libc++abi.a" -llog -ldl
  BRIDGE_MD5=$(md5sum "$ROOT/lib/$abi/libsfhook_lsplant.so" | cut -d' ' -f1)
  PLANT_MD5=$(md5sum "$ROOT/lib/$abi/liblsplant.so" | cut -d' ' -f1)
  "$CXX" --target="$target" --sysroot="$SYSROOT" -resource-dir "$RESDIR" -O2 -fPIC -shared \
    -DSFHOOK_DEX_MD5=\""$DEX_MD5"\" -DSFHOOK_WEBUI_MD5=\""$WEBUI_MD5"\" -DSFHOOK_RELAY_MD5=\""$RELAY_MD5"\" \
    -DSFHOOK_BRIDGE_MD5=\""$BRIDGE_MD5"\" -DSFHOOK_LSPLANT_MD5=\""$PLANT_MD5"\" \
    -Wl,--pack-dyn-relocs=none -o "$ROOT/lib/$abi/libsfhook_core.so" "$ROOT/native/sfhook_core.cpp" \
    -L"$BUILD/fakelibs" -llog -ldl
  "$CXX" --target="$target" --sysroot="$SYSROOT" -resource-dir "$RESDIR" -O2 -fPIC -shared \
    --ld-path="$LLD" -I "$ROOT/native" -std=c++17 -Wl,--strip-all -nostdlib++ \
    -Wl,--pack-dyn-relocs=none -o "$ROOT/zygisk/$abi.so" "$ROOT/native/zygisk.cpp" \
    "$SYSROOT/usr/lib/arm-linux-androideabi/libc++_static.a" \
    "$SYSROOT/usr/lib/arm-linux-androideabi/libc++abi.a" \
    -L"$BUILD/fakelibs" -llog -ldl
}

build_arm64
build_arm

# ---- integrity ----
python3 - "$ROOT" <<'PY'
import hashlib, os, sys
root = sys.argv[1]
files = [
    'SfHook.dex.enc', 'WebUiServer.dex.enc', 'WebUiBootstrap.dex',
    'zygisk/arm64-v8a.so', 'zygisk/armeabi-v7a.so',
    'lib/arm64-v8a/libsfhook_core.so', 'lib/armeabi-v7a/libsfhook_core.so',
    'lib/arm64-v8a/liblsplant.so', 'lib/armeabi-v7a/liblsplant.so',
    'lib/arm64-v8a/libsfhook_lsplant.so', 'lib/armeabi-v7a/libsfhook_lsplant.so',
    'RelayMain.dex.enc', 'RelayBootstrap.dex', 'ManifestTool.dex',
    'common.sh', 'post-fs-data.sh', 'service.sh', 'relay_ctl.sh', 'uninstall.sh'
]
lines = []
for f in files:
    p = os.path.join(root, f)
    if os.path.exists(p):
        h = hashlib.sha256(open(p, 'rb').read()).hexdigest()
        lines.append(f"{h}  {f}\n")
open(os.path.join(root, 'integrity.sha256'), 'w').writelines(lines)
PY

# ---- package ----
python3 - "$ROOT" "$OUT/sfhook_zygisk-${VERSION}.zip" <<'PY'
import os, sys, zipfile, stat
root, out = sys.argv[1], sys.argv[2]
skip_dirs = {'.git', 'build', 'tools', 'java', 'native', '__pycache__'}
skip_files = {'.gitignore', 'hook.src.js', 'test-inject.js'}
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED, compresslevel=1) as z:
    for base, dirs, files in os.walk(root):
        dirs[:] = sorted(d for d in dirs if d not in skip_dirs)
        for name in sorted(files):
            if name in skip_files:
                continue
            path = os.path.join(base, name)
            arc = os.path.relpath(path, root).replace(os.sep, '/')
            if arc == 'zygisknext/bin/zygiskd':
                continue
            st = os.stat(path)
            zi = zipfile.ZipInfo(arc, (1980, 1, 1, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = (stat.S_IFREG | (st.st_mode & 0o777)) << 16
            zi.create_system = 3
            with open(path, 'rb') as f:
                z.writestr(zi, f.read())
print(out)
PY

GH_BRANCH="${GH_BRANCH:-sfhook-zygisk}"
UPDATE_CHANGELOG="${UPDATE_CHANGELOG:-新增 WebUI 模块自更新（检查更新、下载校验、安装、重启）；其他修复与优化}"
python3 - "$ROOT/../update.json" "$OUT/sfhook_zygisk-${VERSION}.zip" "$VERSION" "$GH_BRANCH" "$UPDATE_CHANGELOG" <<'PYMANIFEST'
import hashlib, json, os, sys
out_path, zip_path, version, branch, changelog = sys.argv[1:6]
root = os.path.dirname(os.path.abspath(os.path.join(zip_path, '..')))
prop = open(os.path.join(root, 'sfhook-zygisk', 'module.prop'), encoding='utf-8').read()
vc = 0
for line in prop.splitlines():
    if line.startswith('versionCode='):
        try: vc = int(line.split('=', 1)[1].strip())
        except ValueError: pass
data = open(zip_path, 'rb').read()
blob_sha = hashlib.sha1(b'blob %d\0' % len(data) + data).hexdigest()
manifest = {
    'version': version,
    'versionCode': vc,
    'zip': 'https://gitee.com/xhr-git/release/raw/%s/dist/%s' % (branch, os.path.basename(zip_path)),
    'zip_mirror': 'https://raw.gitcode.com/xuhairui/release-repo/blobs/%s/dist/%s' % (blob_sha, os.path.basename(zip_path)),
    'sha256': hashlib.sha256(data).hexdigest(),
    'changelog': changelog,
}
with open(out_path, 'w', encoding='utf-8') as f:
    json.dump(manifest, f, ensure_ascii=False, indent=2)
    f.write('\n')
print('update.json ->', out_path)
PYMANIFEST

node --check "$ROOT/webroot/app.js"
for s in "$ROOT"/*.sh; do sh -n "$s"; done
ls -lh "$OUT/sfhook_zygisk-${VERSION}.zip"
