#!/usr/bin/env bash
#
# Builds every ClientTag jar and releases them on GitHub (Linux; release.ps1 is the Windows one,
# which also uploads to Modrinth).
#
#   scripts/release.sh 1.2.18 --dry-run                 check and build, publish nothing
#   scripts/release.sh 1.2.18 -m "fix Argentum crash"   the real thing; asks before publishing
#
# Options:
#   -m, --message TEXT   summary for the version bump commit: "1.2.18: TEXT"
#   -n, --notes FILE     the changelog (default: release-notes.md)
#       --dry-run        commit, push and upload nothing
#       --skip-build     use the jars already in build/libs/<version>
#
# The release stays a draft until every jar is uploaded, so the in-game updater never sees a
# half-done one. If it fails partway through, run it again with --skip-build.
#
# Needs a Java 25 JDK, jq, unzip, and the GitHub CLI signed in (gh auth login).

set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

branch=master
properties=stonecutter.properties.toml
notes=release-notes.md
version='' message='' dry_run=false skip_build=false

step() { printf '\n\033[36m==> %s\033[0m\n' "$*"; }
die() { printf '\033[31mError: %s\033[0m\n' "$*" >&2; exit 1; }
# A problem stops a real release; a dry run lists it and carries on.
problem() {
    $dry_run || die "$*"
    printf '\033[33m  would stop here: %s\033[0m\n' "$*"
}
usage() { sed -n '3,/^$/s/^# \{0,1\}//p' "scripts/release.sh"; }

while (($#)); do
    case $1 in
        -m|--message) message=${2:?"$1 needs a value"}; shift ;;
        -n|--notes) notes=${2:?"$1 needs a value"}; shift ;;
        --dry-run) dry_run=true ;;
        --skip-build) skip_build=true ;;
        -h|--help) usage; exit ;;
        -*) die "unknown option $1 (see --help)" ;;
        *) [[ -z $version ]] || die "unexpected argument $1"; version=$1 ;;
    esac
    shift
done
[[ -n $version ]] || { usage; exit 2; }
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "'$version' isn't a version like 1.2.18"

tag="V$version"
jar_dir="build/libs/$version"

# --- Checks ---------------------------------------------------------------------------------

for tool in git jq unzip; do
    command -v "$tool" >/dev/null || die "$tool isn't installed"
done

step 'Checking git'
git fetch --quiet origin "$branch"
current=$(git branch --show-current)
[[ $current == "$branch" ]] || problem "you're on '$current', not $branch"
changed=$(git status --porcelain --untracked-files=no)
[[ -z $changed ]] || problem "uncommitted changes:"$'\n'"$changed"
# These would end up in the jars without being in the repository.
untracked=$(git ls-files --others --exclude-standard -- src)
[[ -z $untracked ]] || problem "untracked files in src: $untracked"
(($(git rev-list --count "HEAD..origin/$branch") == 0)) || problem "origin/$branch has commits you don't; pull first"
remote_tag=$(git ls-remote --tags origin "refs/tags/$tag")
[[ -z $remote_tag ]] || problem "$tag is already released on GitHub"

step 'Checking the release notes'
changelog=''
[[ ! -f $notes ]] || changelog=$(tr -d '\r' < "$notes")
[[ -n ${changelog//[[:space:]]/} ]] || problem "$notes is missing or empty"

step 'Checking GitHub'
draft_exists=false
if ! command -v gh >/dev/null; then
    problem 'the GitHub CLI (gh) is not installed'
elif ! gh auth status >/dev/null 2>&1; then
    problem 'not signed in to GitHub; run: gh auth login'
else
    releases=$(gh release list --limit 100 --json tagName,isDraft,isLatest)
    state=$(jq -r --arg tag "$tag" '.[] | select(.tagName == $tag) | .isDraft' <<<"$releases")
    case $state in
        true) draft_exists=true; echo "  $tag is a draft from an earlier run; it will be reused" ;;
        false) problem "$tag is already published on GitHub" ;;
    esac
    latest=$(jq -r '.[] | select(.isLatest) | .tagName' <<<"$releases")
    if [[ -n $latest && $latest != "$tag" ]]; then
        # The updater only offers versions newer than the one installed.
        newest=$(printf '%s\n' "${latest#[Vv]}" "$version" | sort -V | tail -n 1)
        [[ $newest == "$version" ]] || problem "$version is older than the latest release, $latest"
        previous=$(gh release view "$latest" --json body --jq .body | tr -d '\r')
        [[ $previous != "$changelog" ]] || problem "$notes still has the notes from $latest"
    fi
fi

# Gradle has to run on Java 25: JAVA_HOME if that's one, else an installed or downloaded JDK.
jdk=''
if ! $skip_build; then
    step 'Finding a Java 25 JDK'
    for dir in "${JAVA_HOME:-}" /usr/lib/jvm/* "$HOME"/.jdks/* "$HOME"/.gradle/jdks/*; do
        if [[ -n $dir && -x $dir/bin/javac && -f $dir/release ]] && grep -qE '^JAVA_VERSION="25[."]' "$dir/release"; then
            jdk=$dir
            break
        fi
    done
    [[ -n $jdk ]] || die 'no Java 25 JDK found; run: sudo apt install openjdk-25-jdk'
    echo "  $jdk"
fi

# --- Build ----------------------------------------------------------------------------------

# One jar for each ["<minecraft version>"] section.
mapfile -t minecraft < <(sed -nE 's/^\["([^"]+)"\].*/\1/p' "$properties")
((${#minecraft[@]})) || die "found no Minecraft versions in $properties"
jars=()
for mc in "${minecraft[@]}"; do
    loader=fabric
    [[ $mc != 1.8.9 ]] || loader=ornithe
    jars+=("$jar_dir/ClientTag-$version-${mc}_$loader.jar")
done

old_version=$(sed -nE 's/^mod\.version = "([^"]*)".*/\1/p' "$properties")
[[ $old_version =~ ^[0-9]+(\.[0-9]+)+$ ]] || die "expected one mod.version in $properties"

set_version() { sed -i -E "s/^mod\.version = \"[^\"]*\"/mod.version = \"$1\"/" "$properties"; }
restore_version() { set_version "$old_version"; }

if [[ $old_version != "$version" ]]; then
    # Put back unless the bump gets committed, including on Ctrl+C or a failed build.
    trap restore_version EXIT
    set_version "$version"
fi

if ! $skip_build; then
    step "Building $version for ${minecraft[*]}"
    rm -rf -- "$jar_dir"
    JAVA_HOME=$jdk bash ./gradlew buildAll -Pclienttag.versions=all
fi

step 'Checking the jars'
for jar in "${jars[@]}"; do
    [[ -f $jar ]] || die "missing jar: $jar"
    built=$(unzip -p "$jar" fabric.mod.json | jq -r .version)
    [[ $built == "$version" || $built == "$version+"* ]] || die "$jar says it's version $built"
    printf '  %s (%s bytes)\n' "${jar##*/}" "$(stat -c %s "$jar")"
done

# --- Release --------------------------------------------------------------------------------

step "Ready to release $tag"
printf '%s\n' "$changelog"

if $dry_run; then
    printf '\n\033[32mDry run: nothing was committed, pushed or uploaded.\033[0m\n'
    exit
fi
answer=''
read -rp $'\n'"Push to $branch and release $tag on GitHub? (y/N) " answer || true
[[ $answer == [yY] || $answer == [yY][eE][sS] ]] || { echo 'Cancelled.'; exit; }

if [[ $old_version != "$version" ]]; then
    step 'Committing the version bump'
    git commit --quiet -m "$version${message:+: $message}" -- "$properties"
    trap - EXIT
fi
git push origin "$branch"
commit=$(git rev-parse HEAD)

step 'Uploading to a GitHub draft'
if $draft_exists; then
    gh release upload "$tag" "${jars[@]}" --clobber
    gh release edit "$tag" --target "$commit" --title "$tag" --notes-file "$notes"
else
    gh release create "$tag" "${jars[@]}" --draft --target "$commit" --title "$tag" --notes-file "$notes"
fi

# Every jar has to be there in full before anyone is offered the update.
assets=$(gh release view "$tag" --json assets)
for jar in "${jars[@]}"; do
    size=$(jq -r --arg name "${jar##*/}" '.assets[] | select(.name == $name) | .size' <<<"$assets")
    [[ $size == "$(stat -c %s "$jar")" ]] || die "${jar##*/} didn't upload properly; run again with --skip-build"
done

step 'Publishing'
gh release edit "$tag" --draft=false --latest
printf '\n\033[32mReleased %s on GitHub.\033[0m\n' "$tag"
