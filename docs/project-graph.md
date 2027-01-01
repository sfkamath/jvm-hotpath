# Project graph and source tree

```mermaid
flowchart LR
  M[Maven resolved graph] --> G[execution-project-graph.json]
  D[Gradle resolved graph] --> G
  G --> A[Agent embeds projectGraph]
  S[sourcepath] --> F[Report files with source projects]
  A --> U[Report UI]
  F --> U
  U --> P[Source-scoped graph projection]
  P --> T[Project and file tree]
```

The sidecar contains complete build metadata. `sourcepath` remains the visibility boundary.

## Contract

```mermaid
flowchart TD
  A[application<br/>role: application] --> L[library<br/>role: dependency]
  A --> M[micronaut-core<br/>role: dependency]
```

| Field | Meaning |
|---|---|
| `root` | Application node ID |
| `nodes[].id` | Build-tool identity |
| `nodes[].project` | Canonical source-project label; versioned source-archive labels are mapped to it |
| `nodes[].name` | Build-tool display name |
| `nodes[].role` | `application` or `dependency` |
| `edges[].from → to` | Project depends on project |

Maven reconstructs edges from resolved artifact trails and direct dependencies. Gradle walks the
first available resolved configuration: `runtimeClasspath`, `testRuntimeClasspath`, then
`compileClasspath`.

## Source-scoped projection

```mermaid
flowchart LR
  subgraph DAG[Complete build DAG]
    A[application] --> L[library]
    A --> C[micronaut-core]
  end
  subgraph Sources[Configured source projects]
    AS[application]
    LS[library]
  end
  DAG --> Filter[Keep source-backed nodes and visible-to-visible edges]
  Sources --> Filter
  Filter --> Tree
  subgraph Tree[Rendered tree]
    AT[application] --> AF[application source files]
    AT --> LT[library]
    LT --> LF[library source files]
  end
```

`micronaut-core` remains graph metadata and is not rendered. If a source project has multiple
visible parents, the tree renders it once under the earliest graph-ranked parent. Reports without
`projectGraph` retain the existing source-file tree behavior.
