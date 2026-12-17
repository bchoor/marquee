#!/usr/bin/env bash
# Pattern guard: a line a change adds to the app that breaks one of the canonical patterns needs a written reason.
# The reason is a comment holding "why:" on the same line or in the comment just above it, for example:
#     } catch (_: Exception) { } // why: a missing logo is not worth a message
# Only lines the change adds are read, so code already on main never fails this check.
#
# Checked here (the pattern number is printed with each hit):
#   4  library state read as raw JSON outside its model (Play.kt, Api.kt)
#   5  an error caught and dropped: catch (_: Exception) or catch (_: Throwable)
#   6  ordering by a timer: postDelayed(...) or delay(...)
#   7  a new boolean state flag: var x = true|false
#   8  work outside a lifecycle: a raw Thread, GlobalScope or a new Executor
#   9  focus set by hand after a frame: post { ... requestFocus() }, or per-view nextFocus wiring
#  10  a skin decided inside a screen: if (matinee|modern|classic)
#  13  a view group emptied and rebuilt: removeAllViews()
#  14  a test hook in the shipped app: "test..." intent extras, "test_..." settings, TestSeed
#      (a line that checks BuildConfig.DEBUG itself passes: release builds drop it)
#  15  a log line carrying a URL, URI, link or token
# Not checked here (no line shows them; review catches them): 1 auth renew, 2 one load path per screen,
# 3 cache first, 12 sync writes merge. Pattern 11 (no provider names) has its own step in the Check workflow.
#
# Usage: tools/pattern-guard.sh [BASE]   (BASE defaults to origin/main; compares BASE...HEAD)
set -uo pipefail
base="${1:-origin/main}"
root="app/src/main"

if ! git rev-parse --verify -q "$base" >/dev/null; then
  echo "pattern-guard: base $base not found (fetch it first)"; exit 2
fi

# pattern number ` ERE ` path filter (ERE on the file path; empty: every file) ` path exclusion
rules=$(cat <<'EOF'
4`optJSONObject\("state"\)``/(Play|Api)\.kt$
5`catch \(_: (Exception|Throwable)\)
6`(postDelayed\(|[^A-Za-z_]delay\()
7`^[[:space:]]*(private |internal |protected )?var [A-Za-z_][A-Za-z0-9_]*( ?: ?Boolean)? ?= ?(true|false)[[:space:]]*($|//)
8`(GlobalScope|[^A-Za-z_]Thread ?\(|[^A-Za-z_]Thread ?\{|[^A-Za-z_]thread ?\{|Executors\.new)
9`(\.post ?\{.*requestFocus|postDelayed\(.*requestFocus|nextFocus(Up|Down|Left|Right|Forward)Id)
10`if \(!?(matinee|modern|classic)[^A-Za-z_]``/skin/
13`removeAllViews\(\)
14`(Extra\("test|"test_|TestSeed\.)
15`(Timber|Log\.[diwe]\().*(\$\{?[A-Za-z_.]*([Uu]rl|[Uu]ri|[Ll]ink|[Tt]oken)[^A-Za-z]|toUri\()
EOF
)

hits=0
# Added lines, with their file and line number in HEAD
added=$(git diff --unified=0 --no-color "$base"...HEAD -- "$root" | awk '
  /^\+\+\+ b\// { file = substr($0, 7); next }
  /^@@/ { split($3, a, ","); line = substr(a[1], 2) + 0; next }
  /^\+/ && file ~ /\.kt$/ { print file "\t" line "\t" substr($0, 2); line++ }
')

[ -z "$added" ] && { echo "pattern-guard: no app lines added"; exit 0; }

while IFS=$'\t' read -r file line text; do
  # a comment-only line is prose, not code
  trimmed="${text#"${text%%[![:space:]]*}"}"
  case "$trimmed" in //*|\**|/\**) continue ;; esac
  while IFS='`' read -r num ere only skip; do
    [ -n "$only" ] && ! [[ "$file" =~ $only ]] && continue
    [ -n "$skip" ] && [[ "$file" =~ $skip ]] && continue
    printf '%s\n' "$text" | grep -qE -- "$ere" || continue
    # a test aid behind BuildConfig.DEBUG on the same line is dropped from release builds by R8
    [ "$num" = 14 ] && printf '%s\n' "$text" | grep -q 'BuildConfig.DEBUG' && continue
    # the reason: "why:" on the line itself, or in the comment lines right above it
    printf '%s\n' "$text" | grep -q 'why:' && continue
    above=$(awk -v n="$line" 'NR < n { buf[NR] = $0 } END {
      for (i = n - 1; i >= 1 && i >= n - 6; i--) { s = buf[i]; sub(/^[ \t]+/, "", s)
        if (s ~ /^(\/\/|\*|\/\*)/) { if (s ~ /why:/) { print "yes"; exit } } else exit } }' "$file")
    [ "$above" = "yes" ] && continue
    echo "pattern-guard: $file:$line breaks pattern $num with no written reason"
    hits=$((hits + 1))
  done <<< "$rules"
done <<< "$added"

if [ "$hits" -gt 0 ]; then
  echo "pattern-guard: $hits line(s) need a reason. Follow the pattern, or add a comment with 'why:' saying why this is the exception (docs/patterns.md)"
  exit 1
fi
echo "pattern-guard: clean"
