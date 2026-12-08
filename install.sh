#!/bin/sh
# Start a tool of your own with bbsub, needing nothing but sh and curl/wget:
#
#   curl -fsSL https://raw.githubusercontent.com/sladwig/bbsub/main/install.sh | sh -s -- <name> [dir]
#
# Without a name it clones bbsub itself into ./bbsub to play with. Babashka is
# fetched on first run if it isn't installed (see bin/bbsub).
set -e
repo=${BBSUB_REPO:-https://github.com/sladwig/bbsub}
ref=${BBSUB_REF:-main}

fetch() {   # repo snapshot into $1
  if command -v git >/dev/null 2>&1; then
    git clone -q --depth 1 --branch "$ref" "$repo" "$1"
  else
    mkdir -p "$1"
    url=$repo/archive/refs/heads/$ref.tar.gz
    if command -v curl >/dev/null 2>&1; then curl -fsSL "$url"; else wget -qO- "$url"; fi |
      tar -xz -C "$1" --strip-components 1
  fi
}

if [ -z "$1" ]; then
  [ -e bbsub ] && { echo "./bbsub already exists" >&2; exit 1; }
  fetch bbsub
  exec bbsub/bin/bbsub
fi

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
fetch "$tmp/bbsub"
"$tmp/bbsub/bin/bbsub" init "$@"
