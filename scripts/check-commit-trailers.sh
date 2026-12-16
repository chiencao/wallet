#!/usr/bin/env bash
# nexxo-fp: cc7659d9
# Eval: the last line of every commit message in a range is "Agent: <tool> / <model>" (AGENTS.md rule 3).
# Usage: scripts/check-commit-trailers.sh [<rev-range>]   (default: all commits on HEAD)
range="${1:-HEAD}"
fail=0; n=0
for sha in $(git rev-list "$range"); do
  n=$((n+1))
  last="$(git log -1 --format=%B "$sha" | sed -e '/^[[:space:]]*$/d' | tail -n 1)"
  if ! [[ "$last" =~ ^Agent:\ .+\ /\ .+$ ]]; then
    echo "BAD commit $(git log -1 --format='%h %s' "$sha"): last line is '$last'"; fail=1
  fi
done
[ $fail -eq 0 ] && echo "commit trailers OK ($n commits)"
exit $fail
