---
type: MCP Tool
title: export_graph_viewer
description: Write a single HTML file for visually debugging the detected architecture graph.
tags: [archlens, mcp-tool]
resource: https://github.com/DerPate/archlens/blob/main/src/main/java/dev/dominikbreu/archlens/mcp/tools/ExportGraphViewerTool.java
status: draft
generated: { by: claude-code/claude-opus-5-6, at: 2026-12-29T06:45:40Z }
verified:
  - { by: human:dominik, at: 2026-09-17T00:00:00Z }
  - { by: human:dominik, at: 2026-11-22T16:50:12Z }
sources:
  - id: tools-md
    resource: https://github.com/DerPate/archlens/blob/main/docs/TOOLS.md
    title: MCP Tool And Prompt Reference
---

# `export_graph_viewer`

Write a single HTML file for visually debugging the detected architecture graph. It works offline.

**Arguments**: `outputPath` (default `docs/GRAPH_VIEWER.html`), `limit` (by default everything is exported; with a limit, nothing is kept without what it belongs to).

Embeds the same payload as [export_graph_data](export-graph-data.md) in the viewer app from `viewer/`, with pipelines, quick views, filters, search, and raw property inspection. Dashed lines are uncertain relations; orange lines are code that does not run as part of its caller.

The graph is stored in the page as gzip in Base64 and unpacked by the browser, which must be from 2023 or later. The HTML file can therefore not be searched as text; use [export_graph_data](export-graph-data.md) for readable JSON.

Implemented by [`ExportGraphViewerTool`](../modules/mcp-tools.md), backed by the [cache](../modules/cache.md) module. See the full reference in [MCP Tool And Prompt Reference](../../TOOLS.md).[^tools-md]

[^tools-md]: MCP Tool And Prompt Reference
