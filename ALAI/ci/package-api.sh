#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 || -z "$1" ]]; then
  echo "Usage: bash ALAI/ci/package-api.sh OUTPUT_ARCHIVE_PATH" >&2
  exit 1
fi

out="$1"
if [[ -e "$out" || -L "$out" ]]; then
  echo "Error: output archive already exists: $out" >&2
  exit 1
fi

parent_dir="$(dirname "$out")"
mkdir -p "$parent_dir"
out_abs="$(cd "$parent_dir" && pwd)/$(basename "$out")"

repo_root="$(git rev-parse --show-toplevel)"

for path in app ai config.py requirements.txt Dockerfile model-release.json; do
  if ! git -C "$repo_root" cat-file -e "HEAD:ALAI/$path" 2>/dev/null; then
    echo "Error: required committed input missing in HEAD:ALAI/$path" >&2
    exit 1
  fi
done

cleanup() {
  if [[ "${ok:-0}" -ne 1 && -n "${out_abs:-}" ]]; then
    rm -f "$out_abs"
  fi
}
trap cleanup EXIT

git -C "$repo_root" archive --format=tar.gz --output="$out_abs" HEAD:ALAI -- \
  app ai config.py requirements.txt Dockerfile model-release.json

python - "$out_abs" <<'PY'
import pathlib
import sys
import tarfile

archive_path = sys.argv[1]
allowed_top_files = {"config.py", "requirements.txt", "Dockerfile", "model-release.json"}
allowed_top_dirs = {"app", "ai"}
allowed_inner_suffixes = {".py", ".yaml"}

seen_top_files = set()
seen_top_dirs = set()

with tarfile.open(archive_path, "r:gz") as tf:
    members = tf.getmembers()
    if not members:
        raise SystemExit("Error: archive is empty")

    for member in members:
        raw_name = member.name

        if member.issym() or member.islnk() or member.isdev() or member.ischr() or member.isblk() or member.isfifo():
            raise SystemExit(f"Error: disallowed special tar entry type: {raw_name}")

        if not (member.isfile() or member.isdir()):
            raise SystemExit(f"Error: entry is neither regular file nor directory: {raw_name}")

        if raw_name.startswith("/") or "\\" in raw_name:
            raise SystemExit(f"Error: disallowed path format: {raw_name}")

        norm_name = raw_name.rstrip("/")
        if not norm_name:
            raise SystemExit(f"Error: invalid empty archive entry name: {raw_name}")

        parts = norm_name.split("/")
        if any(p in ("", ".", "..") for p in parts):
            raise SystemExit(f"Error: disallowed path component in: {raw_name}")

        top = parts[0]

        if len(parts) == 1:
            if member.isdir():
                if top not in allowed_top_dirs:
                    raise SystemExit(f"Error: unexpected top-level directory: {raw_name}")
                seen_top_dirs.add(top)
            elif member.isfile():
                if top not in allowed_top_files:
                    raise SystemExit(f"Error: unexpected top-level file: {raw_name}")
                seen_top_files.add(top)
        else:
            if top not in allowed_top_dirs:
                raise SystemExit(f"Error: entry outside allowed directories: {raw_name}")
            seen_top_dirs.add(top)

            if member.isfile():
                filename = parts[-1]
                suffix = pathlib.PurePosixPath(filename).suffix
                if filename.startswith(".") or suffix not in allowed_inner_suffixes:
                    raise SystemExit(f"Error: disallowed file inside {top}/: {raw_name}")

missing_files = allowed_top_files - seen_top_files
if missing_files:
    raise SystemExit(f"Error: missing required top-level files: {sorted(missing_files)}")

missing_dirs = allowed_top_dirs - seen_top_dirs
if missing_dirs:
    raise SystemExit(f"Error: missing required top-level directories: {sorted(missing_dirs)}")
PY

ok=1
