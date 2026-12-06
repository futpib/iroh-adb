#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tags=$(mktemp)
trap 'rm -f "$tags"' EXIT
page=1
release_repository=${IROH_ADB_RELEASE_REPOSITORY:-${GITHUB_REPOSITORY:-futpib/iroh-adb}}
while :; do
    releases=$(curl --fail --silent --show-error \
        "https://api.github.com/repos/$release_repository/releases?per_page=100&page=$page")
    jq -r '.[].tag_name' <<< "$releases" >> "$tags"
    if (( $(jq 'length' <<< "$releases") < 100 )); then break; fi
    page=$((page + 1))
done
version=$(scripts/android-version.sh "$tags")
while IFS='=' read -r key value; do
    case "$key" in
        name) version_name=$value ;;
        code) version_code=$value ;;
    esac
done <<< "$version"
printf 'Building Iroh ADB %s+%s\n' "$version_name" "$version_code"
target=(--target-platform android-arm64)
for argument in "$@"; do
    if [[ "$argument" == --target-platform || "$argument" == --target-platform=* ]]; then target=(); fi
done
"${FLUTTER:-flutter}" build apk --release "${target[@]}" \
    --build-name="$version_name" --build-number="$version_code" "$@"
