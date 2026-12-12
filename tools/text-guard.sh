#!/usr/bin/env bash
# Credit lines such as "Built with Claude Code" are fine; only attribution, requester and footer lines are blocked.
# Fails when text meant for the public (PR, issue, release notes) carries private or non-generic detail:
# private addresses, LAN host names, e-mail addresses, keys, links with a login, assistant or requester
# lines, and any extra words in $TEXT_GUARD_WORDS (an ERE kept in a repo secret, so this file names no provider).
# Usage: tools/text-guard.sh FILE...   (or text on stdin). Prints the offending lines, never the secret list.
set -uo pipefail
# People and household device or host names: none belongs in public text or in the repository.
# Written with a bracket so that this file does not match its own pattern.
household='bikra[m]|fire ?tv|\bcub[e]\b|bravi[a]|son[y]\b|hisens[e]|mac[ -]?mini|macbook|h4ultra|runner-b|tailscale|tailnet|beelink|bastion'
# Repository scan: tools/text-guard.sh --repo. Marketing and history files may name the platforms the app runs on.
if [ "${1:-}" = "--repo" ]; then
  if git grep -nIiE "$household" -- . ':!README.md' ':!site' ':!docs/releases' ':!docs/play' ':!tools/text-guard.sh'; then
    echo "text-guard: a person or a household device or host is named in the files above; write 'the maintainer' or 'a TV'"; exit 1
  fi
  echo "text-guard: repository clean"; exit 0
fi
generic='(^|[^0-9.])(10\.[0-9]+\.[0-9]+\.[0-9]+|192\.168\.[0-9]+\.[0-9]+|172\.(1[6-9]|2[0-9]|3[01])\.[0-9]+\.[0-9]+|100\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.[0-9]+\.[0-9]+)([^0-9]|$)'
names='\.lan\b|\.local\b|\.internal\b|\.home\.arpa|claude\.(ai|com)/(code|project)|Requested by|project thread|claude-projects-attribution|Co-Authored-By|Generated (by|with)'
secrets='(api[_-]?key|token|secret|passw(or)?d)[A-Za-z_]*[[:space:]]*[:=][[:space:]]*[A-Za-z0-9_/+=-]{12,}|://[^/[:space:]:@]+:[^/[:space:]@]+@'
mail='[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+\.[A-Za-z]{2,}'
fail=0
check() { # label, ERE, text-file
  local hits; hits="$(grep -nEi -- "$2" "$3" | grep -v '10\.0\.2\.2' || true)"
  [ -n "$hits" ] && { echo "text-guard: $1:"; echo "$hits" | cut -c1-160; fail=1; }
  return 0
}
in="$(mktemp)"; trap 'rm -f "$in"' EXIT
if [ $# -gt 0 ]; then cat -- "$@" > "$in"; else cat > "$in"; fi
check "private address" "$generic" "$in"
check "private name or assistant line" "$names" "$in"
check "person or household device or host" "$household" "$in"
check "key, token or login in a link" "$secrets" "$in"
check "e-mail address" "$mail" "$in"
[ -n "${TEXT_GUARD_WORDS:-}" ] && check "word on the private list" "$TEXT_GUARD_WORDS" "$in"
[ "$fail" -eq 0 ] && echo "text-guard: clean"
exit "$fail"
