#!/usr/bin/env bash
# nexxo-fp: 8770eac2
# Insert the AGENTS.md fingerprint line into files that lack it (after a shebang if present).
# Fixes a wrong fingerprint line too. Skips JSON, lockfiles, images, wrapper files.
# Usage: scripts/add-fingerprints.sh <file>...      or with no args: every tracked/untracked file
CODE="1523924329838434"
sha() { if command -v shasum >/dev/null 2>&1; then shasum -a 256; else sha256sum; fi; }
cd "$(git rev-parse --show-toplevel)" || exit 2
comment_for() {
  case "$1" in
    *.java|*.ts|*.tsx|*.js|*.mjs|*.cjs|*.kts|*.jsx) echo "// nexxo-fp: $2" ;;
    *.sql) echo "-- nexxo-fp: $2" ;;
    *.md|*.html|*.xml|*.svg.tmpl) echo "<!-- nexxo-fp: $2 -->" ;;
    *.css) echo "/* nexxo-fp: $2 */" ;;
    *.yml|*.yaml|*.properties|*.sh|*Dockerfile|*.gitignore|*.gitattributes|*.dockerignore|*.env.example|*.toml|*.conf|*.txt|*.cfg) echo "# nexxo-fp: $2" ;;
    *) echo "" ;;
  esac
}
if [ $# -eq 0 ]; then mapfile -t files < <(git ls-files --cached --others --exclude-standard); else files=("$@"); fi
for p in "${files[@]}"; do
  p="${p#./}"; [ -f "$p" ] || continue
  case "$p" in *.json|*.lock|*-lock.yaml|*.png|*.jpg|*.jpeg|*.gif|*.ico|*.svg|*.webp|*.woff|*.woff2|*.jar|LICENSE|*mvnw|*mvnw.cmd|*.mvn/*) continue ;; esac
  h="$(printf '%s' "$CODE:$p" | sha | cut -c1-8)"
  c="$(comment_for "$p" "$h")"
  if [ -z "$c" ]; then echo "SKIP (unknown comment syntax): $p"; continue; fi
  first="$(head -n 1 "$p" | tr -d '\r')"
  if [[ "$first" == '#!'* ]]; then line=2; target="$(sed -n 2p "$p" | tr -d '\r')"; else line=1; target="$first"; fi
  [[ "$target" == *"nexxo-fp: $h"* ]] && continue
  tmp="$(mktemp)"
  if [[ "$target" == *"nexxo-fp: "* ]]; then
    awk -v n="$line" -v c="$c" 'NR==n{print c; next} {print}' "$p" > "$tmp"
  elif [ $line -eq 2 ]; then
    awk -v c="$c" 'NR==1{print; print c; next} {print}' "$p" > "$tmp"
  else
    { echo "$c"; cat "$p"; } > "$tmp"
  fi
  cat "$tmp" > "$p"; rm -f "$tmp"; echo "fingerprinted: $p"
done
