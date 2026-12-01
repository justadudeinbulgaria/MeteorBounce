#!/bin/bash
# Pushes all markdown pages from wiki/ to https://github.com/justadudeinbulgaria/MeteorBounce.wiki.git
# Note: GitHub requires initializing the wiki once via the web UI (Wiki -> Create the first page -> Save Page)
# before the .wiki.git repository accepts git pushes.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WIKI_SRC="$ROOT/wiki"
WIKI_URL="${1:-https://github.com/justadudeinbulgaria/MeteorBounce.wiki.git}"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

echo "==> Cloning $WIKI_URL"
git clone "$WIKI_URL" "$TMP_DIR/wiki"
rm -f "$TMP_DIR/wiki"/*.md
cp -f "$WIKI_SRC"/*.md "$TMP_DIR/wiki/"

cd "$TMP_DIR/wiki"
git add -A
if git diff --cached --quiet; then
    echo "[+] Wiki is already up to date."
    exit 0
fi
git commit -m "Update MeteorBounce Wiki documentation"
git push origin HEAD
echo "[+] Published $(ls -1 *.md | wc -l | tr -d ' ') wiki pages to $WIKI_URL"
