#!/usr/bin/env bash
# Cuts a Marquee release from the build host or laptop with the gh CLI. Usage: tools/release.sh 0.2.89 notes.md
# Opens the release PR (version.txt + docs/releases/vX.md), waits for Check, merges it, then runs the
# Build workflow on main with release ticked, which tags the commit and publishes the GitHub release.
# Default is a pre-release that only TVs on the Beta update channel follow. With PUBLIC=1 it is published for
# everyone; or promote a beta later with: gh release edit vX.Y.Z --prerelease=false --latest
# Needs gh signed in as a user who can merge to main. See RELEASING.md.
set -euo pipefail
v="${1:?usage: tools/release.sh VERSION NOTES.md}"; notes="${2:?usage: tools/release.sh VERSION NOTES.md}"
[[ "$v" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "'$v' is not MAJOR.MINOR.PATCH"; exit 1; }
[ -s "$notes" ] || { echo "notes file $notes is missing or empty"; exit 1; }
"$(dirname "$0")/text-guard.sh" "$notes" || { echo "release notes carry private or non-generic text; fix them first"; exit 1; }
cd "$(git rev-parse --show-toplevel)"
git fetch -q origin main --tags
cur="$(git show origin/main:version.txt)"
[ "$cur" != "$v" ] && [ "$(printf '%s\n%s\n' "$cur" "$v" | sort -V | tail -1)" = "$v" ] || { echo "$v is not higher than $cur"; exit 1; }
! git rev-parse -q --verify "refs/tags/v$v" >/dev/null || { echo "v$v is already released"; exit 1; }
dir="$(mktemp -d)"; trap 'git worktree remove --force "$dir" 2>/dev/null || true' EXIT
git worktree add -q -b "release/v$v" "$dir" origin/main
cp "$notes" "$dir/docs/releases/v$v.md"; echo "$v" > "$dir/version.txt"
git -C "$dir" add version.txt "docs/releases/v$v.md"
git -C "$dir" commit -qm "Release v$v"
git -C "$dir" push -q origin "release/v$v"
pr="$(gh pr create --base main --head "release/v$v" --title "Release v$v" --body "Release v$v" | tail -1)"
echo "PR: $pr"
sleep 20
gh pr checks "$pr" --watch --fail-fast
gh pr merge "$pr" --squash --delete-branch
gh workflow run build.yml --ref main -f release=true -f public="$([ "${PUBLIC:-}" = 1 ] && echo true || echo false)"
sleep 10
gh run watch "$(gh run list --workflow build.yml --branch main --limit 1 --json databaseId --jq '.[0].databaseId')" --exit-status
echo "v$v released: $(gh release view "v$v" --json url --jq .url)"
