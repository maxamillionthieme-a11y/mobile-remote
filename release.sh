#!/usr/bin/env bash
# Ships a new version of Mobile Remote (maintainer only).
#
#   1. Bump versionCode / versionName in android/app/build.gradle.kts.
#   2. ./release.sh "First change" "Second change"      (one line per change: the app's update banner lists them)
#
# It builds the signed APK and the PC's video helper, copies them and the Linux scripts to the download
# site (maxt-apps.vercel.app), writes the site's version.json (installed apps check it for updates), commits and
# pushes the site (Vercel redeploys), then tags this repo and makes a GitHub release with the APK.
#
#   --no-push   do everything locally, push and publish nothing
set -euo pipefail
cd "$(dirname "$0")"

PUSH=1
NOTES=()
for a in "$@"; do
  case "$a" in
    --no-push) PUSH=0 ;;
    *) NOTES+=("$a") ;;
  esac
done
[ ${#NOTES[@]} -gt 0 ] || { echo "Say what's new: ./release.sh \"First change\" \"Second change\"" >&2; exit 1; }

SITE="${MAXT_SITE:-$HOME/Projects/Websites/max-t/maxt-music-site}"
export MOBILEREMOTE_KEYSTORE="${MOBILEREMOTE_KEYSTORE:-$HOME/Projects/Apps/MaxTMusic/keystore.properties}"
export JAVA_HOME="${JAVA_HOME:-$HOME/.local/share/mise/installs/java/temurin-17}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$HOME/Projects/Apps/AndroidDev/gradle-home}"
SDK=$(grep -E '^sdk.dir=' android/local.properties | cut -d= -f2)
BASE_URL="https://maxt-apps.vercel.app/mobile-remote"
OUT="$SITE/site/mobile-remote"

[ -f "$MOBILEREMOTE_KEYSTORE" ] || { echo "No signing key at $MOBILEREMOTE_KEYSTORE" >&2; exit 1; }
BLOOD=$(command -v blood || echo "$HOME/.blood/bin/blood")
[ -x "$BLOOD" ] || { echo "Blood is needed to build the video helper: https://github.com/anomalyco/blood" >&2; exit 1; }
[ -d "$SITE/.git" ] || { echo "Download site repo not found at $SITE" >&2; exit 1; }

gradle_file=android/app/build.gradle.kts
CODE=$(grep -oP 'versionCode = \K\d+' "$gradle_file")
NAME=$(grep -oP 'versionName = "\K[^"]+' "$gradle_file")
echo "Releasing Mobile Remote $NAME ($CODE)"

# The PC script reports the same version.
sed -i "s/^VERSION=\".*\"/VERSION=\"$NAME\"/" linux/mobileremote

# Never run the real-PC tests here (MR_SHUTDOWN_TEST really shuts the PC down).
(cd android && env -u MR_SHUTDOWN_TEST -u MR_PAIR_URL -u MR_HOST ./gradlew --console=plain -q testDebugUnitTest assembleRelease)
APK=android/app/build/outputs/apk/release/app-release.apk

# Must be signed with the release key, not the debug key, or installed copies can't update.
signer=$("$SDK"/build-tools/35.0.0/apksigner verify --print-certs "$APK" | grep -m1 'certificate DN')
case "$signer" in *"Android Debug"*) echo "APK is debug-signed; stopping." >&2; exit 1 ;; esac
echo "Signed: ${signer#*: }"

# The PC's video helper. "generic" makes it run on any 64-bit Intel or AMD processor (Blood's default needs AVX2).
# The PC script only accepts the file with this checksum.
VIDEO="$PWD/linux/video/build/mobileremote-video"
mkdir -p "$(dirname "$VIDEO")"
(cd linux/video && "$BLOOD" test && BLOOD_CPU=generic "$BLOOD" build --opt 1 -o "$VIDEO")
sed -i "s/^VIDEO_SHA256=\".*\"/VIDEO_SHA256=\"$(sha256sum "$VIDEO" | cut -d' ' -f1)\"/" linux/mobileremote

mkdir -p "$OUT"
install -m 755 "$VIDEO" "$OUT/mobileremote-video"
cp "$APK" "$OUT/MobileRemote.apk"
install -m 755 linux/mobileremote "$OUT/mobileremote"
install -m 755 linux/install.sh "$OUT/install.sh"
SIZE=$(stat -c %s "$OUT/MobileRemote.apk")
notes=$(printf '%s\n' "${NOTES[@]}")
jq -n --argjson code "$CODE" --arg name "$NAME" --arg apk "$BASE_URL/MobileRemote.apk" --argjson size "$SIZE" --arg notes "${notes%$'\n'}" \
  '{versionCode: $code, versionName: $name, apk: $apk, size: $size, notes: $notes}' >"$OUT/version.json"

# Download headers for the APK, and no stale caching of the scripts (added once).
if ! jq -e '.headers[] | select(.source == "/mobile-remote/MobileRemote.apk")' "$SITE/vercel.json" >/dev/null; then
  tmp=$(mktemp)
  jq --indent 2 '.headers += [
    {source: "/mobile-remote/MobileRemote.apk", headers: [
      {key: "Content-Type", value: "application/vnd.android.package-archive"},
      {key: "Content-Disposition", value: "attachment; filename=\"MobileRemote.apk\""},
      {key: "Cache-Control", value: "public, max-age=0, must-revalidate"}]},
    {source: "/mobile-remote/(install.sh|mobileremote)", headers: [
      {key: "Content-Type", value: "text/plain; charset=utf-8"},
      {key: "Cache-Control", value: "public, max-age=0, must-revalidate"}]}
  ]' "$SITE/vercel.json" >"$tmp" && mv "$tmp" "$SITE/vercel.json"
fi
# The card's fallback version text (hub.js fills in the live one).
sed -i -E "s|(<b data-ver=\"mobile-remote\">)[^<]*|\1v$NAME · $(awk "BEGIN{printf \"%.1f\", $SIZE/1048576}") MB|" "$SITE/site/index.html"

echo "Copied to $OUT"
if [ "$PUSH" = 0 ]; then echo "--no-push: nothing committed or published."; exit 0; fi

# The site repo may have other unrelated changes: commit only Mobile Remote's paths.
paths=(site/mobile-remote vercel.json site/index.html site/hub.js site/styles.css site/assets/mobile-remote-icon.png site/assets/mobile-remote-icon.svg)
git -C "$SITE" add -- "${paths[@]}"
git -C "$SITE" commit -m "Mobile Remote v$NAME" -- "${paths[@]}"
git -C "$SITE" push

# This repo: commit the version bump, tag, and a GitHub release with the APK.
git add android/app/build.gradle.kts linux/mobileremote
git diff --cached --quiet || git commit -m "Mobile Remote v$NAME"
git tag -a "v$NAME" -m "Mobile Remote v$NAME"
git push && git push origin "v$NAME"
cp "$APK" "android/app/build/MobileRemote.apk"
gh release create "v$NAME" "android/app/build/MobileRemote.apk" --title "Mobile Remote v$NAME" \
  --notes "$(printf -- '- %s\n' "${NOTES[@]}")

Install: https://maxt-apps.vercel.app/#mobile-remote"
echo "Done: Mobile Remote v$NAME is live."
