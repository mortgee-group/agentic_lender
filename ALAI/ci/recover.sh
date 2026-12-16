#!/usr/bin/env bash
set -euo pipefail

log_status() {
  echo "$1" >&2
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    echo "$1" >> "$GITHUB_STEP_SUMMARY"
  fi
}

args=(--project="$PROJECT" --region="$REGION")
data=$(gcloud run services describe "$SERVICE" "${args[@]}" --format=json)

want="${EXPECTED_IMAGE:-}"
want="${want##*@}"
if [[ ! "$want" =~ ^sha256:[0-9a-f]{64}$ ]]; then
  log_status "Ambiguous recovery state: EXPECTED_IMAGE (${EXPECTED_IMAGE:-empty}) does not contain a valid sha256 digest; stopping for maintainer review."
  exit 1
fi

tag_matches=$(jq -c '[.status.traffic[]? | select(.tag=="candidate") | .revisionName | select(type=="string" and length>0)]' <<<"$data")
tag_count=$(jq -r 'length' <<<"$tag_matches")
tagged_rev=""
if [[ "$tag_count" == "1" ]]; then
  tagged_rev=$(jq -r '.[0]' <<<"$tag_matches")
elif [[ "$tag_count" != "0" ]]; then
  log_status "Ambiguous recovery state: multiple traffic entries ($tag_count) carry tag=candidate on $SERVICE; stopping for maintainer review."
  exit 1
fi

candidate_rev="${REVISION:-}"
if [[ -z "$candidate_rev" ]]; then
  if [[ -z "$tagged_rev" ]]; then
    log_status "Ambiguous recovery state: candidate REVISION output was lost and no candidate tag exists on $SERVICE; stopping for maintainer review."
    exit 1
  fi
  candidate_rev="$tagged_rev"
elif [[ -n "$tagged_rev" && "$tagged_rev" != "$candidate_rev" ]]; then
  log_status "Ambiguous recovery state: candidate REVISION ($candidate_rev) does not match service candidate tag ($tagged_rev); stopping for maintainer review."
  exit 1
fi

observed=$(gcloud run revisions describe "$candidate_rev" "${args[@]}" --format='value(status.imageDigest)')
if [[ "${observed##*@}" != "$want" ]]; then
  log_status "Ambiguous recovery state: revision $candidate_rev imageDigest (${observed:-empty}) does not match EXPECTED_IMAGE ($want); stopping for maintainer review."
  exit 1
fi

if [[ -z "${PREVIOUS:-}" ]]; then
  log_status "Failed bootstrap on $SERVICE (no previous revision; failed candidate: $candidate_rev). Withhold caller handoff. Maintainer action required: re-enable the Invoker IAM check on $SERVICE (gcloud run services update $SERVICE --project=$PROJECT --region=$REGION --invoker-iam-check) and confirm anonymous requests are rejected until fixed."
  exit 1
fi

active_traffic=$(jq -c '[.status.traffic[]? | select((.percent // 0) > 0)]' <<<"$data")
if jq -e --arg c "$candidate_rev" 'length == 1 and .[0].revisionName == $c and .[0].percent == 100' <<<"$active_traffic" >/dev/null; then
  if [[ "$candidate_rev" == "$PREVIOUS" ]]; then
    log_status "Ambiguous recovery state: failed candidate revision ($candidate_rev) is identical to PREVIOUS ($PREVIOUS); stopping for maintainer review."
    exit 1
  fi
  gcloud run services update-traffic "$SERVICE" "${args[@]}" --to-revisions="$PREVIOUS=100" --quiet
  data=$(gcloud run services describe "$SERVICE" "${args[@]}" --format=json)
  jq -e --arg p "$PREVIOUS" '[.status.traffic[]? | select((.percent // 0) > 0)] | length == 1 and .[0].revisionName == $p and .[0].percent == 100' <<<"$data" >/dev/null
  log_status "Restored 100% traffic on $SERVICE from failed candidate $candidate_rev to previous revision $PREVIOUS."
elif jq -e --arg p "$PREVIOUS" 'length == 1 and .[0].revisionName == $p and .[0].percent == 100' <<<"$active_traffic" >/dev/null; then
  log_status "Previous revision $PREVIOUS already receives 100% traffic on $SERVICE; leaving traffic routing untouched."
else
  observed_split=$(jq -c '[.[] | {revisionName, percent, tag}]' <<<"$active_traffic")
  log_status "Ambiguous traffic state on $SERVICE: expected 100% on $PREVIOUS or $candidate_rev, observed split $observed_split; stopping for maintainer review."
  exit 1
fi

current_candidate_tag=$(jq -r '[.status.traffic[]? | select(.tag=="candidate") | .revisionName | select(type=="string" and length>0)] | if length == 1 then .[0] else "" end' <<<"$data")
if [[ "$current_candidate_tag" == "$candidate_rev" && "$current_candidate_tag" != "$PREVIOUS" ]]; then
  gcloud run services update-traffic "$SERVICE" "${args[@]}" --remove-tags=candidate --quiet
  log_status "Removed candidate tag from failed revision $candidate_rev on $SERVICE."
fi
