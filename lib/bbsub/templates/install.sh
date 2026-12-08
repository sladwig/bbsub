#!/bin/sh
# Install {name}, then run its setup if it has one. Safe to run again: an
# existing checkout is updated, and setup skips the steps that are done.
#
#   curl -fsSL {raw} | sh                 # into ./{name}
#   curl -fsSL {raw} | sh -s -- <dir>
#
# Private repo? With the GitHub CLI logged in (gh auth login):
#   gh api repos/{slug}/contents/install.sh -H 'Accept: application/vnd.github.raw' | sh
set -e
name={name}
repo=${INSTALL_REPO:-{repo}}
dir=${1:-$name}

# GitHub repos go through gh when it's logged in, which handles private ones.
case $repo in
  *github.com[:/]*)    github=yes ;;
  /*|.*|*:*|*/*/*)     github=no ;;
  */*)                 github=yes; short=yes ;;   # owner/name
  *)                   github=no ;;
esac

if [ -d "$dir/.git" ]; then
  echo "$name: updating $dir"
  git -C "$dir" pull --ff-only || echo "$name: couldn't fast-forward $dir; using it as it is" >&2
elif [ $github = yes ] && command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
  gh repo clone "$repo" "$dir"
elif [ -n "$short" ]; then
  git clone "https://github.com/$repo" "$dir"
else
  git clone "$repo" "$dir"
fi
dir=$(cd "$dir" && pwd)

# Run setup if the tool has one (a script, or a bb task).
if "$dir/bin/$name" help setup >/dev/null 2>&1; then
  # When piped from curl, stdin is this script; give setup the terminal.
  if (exec </dev/tty) 2>/dev/null; then "$dir/bin/$name" setup </dev/tty
  else "$dir/bin/$name" setup; fi
fi

echo "
$name is ready. For PATH and tab completion, add this to your shell rc:
  eval \"\$($dir/bin/$name shell)\""
