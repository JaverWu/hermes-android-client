#!/bin/bash
# Run after assembling the unsigned release. Passwords are read from a local file by apksigner.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"
test -r "$ANDROID_HOME/platforms/android-36/android.jar"
export PATH="$ANDROID_HOME/build-tools/35.0.0:$PATH"
stage=tools/migration/staging
target=app/build/distribution
mkdir -p "$target"
sign_hermes_apk() {
    apksigner sign --ks "$HERMES_KEYSTORE" --ks-key-alias "$HERMES_ALIAS" \
      --ks-pass "file:$HERMES_PASSWORD_FILE" --v4-signing-enabled false --out "$2" "$1"
    apksigner verify --verbose "$2"
}
for manifest in AndroidManifest Android10; do
    case "$manifest" in AndroidManifest) name=local-transfer ;; Android10) name=compat-transfer ;; esac
    aapt2 link -I "$ANDROID_HOME/platforms/android-36/android.jar" --manifest "$stage/$manifest.xml" -o "$target/$name-unsigned.apk"
    sign_hermes_apk "$target/$name-unsigned.apk" "$stage/$name.apk"
done
sign_hermes_apk app/build/outputs/apk/release/app-release-unsigned.apk "$target/release.apk"
python3 tools/migration/pack-install.py "$target/Hermes" "$target/release.apk"
echo "$target/Hermes"
