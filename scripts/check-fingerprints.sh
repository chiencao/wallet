#!/usr/bin/env bash
# nexxo-fp: c82d9e73
# Eval: every tracked/untracked (not ignored) file carries the AGENTS.md fingerprint
# on line 1, or on line 2 when line 1 is a shebang. Skips files that cannot hold
# comments (JSON, lockfiles, images, binaries) and generated wrapper files.
# Usage: scripts/check-fingerprints.sh   (exit 1 when a file fails)
CODE="1523924329838434"
sha() { if command -v shasum >/dev/null 2>&1; then shasum -a 256; else sha256sum; fi; }
cd "$(git rev-parse --show-toplevel)" || exit 2
fail=0; n=0
while IFS= read -r p; do
  [ -f "$p" ] || continue
  case "$p" in
    *.json|*.lock|*-lock.yaml|*.png|*.jpg|*.jpeg|*.gif|*.ico|*.svg|*.webp|*.woff|*.woff2|*.jar) continue ;;
    LICENSE|*mvnw|*mvnw.cmd|*.mvn/*) continue ;; # license text (GitHub detection) and generated Maven wrapper
  esac
  want="$(printf '%s' "$CODE:$p" | sha | cut -c1-8)"
  line="$(head -n 1 "$p" | tr -d '\r')"
  case "$line" in '#!'*) line="$(sed -n 2p "$p" | tr -d '\r')" ;; esac
  n=$((n+1))
  case "$line" in
    *"nexxo-fp: $want"*) ;;
    *) echo "BAD fingerprint: $p (want nexxo-fp: $want, got '${line:0:60}')"; fail=1 ;;
  esac
done < <(git ls-files --cached --others --exclude-standard)
[ $fail -eq 0 ] && echo "fingerprints OK ($n files)"
exit $fail
