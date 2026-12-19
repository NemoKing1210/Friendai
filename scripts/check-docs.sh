#!/bin/sh
# Checks the repository guides for internal links and tables that no longer hold together.
#
#   scripts/check-docs.sh [file...]
#
# Defaults to the root guides and READMEs (including localized READMEs), architecture/RULES.md, BASELINE.md,
# coupling-baseline.md, settings-inventory.md, TODO.md, CHANGELOG.md, the package map, API notes and the pull request
# template. Every relative link must point at an existing path, every #anchor must match a heading of its file
# (GitHub slug rules: lowercase, punctuation dropped, spaces turned into hyphens, Unicode letters kept), and every
# table row must have the same number of cells as its header. Every Java package directory under the engine, main
# and client source roots must also have a row in architecture/PACKAGE_MAP.md, so the lookup table cannot silently
# go stale, and every file under .agents/skills must have an identical copy under .claude/skills for the Claude
# harness. External links are not fetched: CI has no network dependency, and a moved web page is not this
# repository's problem.
set -eu

root=$(cd -- "$(dirname -- "$0")/.." && pwd)
cd "$root"

if [ "$#" -eq 0 ]; then
    set -- AGENTS.md ARCHITECTURE.md CONTRIBUTING.md GLOSSARY.md README.md README.*.md MANUAL_CHECKLIST.md TODO.md CHANGELOG.md architecture/PACKAGE_MAP.md architecture/MINECRAFT_API.md architecture/RULES.md architecture/BASELINE.md architecture/coupling-baseline.md architecture/settings-inventory.md .agents/skills/*/SKILL.md .github/PULL_REQUEST_TEMPLATE.md
fi

errors=$(mktemp)
packages=
trap 'rm -f "$errors" $packages' EXIT

# GitHub's heading slug: lowercase, drop everything that is not a Unicode letter, digit, space, hyphen or
# underscore, then replace spaces with hyphens. Python is used because Unicode categories stay correct in C/UTF-8
# locales, unlike sed's [[:alpha:]] under C.UTF-8.
python=$(command -v python3 || command -v python || true)
[ -n "$python" ] || {
    echo "check-docs: python is required to compute heading anchors" >&2
    exit 2
}
anchors_of() {
    grep -E '^#{1,6} ' "$1" | sed -E 's/^#{1,6}[[:space:]]+//' | PYTHONUTF8=1 "$python" -c '
import sys, unicodedata
for line in sys.stdin:
    text = line.rstrip("\r\n").strip().lower()
    slug = "".join(ch for ch in text if ch in " -_" or unicodedata.category(ch)[0] in "LN")
    print(slug.replace(" ", "-"))
'
}

for file in "$@"; do
    if [ ! -f "$file" ]; then
        echo "check-docs: missing file $file" >>"$errors"
        continue
    fi
    file_anchors=$(anchors_of "$file")
    links=$(grep -oE '\[[^]]*\]\([^)]*\)' "$file" || true)
    printf '%s\n' "$links" | while IFS= read -r link; do
        [ -n "$link" ] || continue
        target=$(printf '%s\n' "$link" | sed -E 's/^\[[^]]*\]\((.*)\)$/\1/')
        target=${target#<}
        target=${target%>}
        case "$target" in
            '' | http://* | https://* | mailto:*) continue ;;
        esac
        path=${target%%#*}
        anchor=
        case "$target" in
            *'#'*) anchor=${target#*#} ;;
        esac
        resolved=
        if [ -n "$path" ]; then
            case "$path" in
                /*) resolved=$path ;;
                *) resolved=$(dirname -- "$file")/$path ;;
            esac
            if [ ! -e "$resolved" ]; then
                echo "check-docs: $file: '$target' points at a missing path" >>"$errors"
                continue
            fi
        fi
        [ -n "$anchor" ] || continue
        if [ -n "$path" ]; then
            if [ -f "$resolved" ] && [ "${resolved##*.}" = "md" ]; then
                checked_anchors=$(anchors_of "$resolved")
            else
                continue
            fi
        else
            checked_anchors=$file_anchors
        fi
        if ! printf '%s\n' "$checked_anchors" | grep -Fxq -- "$anchor"; then
            echo "check-docs: $file: '#$anchor' matches no heading in ${path:-$file}" >>"$errors"
        fi
    done

    # A row whose cell count differs from its header shifts every column after it. Escaped pipes
    # belong to the cell text, and a fenced block is not a table even when a diagram starts with one.
    awk -v name="$file" '
        function cells(s,   t) {
            t = s
            gsub(/\\\|/, "", t)
            return gsub(/\|/, "|", t) - 1
        }
        /^[[:space:]]*```/ { fenced = !fenced; open = 0; next }
        fenced { next }
        /^[[:space:]]*\|/ {
            n = cells($0)
            if (!open) { columns = n; open = 1; next }
            if (n != columns) {
                printf "check-docs: %s:%d: table row has %d cells, header has %d\n", name, FNR, n, columns
            }
            next
        }
        { open = 0 }
    ' "$file" >>"$errors"
done

# Every package directory that holds Java sources needs a row in the package map. The row's first
# cell is the package path relative to its source root (`(root)` for files directly in the root
# package); the root package exists in the main and client source roots. The directory list is
# collected in one pass per source root and compared in one awk call, so the check adds no
# per-package process spawns.
package_map=architecture/PACKAGE_MAP.md
if [ -f "$package_map" ]; then
    packages=$(mktemp)
    for source_root in engine/src/main/java/dev/friendai src/main/java/dev/friendai src/client/java/dev/friendai/client; do
        find "$source_root" -type f -name '*.java' | awk -v root="$source_root/" '
            {
                d = $0
                if (index(d, root) == 1) d = substr(d, length(root) + 1)
                if (index(d, "/") == 0) d = "(root)"
                else sub(/\/[^\/]*$/, "", d)
                if (!(d in seen)) { seen[d] = 1; print d }
            }
        ' >>"$packages"
    done
    awk -v map="$package_map" '
        FNR == NR {
            if (match($0, /^\| `[^`]+` \|/)) {
                p = substr($0, 4, RLENGTH - 6)
                rows[p] = 1
            }
            next
        }
        !($0 in rows) { printf "check-docs: %s: package %s has no row\n", map, $0 }
    ' "$package_map" "$packages" >>"$errors"
    rm -f "$packages"
    packages=
fi

# The Claude harness loads skills from .claude/skills, so that tree mirrors .agents/skills file for file.
skills_dir=.agents/skills
mirror_dir=.claude/skills
if [ -d "$skills_dir" ]; then
    find "$skills_dir" -type f | while IFS= read -r file; do
        rel=${file#"$skills_dir"/}
        if [ ! -f "$mirror_dir/$rel" ] || ! cmp -s "$file" "$mirror_dir/$rel"; then
            echo "check-docs: $file is missing from or differs in $mirror_dir" >>"$errors"
        fi
    done
fi

if [ -s "$errors" ]; then
    cat "$errors" >&2
    exit 1
fi
printf 'check-docs: %s file(s) checked, links resolve and tables are well formed\n' "$#"
