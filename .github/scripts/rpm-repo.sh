#!/bin/bash
# Maintains the RPM repositories in a checkout of membrane/membrane.github.io.
# Used by .github/workflows/rpm-publish.yml.
#
# Layout of rpm/<channel>/<el>/ (channel: stable|unstable, el: el8|el9):
#   packages/*.rpm          packages published before the move to GitHub releases,
#                           kept in git and served by GitHub Pages
#   packages/repodata/      the repository metadata dnf reads
#   meta/<file>/repodata/   metadata of one package stored as a GitHub release asset;
#                           its location points to the release download URL
#
# The repository metadata is rebuilt from these parts on every change, never
# with createrepo_c --update: that keeps only packages whose files are present,
# and the release assets are not in the checkout.
#
# Commands (run in the root of the checkout):
#   has <channel> <el> <file>              exit 0 if <file> is published in the repo
#   add <channel> <el> <rpm> <base-url>    add an RPM stored at <base-url><file>
#   remove <channel> <version>             remove membrane-<version> from all <el> of
#                                          the channel; prints the changed repo folders
#   rebuild <channel> <el>                 rebuild packages/repodata (unsigned)

set -euo pipefail

repo_dir() { echo "rpm/$1/$2"; }

cmd=${1:-}
shift || true

case "$cmd" in
  has)
    dir=$(repo_dir "$1" "$2"); file=$3
    [ -e "$dir/packages/$file" ] || [ -d "$dir/meta/$file" ]
    ;;

  add)
    dir=$(repo_dir "$1" "$2"); rpm=$3; base=$4
    file=$(basename "$rpm")
    if [ -e "$dir/packages/$file" ] || [ -d "$dir/meta/$file" ]; then
      echo "$file is already published in $dir" >&2
      exit 1
    fi
    work=$(mktemp -d)
    trap 'rm -rf "$work"' EXIT
    mkdir "$work/in" "$work/out"
    cp "$rpm" "$work/in/"
    createrepo_c --quiet --baseurl "$base" --outputdir "$work/out" "$work/in"
    mkdir -p "$dir/meta/$file"
    cp -r "$work/out/repodata" "$dir/meta/$file/"
    ;;

  remove)
    channel=$1; version=$2
    shopt -s nullglob
    changed=()
    for dir in rpm/"$channel"/el*; do
      found=false
      # The workflow stages the deletions with "git add -A".
      for f in "$dir"/packages/membrane-"$version"-*.rpm; do
        rm -f "$f"; found=true
      done
      for d in "$dir"/meta/membrane-"$version"-*.rpm; do
        rm -r "$d"; found=true
      done
      if $found; then changed+=("$dir"); fi
    done
    [ ${#changed[@]} -gt 0 ] || { echo "membrane-$version is not published in $channel" >&2; exit 1; }
    printf '%s\n' "${changed[@]}"
    ;;

  rebuild)
    dir=$(repo_dir "$1" "$2")
    mkdir -p "$dir/packages"
    work=$(mktemp -d)
    trap 'rm -rf "$work"' EXIT
    # Metadata of the packages in git, with locations relative to packages/.
    mkdir "$work/git" "$work/git-in"
    shopt -s nullglob
    for f in "$dir"/packages/*.rpm; do ln -s "$(realpath "$f")" "$work/git-in/"; done
    createrepo_c --quiet --outputdir "$work/git" "$work/git-in"
    repos=(--repo "$work/git")
    for m in "$dir"/meta/*/; do repos+=(--repo "$(realpath "$m")"); done
    mkdir "$work/merged"
    # --all keeps every version, --omit-baseurl keeps the relative locations of the
    # packages in git and the release URLs of the others.
    mergerepo_c --all --omit-baseurl "${repos[@]}" --outputdir "$work/merged" > /dev/null
    rm -rf "$dir/packages/repodata"
    cp -r "$work/merged/repodata" "$dir/packages/"
    ;;

  *)
    echo "usage: $0 has|add|remove|rebuild ..." >&2
    exit 2
    ;;
esac
