#!/usr/bin/env bash
# nexxo-fp: c8de8ade
# Print the AGENTS.md fingerprint line value for one or more repo-relative paths.
# Usage: scripts/fingerprint.sh <path> [<path>...]
CODE="1523924329838434"
sha() { if command -v shasum >/dev/null 2>&1; then shasum -a 256; else sha256sum; fi; }
for p in "$@"; do
  p="${p#./}"
  printf 'nexxo-fp: %s  %s\n' "$(printf '%s' "$CODE:$p" | sha | cut -c1-8)" "$p"
done
