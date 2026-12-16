#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 || -z "$1" ]]; then
  echo "Usage: bash ALAI/ci/fetch-models.sh DEST" >&2
  exit 1
fi

dest="$1"
if [[ -e "$dest" || -L "$dest" ]]; then
  echo "Error: destination already exists: $dest" >&2
  exit 1
fi

: "${GITHUB_REPOSITORY:?GITHUB_REPOSITORY must be set}"

if [[ -f "ALAI/model-release.json" ]]; then
  lock_file="ALAI/model-release.json"
else
  script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
  lock_file="${script_dir}/../model-release.json"
fi

tag="$(jq -er '.tag | select(type == "string")' "$lock_file")"
knn_sha256="$(jq -er '.knn_sha256 | select(type == "string")' "$lock_file")"
rf_sha256="$(jq -er '.rf_sha256 | select(type == "string")' "$lock_file")"

if [[ ! "$tag" =~ ^models-v[1-9][0-9]*$ ]]; then
  echo "Error: invalid tag format: $tag" >&2
  exit 1
fi

if [[ ! "$knn_sha256" =~ ^[a-f0-9]{64}$ ]]; then
  echo "Error: invalid knn_sha256 format" >&2
  exit 1
fi

if [[ ! "$rf_sha256" =~ ^[a-f0-9]{64}$ ]]; then
  echo "Error: invalid rf_sha256 format" >&2
  exit 1
fi

parent_dir="$(dirname "$dest")"
mkdir -p "$parent_dir"

tmp="$(mktemp -d "${parent_dir}/.fetch-models.XXXXXX")"
cleanup() {
  if [[ -n "${tmp:-}" && -d "$tmp" ]]; then
    rm -rf "$tmp"
  fi
}
trap cleanup EXIT

for name in daft_housing_model_knn.joblib daft_housing_model_rf.joblib; do
  case "$name" in
    daft_housing_model_knn.joblib)
      expected_sha="$knn_sha256"
      ;;
    daft_housing_model_rf.joblib)
      expected_sha="$rf_sha256"
      ;;
  esac

  gh release download "$tag" --repo "$GITHUB_REPOSITORY" --pattern "$name" --dir "$tmp"

  file_path="${tmp}/${name}"
  if [[ ! -f "$file_path" || -L "$file_path" || ! -s "$file_path" ]]; then
    echo "Error: downloaded file missing or empty: $name" >&2
    exit 1
  fi

  actual_sha="$(sha256sum "$file_path" | awk '{print $1}')"
  if [[ "$actual_sha" != "$expected_sha" ]]; then
    echo "Error: SHA-256 mismatch for $name (expected $expected_sha, got $actual_sha)" >&2
    exit 1
  fi
done

if [[ -e "$dest" || -L "$dest" ]]; then
  echo "Error: destination already exists: $dest" >&2
  exit 1
fi

mv "$tmp" "$dest"
tmp=""
