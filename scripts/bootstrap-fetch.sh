#!/bin/sh
# Start one fetch job and wait until it ends. Exit 0 when the job is DONE or saved at least one image.
set -eu

URL="${FETCHER_URL:-http://localhost:8080}"
# 3600 polls of 5 s is 5 hours, so the loop never ends before the job does
MAX_POLLS="${MAX_POLLS:-3600}"

response=$(curl -sS -f -X POST "$URL/api/fetch-jobs")
job_id=$(printf '%s' "$response" | sed -n 's/.*"jobId" *: *"\([^"]*\)".*/\1/p')
if [ -z "$job_id" ]; then
  echo "No jobId in response: $response" >&2
  exit 1
fi
echo "Started fetch job $job_id"

polls=0
while [ "$polls" -lt "$MAX_POLLS" ]; do
  status_json=$(curl -sS -f "$URL/api/fetch-jobs/$job_id")
  status=$(printf '%s' "$status_json" | sed -n 's/.*"status" *: *"\([A-Z_]*\)".*/\1/p' | head -n 1)
  echo "Status: $status"
  case "$status" in
    DONE) exit 0 ;;
    FAILED | RATE_LIMITED)
      # the totals come before the first nested object, the per-class counts come after it
      saved=$(printf '%s' "$status_json" | sed -n 's/^[^{]*{[^{]*"saved" *: *\([0-9]*\).*/\1/p')
      existing=$(printf '%s' "$status_json" | sed -n 's/^[^{]*{[^{]*"existing" *: *\([0-9]*\).*/\1/p')
      if [ $((${saved:-0} + ${existing:-0})) -gt 0 ]; then
        echo "Job ended with $status but images exist. Continue with partial data. Rerun to fetch the rest." >&2
        exit 0
      fi
      echo "Job ended with $status and no image: $status_json" >&2
      exit 1
      ;;
  esac
  polls=$((polls + 1))
  sleep 5
done
echo "Job did not finish in time" >&2
exit 1
