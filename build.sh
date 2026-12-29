#!/usr/bin/env bash
# [MAHI68] build.sh — build android/flex ANON Flex APK (LSPosed legacy Xposed API)
# host: aarch64 linux, openjdk 17, /tmp/opencode/androidsdk toolchain
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK_TOOLS:-/tmp/opencode/androidsdk}"
JAVA="${JAVA:-java}"
AAPT2="${AAPT2:-$SDK/aapt2.arm64}"
ZIPALIGN="${ZIPALIGN:-$SDK/zipalign.arm64}"
APKSIGNER_JAR="${APKSIGNER_JAR:-$SDK/apksigner.jar}"
ECJ_JAR="${ECJ_JAR:-$SDK/ecj.jar}"
R8_JAR="${R8_JAR:-$SDK/r8.jar}"
ANDROID_JAR="${ANDROID_JAR:-$SDK/android.jar}"
OUT="$ROOT/build"
APK="${1:-$ROOT/anon-flex.apk}"
KS="${ANON_FLEX_KS:-$HOME/.anon_flex_sign.keystore}"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/stubs" "$OUT/dex" "$OUT/gen" "$ROOT/assets"
printf 'com.anon.flex.FlexEntry\n' > "$ROOT/assets/xposed_init"

python3 "$ROOT/gen_uiassets.py" "$ROOT/ui" "$ROOT/src/com/anon/flex/UiAssets.java"

# ---- fontes das ações nativas do Flex (painel "código" do editor de mods) ----
mkdir -p "$ROOT/assets/src"
cp "$ROOT/src/com/anon/flex/GlassBar.java" "$ROOT/assets/src/GlassBar.java"
cp "$ROOT/src/com/anon/flex/Cloak.java" "$ROOT/assets/src/Cloak.java"

# ---- embedded anon-ksu runtime (APK-only: payload + suite webroot) ----
MODROOT="$(cd "$ROOT/../.." && pwd)"
rm -rf "$ROOT/assets/webroot" "$ROOT/assets/anon-payload.zip"
mkdir -p "$ROOT/assets/webroot"
cp "$MODROOT/webroot/index.html" "$MODROOT/webroot/app.js" "$MODROOT/webroot/style.css" "$ROOT/assets/webroot/"
python3 - "$ROOT/assets/webroot" <<'PYPATCH'
import os, sys
d = sys.argv[1]
for fn in ("index.html", "app.js"):
    p = os.path.join(d, fn)
    s = open(p, encoding="utf-8").read().replace("/data/adb/modules/anon_phone", "/data/adb/anon_phone")
    if fn == "index.html":
        shim = """<script>
(function () {
  if (!window.AnonNative) return;
  window.ksu = {
    exec: function (cmd, opts, cb) {
      try {
        var o = (typeof opts === "string") ? opts : JSON.stringify(opts || {});
        window.AnonNative.exec(String(cmd), o, String(cb));
      } catch (e) { try { window[cb](-1, "", String(e)); } catch (e2) {} }
    },
    toast: function (msg) { try { window.AnonNative.toast(String(msg)); } catch (e) {} }
  };
})();
</script>
<script src="app.js"></script>"""
        assert '<script src="app.js"></script>' in s
        s = s.replace('<script src="app.js"></script>', shim, 1)
    open(p, "w", encoding="utf-8").write(s)
print("webroot patched for APK runtime")
PYPATCH
# no embedded runtime: o módulo KernelSU anon_phone é a única cópia do código.
# o APK só carrega a UI/webui e linka /data/adb/anon_phone -> /data/adb/modules/anon_phone.

# chave de "mod re-sign" do ApkWork: identidade separada da assinatura do app (pode ficar no APK)
if [ ! -f "$ROOT/assets/mod-sign.p12" ]; then
  keytool -genkeypair -keystore "$ROOT/assets/mod-sign.p12" -storetype PKCS12 -storepass anonmodsign -keypass anonmodsign \
    -alias anonmod -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=ANON Mod ReSign, O=ANON, C=BR" >/dev/null 2>&1
fi

# compile-time Xposed stubs (never packaged: LSPosed provides the real API)
find "$ROOT/stubs" -name '*.java' > "$OUT/stubs.list"
$JAVA -jar "$ECJ_JAR" -source 1.8 -target 1.8 -nowarn -proc:none \
  -bootclasspath "$ANDROID_JAR" -cp "$ANDROID_JAR" \
  -d "$OUT/stubs" @"$OUT/stubs.list"

# module sources
find "$ROOT/src" -name '*.java' > "$OUT/src.list"
$JAVA -jar "$ECJ_JAR" -source 1.8 -target 1.8 -nowarn -proc:none \
  -bootclasspath "$ANDROID_JAR" -cp "$ANDROID_JAR:$OUT/stubs:$SDK/apksigner.jar:$SDK/rhino.jar" \
  -d "$OUT/classes" @"$OUT/src.list"

# dex module classes only
find "$OUT/classes" -name '*.class' > "$OUT/classes.list"
$JAVA -cp "$R8_JAR" com.android.tools.r8.D8 --release --min-api 26 \
  --lib "$ANDROID_JAR" --output "$OUT/dex" @"$OUT/classes.list" "$SDK/apksigner.jar" "$SDK/rhino.jar"

# InstaGlass portado: dex original como classes2.dex (motor glass:iglass)
if [ -f "$ROOT/libs/iglass-classes.dex" ]; then
  cp "$ROOT/libs/iglass-classes.dex" "$OUT/dex/classes2.dex"
fi

# resources + manifest + assets
$AAPT2 compile --dir "$ROOT/res" -o "$OUT/res.zip"
$AAPT2 link -o "$OUT/base.apk" -I "$ANDROID_JAR" --manifest "$ROOT/AndroidManifest.xml" \
  -R "$OUT/res.zip" -A "$ROOT/assets" --java "$OUT/gen" --auto-add-overlay

# add dex
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && for d in classes*.dex; do zip -q -j "$OUT/unsigned.apk" "$d"; done)
(cd "$OUT" && zip -q -d unsigned.apk 'META-INF/*' 2>/dev/null || true)
rm -f "$OUT/unsigned.apk.orig" "$OUT/aligned.apk.orig"

# align + sign
$ZIPALIGN -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
# assinatura do app: keystore fica FORA do repo/APK, senha em arquivo 600 (KEYPASS=...)
if [ ! -f "$KS" ]; then
  echo "ERRO: keystore de assinatura ausente: $KS (nunca embarcar no APK/repo)" >&2; exit 1
fi
KP="${ANON_FLEX_KEYPASS:-$(sed -n 's/^KEYPASS=//p' "$HOME/.anon_flex_sign.env" 2>/dev/null)}"
if [ -z "${KP:-}" ]; then echo "ERRO: KEYPASS nao definido ($HOME/.anon_flex_sign.env ou ANON_FLEX_KEYPASS)" >&2; exit 1; fi
export ANONFLEX_KS_PASS="$KP"
$JAVA -jar "$APKSIGNER_JAR" sign --ks "$KS" --ks-pass env:ANONFLEX_KS_PASS --key-pass env:ANONFLEX_KS_PASS \
  --min-sdk-version 28 --out "$APK" "$OUT/aligned.apk"
unset ANONFLEX_KS_PASS
$JAVA -jar "$APKSIGNER_JAR" verify --verbose "$APK" | head -6
echo "apk: $APK ($(stat -c%s "$APK") bytes)"
$AAPT2 dump badging "$APK" | head -8
