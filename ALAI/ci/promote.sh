#!/usr/bin/env bash
set -euo pipefail
args=(--project="$PROJECT" --region="$REGION")
tip=$(gh api "repos/$GITHUB_REPOSITORY/git/ref/heads/main" --jq .object.sha)
if [[ "$tip" != "$GITHUB_SHA" ]]; then
  echo 'promoted=false' >> "$GITHUB_OUTPUT"
  echo 'Superseded before promotion' >> "$GITHUB_STEP_SUMMARY"
  exit 0
fi
data=$(gcloud run services describe "$SERVICE" "${args[@]}" --format=json)
jq -e --arg r "$REVISION" 'any(.status.traffic[]; .tag=="candidate" and .revisionName==$r)' <<<"$data" >/dev/null
observed=$(gcloud run revisions describe "$REVISION" "${args[@]}" --format='value(status.imageDigest)')
want=${IMAGE_REF##*@}
[[ "$want" == sha256:* && "${observed##*@}" == "$want" ]]
gcloud run services update-traffic "$SERVICE" "${args[@]}" --to-revisions="$REVISION=100" --quiet
echo 'promoted=true' >> "$GITHUB_OUTPUT"
