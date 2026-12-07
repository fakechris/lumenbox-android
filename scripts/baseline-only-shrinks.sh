#!/usr/bin/env bash
# The list of sentences still written into the code only gets shorter (INV-2764). The gate's tests keep the
# list equal to what the code says; they cannot tell a row that was cut from a row that was added together
# with a new sentence. This does: a row that the base branch's list does not have fails the build.
#
#   scripts/baseline-only-shrinks.sh [base ref]      # origin/main when none is given
#
# Needs the base branch's history: `git fetch origin` first; CI checks out with fetch-depth 0 for it.
set -euo pipefail

base="${1:-origin/main}"
file=app/src/test/resources/i18n/hardcoded-strings.tsv

# The rows of a list, one sorted line each: without its comment block and its empty lines.
rows() { grep -vE '^(#|$)' | sort || true; }

root=$(git rev-parse --show-toplevel)
common=$(git merge-base "$base" HEAD)

if ! git cat-file -e "$common:$file" 2>/dev/null; then
  # The list is introduced by this change: there is nothing before it to compare with.
  echo "[baseline] $file does not exist on $common: nothing to compare with"
  exit 0
fi
before=$(git show "$common:$file" | rows)
after=$(rows < "$root/$file")
added=$(comm -13 <(printf '%s\n' "$before") <(printf '%s\n' "$after"))

count() { printf '%s\n' "$1" | grep -c . || true; }
if [[ -n "$added" ]]; then
  echo "[baseline] rows added to $file since $common — the list only gets shorter."
  echo "Put the sentence into res/values and res/values-zh instead of adding it here:"
  printf '%s\n' "$added" | sed 's/^/  /'
  exit 1
fi
echo "[baseline] the list only got shorter since $common: $(count "$before") rows before, $(count "$after") now"
