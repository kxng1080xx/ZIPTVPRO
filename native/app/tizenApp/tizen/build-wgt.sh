#!/usr/bin/env bash
# The Samsung TV app. Usage:
#   bash tizen/build-wgt.sh                              builds build/tizen/ZIPTV-Pro-<version>-unsigned.wgt
#   bash tizen/build-wgt.sh <certificate profile> [TV IP]  signs it, and installs and starts it on the TV
# Signing and installing need Tizen Studio (TIZEN_STUDIO, default D:/tizen-studio) with the Samsung Certificate
# extension; the TV needs Developer Mode on with this PC's IP.
set -e
cd "$(dirname "$0")/.."
version=$(sed -n 's/^ziptv.version=//p' ../gradle.properties | tr -d '\r')
(cd .. && ./gradlew -q :tizenApp:wasmJsBrowserDistribution)
out=build/tizen; rm -rf "$out"; mkdir -p "$out/app"
cp -r build/dist/wasmJs/productionExecutable/. "$out/app"
find "$out/app" -name '*.map' -delete
cp ../../../public/landing/logo-512.png "$out/app/icon.png"
sed "s/version=\"VERSION\"/version=\"$version\"/" tizen/config.xml > "$out/app/config.xml"
if [ -z "$1" ]; then
  (cd "$out/app" && /c/Windows/System32/tar.exe --format zip -cf "../ZIPTV-Pro-$version-unsigned.wgt" -- *)
  exit
fi
out=$(cygpath -m "$PWD/$out") # tizen.bat runs in its own folder
T="${TIZEN_STUDIO:-D:/tizen-studio}/tools"
"$T/ide/bin/tizen.bat" package -t wgt -s "$1" -o "$out" -- "$out/app"
mv "$out/ZIPTV Pro.wgt" "$out/ZIPTV-Pro-$version.wgt" # the TV refuses a file name with a space
[ -z "$2" ] && exit
"$T/sdb" connect "$2"
"$T/ide/bin/tizen.bat" install -n "ZIPTV-Pro-$version.wgt" -s "$2:26101" -- "$out"
"$T/ide/bin/tizen.bat" run -p ZipTVPro10.app -s "$2:26101"
