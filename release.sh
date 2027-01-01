#!/bin/sh
# Builds the signed app of the version in server/VERSION. For the owner of the signing key only.
# Usage: ./release.sh            test, build and check. Nothing leaves this computer.
#        ./release.sh --beta     the same, and then put it on GitHub as a pre-release. Only a home with Get beta versions
#                                turned on, and its TVs, offer it. Push the commit to the branch beta first, not to master.
#        ./release.sh --official make the beta of this version official: every household is offered the same files.
#                                Push the commit to master first.
#        ./release.sh --publish  build it and make it official at once.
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
    --beta) publish=beta ;;
    --publish) publish=master ;;
    --official) publish=official ;;
    *) echo "Usage: ./release.sh [--beta | --official | --publish]" >&2; exit 2 ;;
esac

version=$(cat server/VERSION)

if [ "$publish" = official ]; then
    [ "$(gh release view "v$version" --json isPrerelease --jq .isPrerelease)" = true ] || { echo "v$version is not a beta." >&2; exit 1; }
    git fetch -q origin master "refs/tags/v$version:refs/tags/v$version"
    git merge-base --is-ancestor "v$version" origin/master || { echo "Push v$version to master first." >&2; exit 1; }
    gh release edit "v$version" --prerelease=false --latest
    exit
fi

out=build/release
mkdir -p "$out"

# What changed: the newest entry of the changelog, without its heading.
awk '/^## / { if (++n == 2) exit; next } n == 1' CHANGELOG.md | sed '/./,$!d' > "$out/notes.md"
[ "$(sed -n 's/^## //p' CHANGELOG.md | head -1)" = "$version" ] || { echo "CHANGELOG.md doesn't start with $version." >&2; exit 1; }
[ -s "$out/notes.md" ] || { echo "CHANGELOG.md has no notes for $version." >&2; exit 1; }

if [ "$publish" ]; then
    # GitHub must have exactly what was built here. A beta stays off master, because people get the server from there.
    [ -z "$(git status --porcelain)" ] || { echo "Commit your changes first." >&2; exit 1; }
    git fetch -q origin "$publish"
    [ "$(git rev-parse HEAD)" = "$(git rev-parse FETCH_HEAD)" ] || { echo "Push to $publish first." >&2; exit 1; }
    if gh release view "v$version" >/dev/null 2>&1; then echo "v$version is already published." >&2; exit 1; fi
fi

./gradlew -q testDebugUnitTest assembleRelease
cp app/build/outputs/apk/release/app-release.apk "$out/iptv-me.apk"
# The server's code, for the installer in IPTV Manager. GitHub counts downloads of a release's own files.
git archive --format=tar.gz --prefix=iptv-me/ -o "$out/iptv-me-server.tar.gz" HEAD server LICENSE
echo "Built version $version: $out/iptv-me.apk"

if [ "$publish" ]; then
    if [ "$publish" = beta ]; then kind=--prerelease; else kind=--latest; fi
    gh release create "v$version" "$out/iptv-me.apk" "$out/iptv-me-server.tar.gz" "$kind" --target "$(git rev-parse HEAD)" --title "IPTV Me $version" --notes-file "$out/notes.md"
else
    echo "Not published. What changed:"
    cat "$out/notes.md"
fi
