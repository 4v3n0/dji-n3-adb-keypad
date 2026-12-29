#!/usr/bin/env bash
# Removes "Keypad V1" wording from docs and code comments. Run from the repo root:
#   bash remove-v1.sh          # shows what it would change (nothing is modified)
#   bash remove-v1.sh --apply  # makes the changes; review with: git diff
set -euo pipefail
git rev-parse --git-dir >/dev/null 2>&1 || { echo "Run this inside the git repository."; exit 1; }
cd "$(git rev-parse --show-toplevel)"
APPLY=0; [ "${1:-}" = "--apply" ] && APPLY=1

# Text files only, skipping this script. Case-insensitive match on "keypad v1" (also with - or _).
mapfile -t FILES < <(git ls-files -z | xargs -0 grep -IlEi 'keypad[ _-]?v1' 2>/dev/null | grep -v '^remove-v1\.sh$' || true)
if [ "${#FILES[@]}" -eq 0 ]; then echo "No mentions of Keypad V1 found."; exit 0; fi

echo "Mentions found in ${#FILES[@]} file(s):"
git grep -nIiE 'keypad[ _-]?v1' -- . ':!remove-v1.sh' | cut -c1-170 | sed 's/^/  /'
echo
[ "$APPLY" -eq 1 ] || { echo "Nothing changed. Run again with --apply to rewrite them."; exit 0; }

# Specific phrasings first, then a plain fallback.
for f in "${FILES[@]}"; do
  sed -i -E \
    -e 's/ \((N3 )?Keypad V1\)//Ig' \
    -e 's/(N3 )?Keypad V1: working/Working/Ig' \
    -e 's/(N3 )?Keypad V1 for Windows/the Windows app/Ig' \
    -e 's/(the )?(N3 )?Keypad V1 (app|version|build)/the Windows app/Ig' \
    -e 's/as (N3 )?Keypad V1/as the Windows app/Ig' \
    -e 's/(N3 )?Keypad V1/the Windows keypad/Ig' \
    "$f"
done

echo "Rewritten. Remaining mentions:"
git grep -nIiE 'keypad[ _-]?v1' -- . ':!remove-v1.sh' | sed 's/^/  /' || echo "  none"
echo
echo "Review every change with:  git diff"
echo "Then:  git add -A && git commit -m \"Remove Keypad V1 wording\" && git push"
