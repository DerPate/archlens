---
type: Module
title: MCP Tools
description: The 25 tool classes exposed through tools/list and tools/call.
tags: [archlens, module]
resource: https://github.com/DerPate/archlens/tree/main/src/main/java/dev/dominikbreu/archlens/mcp/tools
status: draft
generated: { by: claude-code/claude-opus-5-6, at: 2026-12-29T06:47:19Z }
verified: { by: human:dominik, at: 2026-09-17T00:00:00Z }
---

# MCP Tools

**Package**: `dev.dominikbreu.archlens.mcp.tools`

One class per MCP tool (see [MCP Tools](../tools/index.md) for the full catalog) plus shared support types: `ToolArgs`, `ToolResult`, `ExportTarget` (where exports may write), and `GraphExportJson` (the graph export payload). The `question` subpackage holds the answerers behind [answer_architecture_question](../tools/answer-architecture-question.md).
