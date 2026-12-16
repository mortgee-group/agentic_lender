#!/usr/bin/env bash
set -euo pipefail
tip=$(gh api "repos/$GITHUB_REPOSITORY/git/ref/heads/main" --jq .object.sha)
if [[ "$tip" != "$GITHUB_SHA" ]]; then
  echo 'current=false' >> "$GITHUB_OUTPUT"
  exit 0
fi
records=$(gcloud run services list --project="$PROJECT" --region="$REGION" --platform=managed --format=json)
count=$(jq -er --arg n "$SERVICE" '[.[] | select(.metadata.name==$n)] | length' <<<"$records")
previous=''
if [[ "$count" == 1 ]]; then
  data=$(gcloud run services describe "$SERVICE" --project="$PROJECT" --region="$REGION" --format=json)
  previous=$(jq -er '[.status.traffic[] | select((.percent // 0)>0)] | if length==1 and .[0].percent==100 then .[0].revisionName // error("no revision") else error("split traffic") end' <<<"$data")
elif [[ "$count" != 0 ]]; then
  exit 1
fi
printf 'current=true\nprevious=%s\n' "$previous" >> "$GITHUB_OUTPUT"
