#!/usr/bin/env bash
# Publishes the version in gradle.properties as a GitHub release:
#   1. checks the tree is clean, on main, the version is newer than every
#      release so far (beta or not: installs never go down), and CHANGELOG.md's
#      top section is this version, with entries, and docs/showcase.tsv (what
#      the README, website and pictures show) has been reviewed for it;
#   2. runs the unit tests and lint (what CI runs), then builds the signed APK
#      its profile (.dm: what Android compiles at install) and version.json
#      (./gradlew :app:dist);
#   3. pushes main, then creates the release as a draft, uploads the files,
#      and publishes it (which creates the tag). Installed copies see it on
#      their next update check.
#
# Needs: the release keystore in ~/.config/seidr/, ANDROID_HOME, and a GitHub
# token with Contents read/write on the repo, in GITHUB_TOKEN or
# ~/.config/seidr/github-token. The release notes are CHANGELOG.md's section
# for this version.
#
# Betas: set seidr.version to e.g. 1.18.0-beta.1. It's published as a GitHub
# prerelease (never "latest"), which only installs with Settings → Beta versions
# on. Its notes are the 1.18.0 section, so far: there are no beta sections.
set -euo pipefail
cd "$(dirname "$0")/.."

die() { echo "release: $*" >&2; exit 1; }

version=$(sed -n 's/^seidr\.version=//p' gradle.properties)
repo=$(sed -n 's/^seidr\.repo=//p' gradle.properties)
tag="v$version"
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+(-beta\.[0-9]+)?$ ]] || die "seidr.version in gradle.properties isn't major.minor.patch(-beta.N): '$version'"
base=${version%%-*}
beta=false; name="Seiðr $version"
if [[ $version == *-beta.* ]]; then beta=true; name="Seiðr $base beta ${version##*.}"; fi

token=${GITHUB_TOKEN:-$(cat "$HOME/.config/seidr/github-token" 2>/dev/null || true)}
[[ -n $token ]] || die "no token: set GITHUB_TOKEN or save one to ~/.config/seidr/github-token"

[[ -z $(git status --porcelain) ]] || die "uncommitted changes; commit or stash them first"
[[ $(git rev-parse --abbrev-ref HEAD) == main ]] || die "release from main"

# This version's section of CHANGELOG.md (a beta's release's): it must be the top one, with entries.
top=$(sed -n 's/^## //p' CHANGELOG.md | head -n1)
[[ $top == "$base" ]] || die "CHANGELOG.md's top section is '$top', not $base: write this version's notes first"
notes=$(awk -v v="## $base" '$0 == v {on=1; next} /^## / {on=0} on' CHANGELOG.md | sed -e '/./,$!d' | sed -e :a -e '/^\n*$/{$d;N;ba' -e '}')
grep -q '^- ' <<<"$notes" || die "CHANGELOG.md's $base section has no entries"

# The README, website and pictures have been looked at for this version too.
scripts/showcase-check.py "$base" || die "the README, website or pictures need a look first (docs/showcase.tsv)"

api() {
    curl -sS --fail-with-body -H "Authorization: Bearer $token" -H "Accept: application/vnd.github+json" \
        -H "X-GitHub-Api-Version: 2022-11-28" "$@"
}
json() { python3 -c "import json,sys; print(json.load(sys.stdin)$1)"; }

# A 401 here usually means the token has expired.
status=$(curl -sS -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $token" \
    "https://api.github.com/repos/$repo/releases/tags/$tag")
case $status in
    200) die "$tag is already released: bump seidr.version in gradle.properties" ;;
    404) ;;
    401) die "GitHub refused the token (expired?). Make a new one and save it to ~/.config/seidr/github-token" ;;
    *) die "GitHub answered $status when checking for $tag" ;;
esac

# Never below what's out: an install only goes up, so a lower version would
# reach nobody (a beta of a version already released, say). Same order as
# update/Versions.kt.
newest=$(api "https://api.github.com/repos/$repo/releases?per_page=100" | VERSION="$version" python3 -c '
import json, os, re, sys
def code(v):
    m = re.fullmatch(r"v?(\d+)\.(\d+)\.(\d+)(?:-beta\.(\d+))?", v)
    return m and int(m[1]) * 1000000 + int(m[2]) * 10000 + int(m[3]) * 100 + int(m[4] or 99)
ours = code(os.environ["VERSION"])
above = [r["tag_name"] for r in json.load(sys.stdin) if not r["draft"] and (code(r["tag_name"]) or 0) >= ours]
print(above[0] if above else "")')
[[ -z $newest ]] || die "$newest is already out, and $version isn't newer: bump seidr.version"

./gradlew --console=plain --quiet :app:testDebugUnitTest :app:lintDebug :app:dist
apk="build/dist/seidr-$version.apk"
profile="build/dist/seidr-$version.dm"
[[ -f $apk && -f $profile && -f build/dist/version.json ]] || die "dist didn't produce $apk and its profile"

git push --quiet origin main
sha=$(git rev-parse HEAD)

payload=$(TAG="$tag" SHA="$sha" NAME="$name" NOTES="$notes" BETA="$beta" python3 -c '
import json, os
print(json.dumps({"tag_name": os.environ["TAG"], "target_commitish": os.environ["SHA"],
                  "name": os.environ["NAME"], "body": os.environ["NOTES"], "draft": True,
                  "prerelease": os.environ["BETA"] == "true"}))')
id=$(api -X POST "https://api.github.com/repos/$repo/releases" -d "$payload" | json '["id"]')

for f in "$apk" "$profile" build/dist/version.json; do
    api -X POST -H "Content-Type: application/octet-stream" --data-binary "@$f" \
        "https://uploads.github.com/repos/$repo/releases/$id/assets?name=$(basename "$f")" > /dev/null
done

url=$(api -X PATCH "https://api.github.com/repos/$repo/releases/$id" -d "{\"draft\": false, \"make_latest\": \"$([[ $beta == true ]] && echo false || echo true)\"}" | json '["html_url"]')
git fetch --quiet --tags origin
echo "released $tag: $url"
echo "apk: $PWD/$apk"
