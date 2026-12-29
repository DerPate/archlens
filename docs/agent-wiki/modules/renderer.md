---
type: Module
title: Renderer
description: Turns graph projections into Mermaid and LikeC4 diagram text via JStachio/Mustache templates, and fills the HTML graph viewer.
tags: [archlens, module]
resource: https://github.com/DerPate/archlens/tree/main/src/main/java/dev/dominikbreu/archlens/renderer
status: draft
generated: { by: claude-code/claude-opus-5-6, at: 2026-12-29T06:47:19Z }
verified: { by: human:dominik, at: 2026-09-17T00:00:00Z }
sources:
  - id: generated-architecture-md
    resource: output of scripts/self-doc.py (generated locally, not committed)
    title: Generated Architecture (self-doc)
---

# Renderer

**Package**: `dev.dominikbreu.archlens.renderer`

Java code (in `renderer`) handles graph queries, filtering, traversal, stable ordering, identifier allocation, and target-language escaping; typed presentation records under `renderer.template` carry that data into Mustache templates under `src/main/resources/templates/mermaid/` and `src/main/resources/templates/likec4/`, which own diagram syntax. One renderer class backs each `render_*`/`export_*` diagram tool — `MermaidCallFlowRenderer` for [call_flow](../tools/call-flow.md), `MermaidPipelineRenderer` for [render_pipeline](../tools/render-pipeline.md), `LikeC4ModelRenderer` for [export_likec4_model](../tools/export-likec4-model.md), and so on. JStachio's `JStacheType.STACHE` generates Java renderers at build time — there is no runtime template interpreter, so template-only changes still require a rebuild.[^generated-architecture-md]

`GraphViewerHtmlRenderer` uses no template. For [export_graph_viewer](../tools/export-graph-viewer.md) it puts the compressed graph into the page that `mvn package` builds from `viewer/` and embeds in the JAR. `mvn test` uses a stand-in page.

[^generated-architecture-md]: Generated Architecture (self-doc)
