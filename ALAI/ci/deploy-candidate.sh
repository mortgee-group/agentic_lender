#!/usr/bin/env bash
set -euo pipefail
g=(--project="$PROJECT" --region="$REGION")
flags=()
if [[ -n "$PREVIOUS" ]]; then flags+=(--no-traffic); fi
gcloud run deploy "$SERVICE" "${g[@]}" --platform=managed --image="$IMAGE_REF" \
  --service-account="$RUNTIME_SA" --ingress=all --no-invoker-iam-check --port=8080 \
  --cpu=1 --memory=2Gi --cpu-throttling --min=0 --max=1 --concurrency=1 --timeout=240s \
  --update-secrets="GROQ_API_KEY=alai-groq-key:$GROQ_VERSION" \
  --update-env-vars="ALWEB_ORIGIN=$WEB_ORIGIN" --tag=candidate "${flags[@]}" --quiet
data=$(gcloud run services describe "$SERVICE" "${g[@]}" --format=json)
jq -e 'any(.status.conditions[]; .type=="Ready" and .status=="True")' <<<"$data" >/dev/null
r=$(jq -er '.status.traffic[] | select(.tag=="candidate") | .revisionName' <<<"$data")
url=$(jq -er '.status.traffic[] | select(.tag=="candidate") | .url' <<<"$data")
base=$(jq -er '.status.url' <<<"$data")
[[ -n "$r" && "$url" == https://* && "$base" == https://* ]]
printf 'revision=%s\ncandidate_url=%s\nservice_url=%s\n' "$r" "$url" "$base" >> "$GITHUB_OUTPUT"
