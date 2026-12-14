#!/bin/bash
set -euo pipefail

# Build real KMP ComposeApp iOS Simulator .app and/or physical iPhone .ipa on macOS.
# Usage:
#   bash scripts/ios/build-kmp-ios.sh --simulator   # Build & sign Simulator .app
#   bash scripts/ios/build-kmp-ios.sh --ipa         # Build Release arm64 .ipa
#   bash scripts/ios/build-kmp-ios.sh --all         # Build both (default)

MODE="${1:---all}"
ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT_DIR"

VERSION="${SIMPMUSIC_VERSION:-$(grep -E '^version-name\s*=' gradle/libs.versions.toml | head -1 | sed -E 's/.*"([^"]+)".*/\1/')}"

# Ensure JDK 21 is active
if [ -d "/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home" ]; then
  export JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
  export PATH="$JAVA_HOME/bin:$PATH"
elif /usr/libexec/java_home -v 21 >/dev/null 2>&1; then
  export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
  export PATH="$JAVA_HOME/bin:$PATH"
fi

if ! xcodebuild -version >/dev/null 2>&1; then
  echo "ERROR: Full Xcode is required to compile iOS frameworks and packages." >&2
  echo "Install Xcode from the Mac App Store, then run:" >&2
  echo "  sudo xcode-select -s /Applications/Xcode.app/Contents/Developer" >&2
  echo "  sudo xcodebuild -license accept" >&2
  exit 1
fi

build_icon_assets() {
  local platform="$1"
  local min_ver="$2"
  local out_dir="$3"
  local icon_src="composeApp/icon/circle_app_icon.png"
  mkdir -p "$out_dir"
  if [ ! -f "$icon_src" ]; then return; fi
  mkdir -p build/ios-icon/Assets.xcassets/AppIcon.appiconset
  sips -z 1024 1024 "$icon_src" --out build/ios-icon/Assets.xcassets/AppIcon.appiconset/icon-1024.png >/dev/null
  sips -z 180 180 "$icon_src" --out build/ios-icon/Assets.xcassets/AppIcon.appiconset/icon-180.png >/dev/null
  sips -z 120 120 "$icon_src" --out build/ios-icon/Assets.xcassets/AppIcon.appiconset/icon-120.png >/dev/null
  cat > build/ios-icon/Assets.xcassets/AppIcon.appiconset/Contents.json << 'EOF'
{
  "images": [
    {"filename": "icon-120.png", "idiom": "iphone", "scale": "2x", "size": "60x60"},
    {"filename": "icon-180.png", "idiom": "iphone", "scale": "3x", "size": "60x60"},
    {"filename": "icon-1024.png", "idiom": "ios-marketing", "scale": "1x", "size": "1024x1024"}
  ],
  "info": {"author": "xcode", "version": 1}
}
EOF
  xcrun actool build/ios-icon/Assets.xcassets --compile "$out_dir" \
    --platform "$platform" --minimum-deployment-target "$min_ver" \
    --app-icon AppIcon --output-partial-info-plist "$out_dir/partial.plist" >/dev/null || true
}

build_simulator() {
  echo "=== [Simulator] Compiling ComposeApp.framework (iosSimulatorArm64 Debug) & Resources ==="
  ./gradlew :composeApp:linkDebugFrameworkIosSimulatorArm64 :composeApp:iosSimulatorArm64AggregateResources --no-daemon --no-configuration-cache \
    -Pkotlin.native.cacheKind=none \
    -Dorg.gradle.jvmargs="-Xmx5g -XX:MaxMetaspaceSize=1g" \
    -Pkotlin.native.jvmArgs="-Xmx5g" \
    --max-workers=2 \
    --console=plain

  local sim_fw="composeApp/build/bin/iosSimulatorArm64/debugFramework"
  local sim_sdk
  sim_sdk="$(xcrun --sdk iphonesimulator --show-sdk-path)"
  local app_dir="build/kmp-sim/SimpMusic.app"
  rm -rf "$app_dir"
  mkdir -p "$app_dir"

  build_icon_assets "iphonesimulator" "17.0" "build/ios-icon-sim"

  echo "=== [Simulator] Linking SimpMusic.app ==="
  xcrun --sdk iphonesimulator swiftc -parse-as-library \
    -sdk "$sim_sdk" \
    -target "arm64-apple-ios17.0-simulator" \
    -F "$sim_fw" \
    -framework ComposeApp \
    -framework AVFoundation -framework AVFAudio -framework MediaPlayer \
    -framework MediaToolbox -framework AudioToolbox -framework WebKit \
    -framework Metal -framework CoreMedia -framework QuartzCore -framework UIKit \
    -Xlinker -dead_strip -Xlinker -lsqlite3 -Xlinker -lc++ \
    -Xlinker -rpath -Xlinker @executable_path/Frameworks \
    iosApp/KmpHost/SimpMusicKmpApp.swift \
    -o "$app_dir/SimpMusic"

  cp iosApp/Info.plist "$app_dir/Info.plist"
  if [ -f build/ios-icon-sim/Assets.car ]; then
    cp build/ios-icon-sim/Assets.car "$app_dir/"
    cp build/ios-icon-sim/AppIcon*.png "$app_dir/" 2>/dev/null || true
    /usr/libexec/PlistBuddy -c "Merge build/ios-icon-sim/partial.plist" "$app_dir/Info.plist" 2>/dev/null || true
  fi
  mkdir -p "$app_dir/compose-resources"
  cp -R composeApp/build/kotlin-multiplatform-resources/aggregated-resources/iosSimulatorArm64/composeResources "$app_dir/compose-resources/"
  codesign --force --sign - "$app_dir"
  echo "Built Simulator app: $app_dir"
}

build_ipa() {
  echo "=== [iPhone Release] Compiling ComposeApp.framework (iosArm64 Release) & Resources ==="
  ./gradlew :composeApp:linkReleaseFrameworkIosArm64 :composeApp:iosArm64AggregateResources --no-daemon --no-configuration-cache \
    -Pkotlin.native.cacheKind=none \
    -Dorg.gradle.jvmargs="-Xmx8g -XX:MaxMetaspaceSize=1g" \
    -Pkotlin.native.jvmArgs="-Xmx8g" \
    --max-workers=2 \
    --console=plain

  local dev_fw="composeApp/build/bin/iosArm64/releaseFramework"
  local ios_sdk
  ios_sdk="$(xcrun --sdk iphoneos --show-sdk-path)"
  local payload_dir="build/ios/Payload"
  local app_dir="$payload_dir/SimpMusic.app"
  rm -rf build/ios/Payload
  mkdir -p "$app_dir" build/release-assets

  build_icon_assets "iphoneos" "16.0" "build/ios-icon-dev"

  echo "=== [iPhone Release] Linking arm64 SimpMusic.app ==="
  xcrun --sdk iphoneos swiftc -parse-as-library -O \
    -sdk "$ios_sdk" \
    -target "arm64-apple-ios16.0" \
    -F "$dev_fw" \
    -framework ComposeApp \
    -framework AVFoundation -framework AVFAudio -framework MediaPlayer \
    -framework MediaToolbox -framework AudioToolbox -framework WebKit \
    -framework Metal -framework CoreMedia -framework QuartzCore -framework UIKit \
    -Xlinker -dead_strip -Xlinker -lsqlite3 -Xlinker -lc++ \
    -Xlinker -rpath -Xlinker @executable_path/Frameworks \
    iosApp/KmpHost/SimpMusicKmpApp.swift \
    -o "$app_dir/SimpMusic"

  cp iosApp/Info-Device.plist "$app_dir/Info.plist"
  if [ -f build/ios-icon-dev/Assets.car ]; then
    cp build/ios-icon-dev/Assets.car "$app_dir/"
    cp build/ios-icon-dev/AppIcon*.png "$app_dir/" 2>/dev/null || true
    /usr/libexec/PlistBuddy -c "Merge build/ios-icon-dev/partial.plist" "$app_dir/Info.plist" 2>/dev/null || true
  fi
  mkdir -p "$app_dir/compose-resources"
  cp -R composeApp/build/kotlin-multiplatform-resources/aggregated-resources/iosArm64/composeResources "$app_dir/compose-resources/"
  codesign --force --sign - --entitlements iosApp/Entitlements.plist "$app_dir"

  local ipa_path="$ROOT_DIR/build/release-assets/SimpMusic-HeyJarvis-v${VERSION}-ios.ipa"
  rm -f "$ipa_path"
  (cd build/ios && zip -qry "$ipa_path" Payload)
  echo "Built iPhone Release IPA: $ipa_path ($(du -h "$ipa_path" | cut -f1))"
}

case "$MODE" in
  --simulator) build_simulator ;;
  --ipa) build_ipa ;;
  --all) build_simulator && build_ipa ;;
  *) echo "Unknown mode: $MODE (use --simulator, --ipa, or --all)" >&2; exit 1 ;;
esac
