---
type: MCP Tool
title: get_index_diagnostics
description: Report how complete the indexed graph is, what failed, and what the analysis does not cover.
tags: [archlens, mcp-tool]
resource: https://github.com/DerPate/archlens/blob/main/src/main/java/dev/dominikbreu/archlens/mcp/tools/GetIndexDiagnosticsTool.java
status: draft
generated: { by: claude-code/claude-opus-5-6, at: 2026-12-25T00:00:00Z }
sources:
  - id: tools-md
    resource: https://github.com/DerPate/archlens/blob/main/docs/TOOLS.md
    title: MCP Tool And Prompt Reference
---

# `get_index_diagnostics`

Report how complete the indexed graph is, what failed, and what the analysis does not cover.

**Arguments**, all optional: `module`, `language`, `severity`, `category`, `limit`.

Returns the snapshot's status, files covered per module and language, problems, versions, stage timings and
limitations. Call it when `index_workspace` returned `partial`, or before concluding that something missing does
not exist.

Implemented by [`GetIndexDiagnosticsTool`](../modules/mcp-tools.md). See the full reference in
[MCP Tool And Prompt Reference](../../TOOLS.md).[^tools-md]

[^tools-md]: MCP Tool And Prompt Reference
