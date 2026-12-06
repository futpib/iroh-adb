#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version_code=$(sed -nE 's/^version: .*\+([0-9]+)[[:space:]]*$/\1/p' pubspec.yaml)
version_code=$((10#$version_code))
while IFS= read -r tag || [[ -n "$tag" ]]; do
    if [[ "$tag" =~ \+([0-9]+)$ ]]; then
        digits=${BASH_REMATCH[1]}
        if (( ${#digits} > 10 )); then
            printf 'Android version code limit reached\n' >&2
            exit 1
        fi
        previous_code=$((10#$digits))
        if (( previous_code > version_code )); then version_code=$previous_code; fi
    fi
done < "${1:?Pass a file containing published release tags}"
version_code=$((version_code + 1))
if (( version_code > 2100000000 )); then
    printf 'Android version code limit reached\n' >&2
    exit 1
fi
version_name=$(date -u +'%y.%m.%d.%H.%M')
printf 'name=%s\ncode=%s\ntag=%s+%s\n' "$version_name" "$version_code" "$version_name" "$version_code"
