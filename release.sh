#!/bin/sh
# Builds the signed app of the version in server/VERSION. For the owner of the signing key only.
# Usage: ./release.sh            test, build and check. Nothing leaves this computer.
#        ./release.sh --publish  the same, and then put it on GitHub, where every household is offered it.
#
# The key stays outside the project. IPTV_ME_SIGNING names a file with storeFile, storePassword and keyAlias.
# The default is ~/.config/iptv-me/release.properties. Losing the key means that everyone has to remove the app
# and install it again, so keep a copy somewhere safe.
set -eu
cd "$(dirname "$0")"

IPTV_ME_SIGNING=${IPTV_ME_SIGNING:-$HOME/.config/iptv-me/release.properties}
export IPTV_ME_SIGNING
[ -r "$IPTV_ME_SIGNING" ] || { echo "No signing key: $IPTV_ME_SIGNING is missing." >&2; exit 1; }

case "${1:-}" in
    "") publish= ;;
    --publish) publish=yes ;;
    *) echo "Usage: ./release.sh [--publish]" >&2; exit 2 ;;
esac

version=$(cat server/VERSION)
out=build/release
mkdir -p "$out"

# What changed: the newest entry of the changelog, without its heading.
awk '/^## / { if (++n == 2) exit; next } n == 1' CHANGELOG.md | sed '/./,$!d' > "$out/notes.md"
[ "$(sed -n 's/^## //p' CHANGELOG.md | head -1)" = "$version" ] || { echo "CHANGELOG.md doesn't start with $version." >&2; exit 1; }
[ -s "$out/notes.md" ] || { echo "CHANGELOG.md has no notes for $version." >&2; exit 1; }

if [ "$publish" ]; then
    # People get the server from GitHub's master, so it must be exactly what was built here.
    [ -z "$(git status --porcelain)" ] || { echo "Commit your changes first." >&2; exit 1; }
    git fetch -q origin master
    [ "$(git rev-parse HEAD)" = "$(git rev-parse origin/master)" ] || { echo "Push master first." >&2; exit 1; }
    if gh release view "v$version" >/dev/null 2>&1; then echo "v$version is already published." >&2; exit 1; fi
fi

./gradlew -q testDebugUnitTest assembleRelease
cp app/build/outputs/apk/release/app-release.apk "$out/iptv-me.apk"
echo "Built version $version: $out/iptv-me.apk"

if [ "$publish" ]; then
    gh release create "v$version" "$out/iptv-me.apk" --target "$(git rev-parse HEAD)" --title "IPTV Me $version" --notes-file "$out/notes.md"
else
    echo "Not published. What changed:"
    cat "$out/notes.md"
fi
