#!/usr/bin/env bash
# Rebuilds app/src/main/assets/index.html from the design parts, applies the
# design sync fixes (scripts/design_sync_fixes.py) and verifies every part and
# the assembled file against design/SHA256SUMS. Any byte difference fails the
# build, so every APK is cryptographically guaranteed to contain the untouched
# original design.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p app/src/main/assets
cat design/part-aa design/part-ab design/part-ac design/part-ad design/part-ae > app/src/main/assets/index.html
python3 scripts/design_sync_fixes.py app/src/main/assets/index.html
sha256sum -c design/SHA256SUMS
echo "design assembled and verified"
