---
type: Module
title: Cache
description: Projects the indexed ArchitectureModel into a property graph, keeps it on disk, and answers all queries from it.
tags: [archlens, module]
resource: https://github.com/DerPate/archlens/tree/main/src/main/java/dev/dominikbreu/archlens/cache
status: draft
generated: { by: claude-code/claude-opus-5-6, at: 2026-12-29T06:47:19Z }
verified: { by: human:dominik, at: 2026-09-17T00:00:00Z }
---

# Cache

**Package**: `dev.dominikbreu.archlens.cache`

The graph is the only thing that outlives indexing: `GraphProjector` turns the `ArchitectureModel` into the graph in `GraphStore`, and the model is then discarded. `ModelCache` holds the graph that queries read, and `SnapshotStore` keeps the latest complete and the latest partial snapshot of each workspace on disk. Tools and renderers read through `GraphQuery` only.

- `ComponentClassifier` and `ArchitectureRelevanceScorer` compute the component roles and the `workflowRelevant`, `businessRelevant`, and `architecturalWeight` properties that [query_architecture_graph](../tools/query-architecture-graph.md) filters on.
- `EvidenceNormalizer` gives source evidence and confidence the same property names on all nodes and edges.
- `SnapshotSelection` chooses the nodes of [export_graph_data](../tools/export-graph-data.md) and [export_graph_viewer](../tools/export-graph-viewer.md), and `GraphDataProjection` adds the pipeline summaries for viewers.
- `TraversalRecorder` captures the executed graph traversals for the [Dashboard](dashboard.md). It is inactive when an MCP client calls a tool.
