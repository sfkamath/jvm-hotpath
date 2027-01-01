#!/usr/bin/env bash
set -euo pipefail

report_dir=${1:-integration-tests-micronaut-5/target/site/jvm-hotpath}
output=${2:-"$report_dir/report-inspection.md"}

if ! command -v jq >/dev/null 2>&1; then
  printf 'jq is required\n' >&2
  exit 1
fi
if [[ ! -d "$report_dir" ]]; then
  printf 'Report directory not found: %s\n' "$report_dir" >&2
  exit 1
fi

json_files=()
jsonl_files=()
delta_files=()
snapshot=''
for artifact in "$report_dir"/*.json; do
  [[ -f "$artifact" ]] || continue
  json_files+=("$artifact")
  if jq -e 'type == "object" and (.files|type == "array") and (.measurements.runId|type == "string")' "$artifact" >/dev/null 2>&1; then
    snapshot=$artifact
  fi
done
for artifact in "$report_dir"/*.jsonl; do
  [[ -f "$artifact" ]] || continue
  jsonl_files+=("$artifact")
  if jq -se 'any(.[]; .kind == "delta")' "$artifact" >/dev/null 2>&1; then
    delta_files+=("$artifact")
  fi
done

{
  printf '# Hotpath report inspection\n\n'
  printf -- '- Report directory: `%s`\n' "$report_dir"
  printf -- '- JSON artifacts discovered: %s\n' "${#json_files[@]}"
  printf -- '- JSONL artifacts discovered: %s\n\n' "${#jsonl_files[@]}"

  printf '## Artifact inventory\n\n'
  printf '| File | Records | Record kinds/types | Top-level keys |\n|---|---:|---|---|\n'
  for artifact in "${json_files[@]}" "${jsonl_files[@]}"; do
    [[ -n "$artifact" && -f "$artifact" ]] || continue
    jq -s -r --arg file "${artifact##*/}" '
      (map(.kind // .type // empty)|unique) as $kinds
      | "| `\($file)` | \(length) | \(if ($kinds|length)==0 then "JSON object" else $kinds|join(", ") end) | `\((.[0] // {} | keys | join(", ")))` |"
    ' "$artifact"
  done
  printf '\n'

  if [[ -n "$snapshot" ]]; then
    printf '## Cumulative snapshot\n\n'
    printf '| File | Generated at (epoch ms) | State | Run ID | Watermark | Files | Files with hits | Hit total | Files with content | Files with inventory | Files with coverage |\n|---|---:|---|---|---:|---:|---:|---:|---:|---:|---:|\n'
    jq -r --arg name "${snapshot##*/}" '
      . as $r | ($r.measurements.runId // "") as $run
      | "| `\($name)` | \($r.generatedAt // "") | \($r.snapshotState // "") | `\($run)` | \($r.deltaWatermarks[$run] // 0) | \(($r.files // [])|length) | \([$r.files[]?|select((.counts // {}|length)>0)]|length) | \([$r.files[]?.counts[]?]|add // 0) | \([$r.files[]?|select(.content != null)]|length) | \([$r.files[]?|select((.instrumentedLineNumbers // [])|length>0)]|length) | \([$r.files[]?|select(.coveragePct != null or .instrumentedLines != null or .coveredLines != null)]|length) |"
    ' "$snapshot"
    printf '\n'
  fi

  for artifact in "${jsonl_files[@]}"; do
    printf '## `%s`\n\n' "${artifact##*/}"
    jq -sr '
      . as $rows
      | "Records: \($rows|length)"
        + (if any($rows[]; .kind == "delta") then
            "\n\n| Seq | Generated at (epoch ms) | Run ID | Reset | Files | Changed lines | Hits | Files with content | Files with inventory | Files with coverage |\n|---:|---:|---|---|---:|---:|---:|---:|---:|---:|\n"
            + ([$rows[]|select(.kind == "delta")|. as $r|($r.files // []) as $files|"| \($r.sequence // "") | \($r.generatedAt // "") | `\($r.runId // "")` | \($r.reset // false) | \($files|length) | \([$files[].counts // {}|length]|add // 0) | \([$files[].counts[]?]|add // 0) | \([$files[]|select(.content != null)]|length) | \([$files[]|select((.instrumentedLineNumbers // [])|length>0)]|length) | \([$files[]|select(.coveragePct != null or .instrumentedLines != null or .coveredLines != null)]|length) |"]|join("\n"))
          elif any($rows[]; (.files|type)=="array") then "\n\nFile-bearing records: \([$rows[]|select((.files|type)=="array")]|length)"
          else "" end)
    ' "$artifact"
    printf '\n\n'

    # Any JSONL record with a files array is expanded, regardless of filename or kind.
    if jq -se 'any(.[]; (.files|type)=="array")' "$artifact" >/dev/null 2>&1; then
      printf '### Per-file rows\n\n'
      printf '| Kind | Seq | Project | Path | Changed lines | Hits | Content | Inventory lines | Coverage |\n|---|---:|---|---|---:|---:|---|---:|---:|\n'
      jq -r '
        . as $record
        | ($record.files // [])[]
        | "| \($record.kind // $record.type // "") | \($record.sequence // "") | \(.project // "") | `\(.path // "")` | \((.counts // {}|length)) | \([.counts[]?]|add // 0) | \(if .content == null then "missing" else "present" end) | \((.instrumentedLineNumbers // []|length)) of \(.instrumentedLines // "?") | \(.coveragePct // "?") |"
      ' "$artifact"
      printf '\n'
    fi

    # Generic record-specific anomaly checks by data shape, independent of the filename.
    if jq -se 'any(.[]; .kind == "delta")' "$artifact" >/dev/null 2>&1; then
      jq -sr '
        [.[]|select(.kind=="delta")] as $rows
        | ($rows|sort_by(.runId,.sequence)) as $ordered
        | ([$ordered[].files[]? | "\(.project // ""):\(.path // "")"]|group_by(.)|map(select(length>1))|length) as $duplicate_files
        | ([$rows[].files[]?|select(.content==null)]|length) as $no_content
        | ([$rows[].files[]?|select(((.instrumentedLineNumbers // [])|length)>0 or .instrumentedLines!=null or .coveredLines!=null or .coveragePct!=null)]|length) as $metadata
        | "### Delta checks\n\n- Records: \($rows|length); runs: \([$rows[].runId]|unique|length)\n- Sequence order by run: `\([$ordered[].sequence]|tojson)`\n- Duplicate project/path rows across records: \($duplicate_files)\n- File rows without source content: \($no_content)\n- File rows with inventory/coverage values: \($metadata)"
      ' "$artifact"
      printf '\n\n'
    fi
  done

  # Deltas are per run, so each run is compared with its own cumulative figures: the contribution
  # file in append mode, otherwise the snapshot. A merged snapshot sums every run.
  if [[ -n "$snapshot" && ${#delta_files[@]} -gt 0 ]]; then
    printf '## Snapshot-to-delta consistency\n\n'
    printf '| Run ID | Delta records | Latest sequence | Watermark | Cumulative hits | Delta hits | Result |\n|---|---:|---:|---:|---:|---:|---|\n'
    while IFS= read -r run; do
      cumulative="${snapshot%.json}-runs/$run.json"
      [[ -f "$cumulative" ]] || cumulative=$snapshot
      jq -sr --arg run "$run" --slurpfile cumulative "$cumulative" '
        ($cumulative[0]) as $s
        | [.[]|select(.kind=="delta" and .runId==$run)] as $rows
        | ($rows|map(.sequence)|max // 0) as $latest
        | ($s.deltaWatermarks[$run] // 0) as $watermark
        | ([$s.files[]?.counts[]?]|add // 0) as $cumulative_hits
        | ([$rows[].files[]?.counts[]?]|add // 0) as $delta_hits
        | "| `\($run)` | \($rows|length) | \($latest) | \($watermark) | \($cumulative_hits) | \($delta_hits) | \(if $latest==$watermark and $cumulative_hits==$delta_hits then "MATCH" else "CHECK" end) |"
      ' "${delta_files[@]}"
    done < <(jq -r 'select(.kind=="delta")|.runId' "${delta_files[@]}" | sort -u)
    printf '\n'
  fi
} > "$output"

printf 'Wrote %s\n' "$output"
