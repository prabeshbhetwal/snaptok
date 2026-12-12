#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
if command -v node >/dev/null 2>&1; then
    exec node scripts/check-release-hygiene.mjs "$@"
else
    echo "Node.js is required to run scripts/check-release-hygiene.mjs" >&2
    exit 1
fi
