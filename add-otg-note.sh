#!/usr/bin/env bash
# Documents that the phone needs a USB-C OTG adapter (a direct USB-C to USB-C cable doesn't work).
# Run once from the repo root:  bash add-otg-note.sh
# Edits: android/README.md (new section + requirements line), root README.md (platforms table),
# and the "No goggles found" message in the app. Anything it can't match is skipped and reported.
set -euo pipefail
git rev-parse --git-dir >/dev/null 2>&1 || { echo "Run this inside the git repository."; exit 1; }
cd "$(git rev-parse --show-toplevel)"
[ -f android/README.md ] || { echo "android/README.md not found (run prepare-public.sh first)."; exit 1; }
grep -q "OTG adapter (USB-C male" android/README.md && { echo "The note is already in android/README.md. Nothing changed."; exit 1; }

python3 - <<'PY'
import os
def load(p):
    with open(p, newline='') as f: return f.read()
def save(p, t):
    with open(p, 'w', newline='') as f: f.write(t)

SECTION = """## Cable and adapter: use a USB-C OTG adapter

A **direct USB-C to USB-C cable between the phone and the goggles does not work.** In testing (Galaxy S26 Ultra and Goggles N3) the phone did not detect the goggles and only showed a slow-charging notice. Connect them through a USB-C OTG adapter instead:

```
phone > USB-C OTG adapter (USB-C male to USB-A female) > USB-A to USB-C data cable > powered-on goggles
```

- The adapter needs a **USB-C male** plug (into the phone) and a **USB-A female** socket (the cable plugs into it). Adapters the other way around (USB-C female to USB-A male) do not work.
- Use a **data** cable, not a charge-only cable.
- If the phone's USB notification offers **USB controlled by**, choose **This device**.
- This was tested on one phone model. Other phones may behave differently.

"""
done, skipped = [], []

# 1. android/README.md: section before "Install and use" (or at the end), and the requirements wording
p = 'android/README.md'; t = load(p); nl = '\r\n' if '\r\n' in t else '\n'
sec = SECTION.replace('\n', nl)
if '## Install and use' in t:
    t = t.replace('## Install and use', sec + '## Install and use', 1); where = 'before "Install and use"'
else:
    t = t.rstrip() + nl + nl + sec.rstrip() + nl; where = 'at the end'
old = 'an OTG adapter, and a USB data cable'
if t.count(old) == 1:
    t = t.replace(old, 'a **USB-C OTG adapter** (a direct USB-C to USB-C cable does not work), and a USB data cable')
else:
    skipped.append('android/README.md: requirements wording not found (section was still added)')
save(p, t); done.append(f'android/README.md: added the section {where}')

# 2. root README.md: platforms table
p = 'README.md'
if os.path.isfile(p):
    t = load(p); old = 'USB OTG from the phone;'
    if t.count(old) == 1:
        save(p, t.replace(old, 'USB OTG adapter from the phone (a direct USB-C to USB-C cable does not work);')); done.append('README.md: platforms table')
    else: skipped.append('README.md: Android table row not found')

# 3. App message
p = 'android/app/src/main/java/dev/n3keypad/MainActivity.java'
if os.path.isfile(p):
    t = load(p); old = '"No goggles found. Connect them through the OTG adapter."'
    if t.count(old) == 1:
        save(p, t.replace(old, '"No goggles found. Use a USB-C OTG adapter; a direct USB-C to USB-C cable does not work."')); done.append('MainActivity.java: "No goggles found" message')
    else: skipped.append('MainActivity.java: "No goggles found" message not found')

print('Changed:'); [print('  -', d) for d in done]
if skipped: print('Skipped (check by hand):'); [print('  -', s) for s in skipped]
PY
git add -A; git status --short
echo; echo "Review in Source Control, then:  git commit -m \"Document USB-C OTG adapter requirement\" && git push"
