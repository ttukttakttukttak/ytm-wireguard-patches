#!/usr/bin/env bash
set -euo pipefail

# Builds an all-in-one YouTube Music WireGuard + KeepPlaying .mpp bundle
# from an official MorpheApp/morphe-patches tag (default: v2.8.0).
#
# Usage:
#   ./scripts/build-allinone.sh [MORPHE_TAG] [BUNDLE_NAME] [OUTPUT_VERSION]
# Example:
#   ./scripts/build-allinone.sh v2.8.0 "YTM WireGuard Patches" "2.8.0"

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MORPHE_TAG="${1:-v2.8.0}"
BUNDLE_NAME="${2:-YTM WireGuard Patches}"
OUTPUT_VERSION="${3:-}"
WORK_DIR="${WORK_DIR:-$ROOT_DIR/work}"
DIST_DIR="$ROOT_DIR/dist"

echo "==> Building all-in-one bundle (base=$MORPHE_TAG, name=$BUNDLE_NAME)"

# 1. Test and cross-compile Go userspace WireGuard proxy for all 4 Android ABIs
pushd "$ROOT_DIR/native-wgproxy" >/dev/null
go test -v ./...
bash ./build-android.sh "$ROOT_DIR/patches/src/main/resources/wgproxy"
popd >/dev/null

# 2. Clone official MorpheApp/morphe-patches at MORPHE_TAG
rm -rf "$WORK_DIR/morphe-patches"
mkdir -p "$WORK_DIR" "$DIST_DIR"
git clone --depth 1 --branch "$MORPHE_TAG" \
  https://github.com/MorpheApp/morphe-patches.git "$WORK_DIR/morphe-patches"

MP_DIR="$WORK_DIR/morphe-patches"

# Check if upstream settings.gradle.kts still requires GitHub Packages (legacy < v2.8.0).
if ! grep -q "maven\.pkg\.github\.com/MorpheApp/registry" "$MP_DIR/settings.gradle.kts"; then
  echo "==> Upstream uses Maven Central / Gradle Plugin Portal; removing stale local sibling clones..."
  rm -rf "$WORK_DIR/morphe-patcher" "$WORK_DIR/morphe-patches-library"
elif [[ -z "${GITHUB_TOKEN:-}" && -z "${GPR_KEY:-}" ]]; then
  echo "==> Legacy GitHub Packages detected and no GITHUB_TOKEN set; cloning Morphe public dependencies for local composite build..."
  for repo in morphe-patches-gradle-plugin morphe-patcher morphe-patches-library quackjs-java; do
    if [[ ! -d "$WORK_DIR/$repo" ]]; then
      git clone --depth 1 "https://github.com/MorpheApp/$repo.git" "$WORK_DIR/$repo"
    fi
  done

  # Disable GPG signing for local mavenLocal publishing
  python3 - "$WORK_DIR" <<'PY'
import pathlib, re, sys
work = pathlib.Path(sys.argv[1])
for name in ("morphe-patches-gradle-plugin", "morphe-patcher"):
    f = work / name / "build.gradle.kts"
    txt = f.read_text(encoding="utf-8")
    txt = re.sub(r"signing\s*\{[^}]*\}", "signing { isRequired = false }", txt, flags=re.S)
    f.write_text(txt, encoding="utf-8")

for rel in (
    "morphe-patches/settings.gradle.kts",
    "morphe-patches-library/settings.gradle.kts",
    "morphe-patcher/build.gradle.kts",
    "morphe-patches-gradle-plugin/src/main/kotlin/app/morphe/patches/gradle/SettingsPlugin.kt",
):
    f = work / rel
    if not f.exists():
        continue
    txt = f.read_text(encoding="utf-8")
    txt = re.sub(
        r'maven\s*\{[^{}]*maven\.pkg\.github\.com/MorpheApp/registry[^{}]*credentials\s*\{[^{}]*\}[^{}]*\}',
        '',
        txt,
        flags=re.S,
    )
    f.write_text(txt, encoding="utf-8")
PY

  (cd "$WORK_DIR/morphe-patches-gradle-plugin" && chmod +x gradlew && ./gradlew publishToMavenLocal --no-daemon)
  (cd "$WORK_DIR/morphe-patcher" && chmod +x gradlew && ./gradlew publishToMavenLocal --no-daemon)
  (cd "$WORK_DIR/morphe-patches-library" && chmod +x gradlew && ./gradlew publishToMavenLocal --no-daemon)
  (cd "$WORK_DIR/quackjs-java" && chmod +x gradlew && ./gradlew :core:publishToMavenLocal --no-daemon)
  # Remove morphe-patches-library clone after publishing to mavenLocal to avoid AGP composite build mismatch
  rm -rf "$WORK_DIR/morphe-patches-library"

  # Fetch prebuilt libass-jni .aar + .pom from public GitHub Releases if declared in libs.versions.toml
  if [[ -f "$MP_DIR/gradle/libs.versions.toml" ]]; then
    LIBASS_VER="$(sed -nE 's/^[[:space:]]*libass-jni[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' "$MP_DIR/gradle/libs.versions.toml" | head -n1)"
    if [[ -n "$LIBASS_VER" ]]; then
      M2_DIR="$HOME/.m2/repository/app/morphe/libass-jni/$LIBASS_VER"
      mkdir -p "$M2_DIR"
      if [[ ! -f "$M2_DIR/libass-jni-$LIBASS_VER.aar" || ! -f "$M2_DIR/libass-jni-$LIBASS_VER.pom" ]]; then
        echo "==> Downloading app.morphe:libass-jni:$LIBASS_VER into local Maven repository..."
        curl -fsSL "https://github.com/MorpheApp/libass-jni/releases/download/v${LIBASS_VER}/libass-jni-${LIBASS_VER}.aar" -o "$M2_DIR/libass-jni-${LIBASS_VER}.aar"
        curl -fsSL "https://github.com/MorpheApp/libass-jni/releases/download/v${LIBASS_VER}/libass-jni-${LIBASS_VER}.pom" -o "$M2_DIR/libass-jni-${LIBASS_VER}.pom"
      fi
    fi
  fi
fi

# 3. Overlay WireGuard extension into morphe-patches/extensions/wireguard
EXT_DST="$MP_DIR/extensions/wireguard"
mkdir -p "$EXT_DST/src/main/java/app/ytmwg/extension/ui"
cp -f "$ROOT_DIR/extensions/wireguard/src/main/AndroidManifest.xml" "$EXT_DST/src/main/AndroidManifest.xml"
cp -f "$ROOT_DIR/extensions/wireguard/src/main/java/app/ytmwg/extension/"*.java "$EXT_DST/src/main/java/app/ytmwg/extension/"
cp -f "$ROOT_DIR/extensions/wireguard/src/main/java/app/ytmwg/extension/ui/"*.java "$EXT_DST/src/main/java/app/ytmwg/extension/ui/"

cat > "$EXT_DST/build.gradle.kts" <<'EOF'
import com.android.build.api.dsl.ApplicationExtension

extension {
    name = "extensions/wireguard.mpe"
}

dependencies {
    compileOnly(project(":extensions:shared-youtube:stub"))
}

configure<ApplicationExtension> {
    namespace = "app.ytmwg.extension"
    defaultConfig {
        minSdk = 26
    }
}
EOF

# Keep app.ytmwg.** classes in R8
if ! grep -q "app\.ytmwg\.\*\*" "$MP_DIR/extensions/proguard-rules.pro"; then
  cat >> "$MP_DIR/extensions/proguard-rules.pro" <<'EOF'

-keep class app.ytmwg.** {
  *;
}
EOF
fi

# 4. Copy native wgproxy binaries into morphe-patches resources
rm -rf "$MP_DIR/patches/src/main/resources/wgproxy"
cp -r "$ROOT_DIR/patches/src/main/resources/wgproxy" "$MP_DIR/patches/src/main/resources/wgproxy"

# 5. Generate integrated Kotlin patches inside app.morphe.patches.music.misc.wireguard
PATCH_DST="$MP_DIR/patches/src/main/kotlin/app/morphe/patches/music/misc/wireguard"
mkdir -p "$PATCH_DST"
cp -f "$ROOT_DIR/scripts/overlay/"*.kt "$PATCH_DST/"

# 5b. Keep the original YouTube Music icon as the default in Custom branding
BRANDING_FILE="$MP_DIR/patches/src/main/kotlin/app/morphe/patches/shared/layout/branding/BaseCustomBrandingPatch.kt"
if [[ -f "$BRANDING_FILE" ]]; then
  python3 - "$BRANDING_FILE" <<'PY'
import pathlib, sys
f = pathlib.Path(sys.argv[1])
txt = f.read_text(encoding="utf-8")
old = 'private const val DEFAULT_ICON_STYLE_NAME = "black"'
new = 'private const val DEFAULT_ICON_STYLE_NAME = ORIGINAL_USER_ICON_STYLE_NAME'
if old in txt:
    f.write_text(txt.replace(old, new, 1), encoding="utf-8")
    print("Set default branding icon to ORIGINAL_USER_ICON_STYLE_NAME")
PY
fi

# 6. Build the all-in-one Android .mpp bundle
pushd "$MP_DIR" >/dev/null
chmod +x gradlew
./gradlew :patches:buildAndroid "-PpatchesName=$BUNDLE_NAME" --no-daemon
popd >/dev/null

# 7. Copy output .mpp to dist/ and write SHA256SUMS.txt
VERSION_RAW="$(grep -E '^version\s*=' "$MP_DIR/gradle.properties" | head -n1 | cut -d'=' -f2 | tr -d '[:space:]')"
FINAL_VERSION="${OUTPUT_VERSION:-$VERSION_RAW}"
BUILT_MPP="$MP_DIR/patches/build/libs/patches-${VERSION_RAW}.mpp"
OUT_MPP="$DIST_DIR/ytm-wireguard-allinone-${FINAL_VERSION}.mpp"
cp -f "$BUILT_MPP" "$OUT_MPP"

# Verify critical entries exist inside the built .mpp
for expected in \
  "classes.dex" \
  "extensions/wireguard.mpe" \
  "wgproxy/arm64-v8a/libwgproxy.so" \
  "wgproxy/armeabi-v7a/libwgproxy.so" \
  "wgproxy/x86_64/libwgproxy.so" \
  "wgproxy/x86/libwgproxy.so"; do
  if ! jar tf "$OUT_MPP" | grep -qx "$expected"; then
    echo "ERROR: Missing expected entry '$expected' in $OUT_MPP" >&2
    exit 1
  fi
done

(cd "$DIST_DIR" && sha256sum "$(basename "$OUT_MPP")" > SHA256SUMS.txt)
echo "==> Done: $OUT_MPP"
cat "$DIST_DIR/SHA256SUMS.txt"
