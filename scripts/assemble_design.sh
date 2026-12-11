#!/usr/bin/env bash
# Rebuilds app/src/main/assets/index.html from the verified design parts,
# then checks every part and the assembled file against design/SHA256SUMS.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p app/src/main/assets
cat design/part-aa design/part-ab design/part-ac design/part-ad design/part-ae > app/src/main/assets/index.html
sha256sum -c design/SHA256SUMS
echo "design assembled and verified"
