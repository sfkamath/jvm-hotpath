#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 4 ]; then
  echo "Usage: compare-project-graphs.sh <maven-graph> <maven-report> <gradle-graph> <gradle-report>" >&2
  exit 2
fi

if ! command -v jq >/dev/null 2>&1; then
  echo "Project graph consistency failed: jq is required" >&2
  exit 2
fi

MAVEN_GRAPH=$1
MAVEN_REPORT=$2
GRADLE_GRAPH=$3
GRADLE_REPORT=$4

for input in "$MAVEN_GRAPH" "$MAVEN_REPORT" "$GRADLE_GRAPH" "$GRADLE_REPORT"; do
  if [ ! -f "$input" ]; then
    echo "Project graph consistency failed: file not found: $input" >&2
    exit 1
  fi
  if ! jq -e . "$input" >/dev/null 2>&1; then
    echo "Project graph consistency failed: invalid JSON: $input" >&2
    exit 1
  fi
done

# jq expands these variables; the shell must leave them untouched.
# shellcheck disable=SC2016
JQ_VISIBLE_GRAPH='
  .[0] as $graph
  | .[1] as $report
  | def fail($message): error($message);
    def resolve_node($source):
      [$graph.nodes[] | select(.project == $source)] as $exact
      | if ($exact | length) == 1 then
          $exact[0]
        else
          [
            $graph.nodes[]
            | select(.role == "dependency" and (.project | type) == "string")
            | . as $node
            | select($source | startswith($node.project + "-"))
          ] as $candidates
          | ($candidates | map(.project | length) | max // 0) as $longest_length
          | [$candidates[] | select((.project | length) == $longest_length)] as $longest
          | if ($longest | length) == 1 then
              $longest[0]
            else
              fail("Could not map source project '\''" + $source + "'\'' to a graph node")
            end
        end;
    [
      $report.files[]?
      | .project
      | select(. != null and . != "" and . != "unknown")
    ]
    | unique as $source_projects
    | if ($source_projects | length) < 2 then
        fail($report_path + " does not contain the app and configured dependency source projects")
      else
        [$source_projects[] | resolve_node(.)] as $source_nodes
        | ($source_nodes | map(.id)) as $visible_ids
        | [
            $graph.edges[]? as $edge
            | select(
                any($visible_ids[]; . == $edge.from)
                and any($visible_ids[]; . == $edge.to)
              )
            | [$graph.nodes[] | select(.id == $edge.from)][0] as $from
            | [$graph.nodes[] | select(.id == $edge.to)][0] as $to
            | select($from != null and $to != null)
            | ($from.project + "->" + $to.project)
          ]
          | unique
          | sort as $edges
        | [$graph.nodes[] | select(.id == $graph.root)] as $roots
        | if (($roots | length) != 1) or ((any($visible_ids[]; . == $roots[0].id)) | not) then
            fail($graph_path + " root is not represented by the source-backed report files")
          else
            {
              projects: ($source_nodes | map(.project) | unique | sort),
              edges: $edges,
              root: $roots[0].project
            }
          end
      end
'

visible_graph() {
  local graph_path=$1
  local report_path=$2

  if ! jq -e '.projectGraph != null' "$report_path" >/dev/null; then
    echo "$report_path does not contain an embedded project graph" >&2
    return 1
  fi

  if ! jq -e --slurpfile sidecar "$graph_path" '.projectGraph == $sidecar[0]' "$report_path" >/dev/null; then
    echo "$report_path embedded project graph differs:" >&2
    echo "Sidecar: $(jq -cS . "$graph_path")" >&2
    echo "Report:  $(jq -cS .projectGraph "$report_path")" >&2
    return 1
  fi

  jq -cS -s \
    --arg graph_path "$graph_path" \
    --arg report_path "$report_path" \
    "$JQ_VISIBLE_GRAPH" \
    "$graph_path" "$report_path"
}

assert_same() {
  local label=$1
  local maven=$2
  local gradle=$3
  if [ "$maven" != "$gradle" ]; then
    echo "$label differs:" >&2
    echo "Maven:  $maven" >&2
    echo "Gradle: $gradle" >&2
    return 1
  fi
}

if ! MAVEN_VISIBLE=$(visible_graph "$MAVEN_GRAPH" "$MAVEN_REPORT"); then
  echo "Project graph consistency failed" >&2
  exit 1
fi
if ! GRADLE_VISIBLE=$(visible_graph "$GRADLE_GRAPH" "$GRADLE_REPORT"); then
  echo "Project graph consistency failed" >&2
  exit 1
fi

MAVEN_PROJECTS=$(jq -c '.projects' <<<"$MAVEN_VISIBLE")
GRADLE_PROJECTS=$(jq -c '.projects' <<<"$GRADLE_VISIBLE")
MAVEN_EDGES=$(jq -c '.edges' <<<"$MAVEN_VISIBLE")
GRADLE_EDGES=$(jq -c '.edges' <<<"$GRADLE_VISIBLE")
MAVEN_ROOT=$(jq -c '.root' <<<"$MAVEN_VISIBLE")
GRADLE_ROOT=$(jq -c '.root' <<<"$GRADLE_VISIBLE")

if ! assert_same "source-backed project set" "$MAVEN_PROJECTS" "$GRADLE_PROJECTS" \
  || ! assert_same "source-backed dependency edges" "$MAVEN_EDGES" "$GRADLE_EDGES" \
  || ! assert_same "application project" "$MAVEN_ROOT" "$GRADLE_ROOT"; then
  echo "Project graph consistency failed" >&2
  exit 1
fi

if ! jq -e '
  .root as $root
  | any(.edges[]; startswith($root + "->") and . != ($root + "->" + $root))
' <<<"$MAVEN_VISIBLE" >/dev/null; then
  echo "Project graph consistency failed: the repository fixture did not produce a visible application-to-dependency edge" >&2
  exit 1
fi

echo "Project graph consistency passed"
echo "  source projects: $(jq -r '.projects | join(", ")' <<<"$MAVEN_VISIBLE")"
echo "  visible edges:   $(jq -r '.edges | join(", ")' <<<"$MAVEN_VISIBLE")"
