# ArchLens Graph Viewer

Svelte/Cytoscape viewer for architecture graphs exported by the MCP server.

It is used in two ways:

- `export_graph_viewer` writes it as a single HTML file with the graph embedded.
  `mvn package` builds that page with `npm run build:embed`.
- As a web app that loads graph JSON, described below.

## Export Data

After indexing a workspace, call `export_graph_data` and write the output into
`viewer/public/phoenix-graph.json` or another JSON path:

```json
{
  "outputPath": "viewer/public/phoenix-graph.json",
  "limit": 5000
}
```

## Run

```sh
npm install
npm run dev
```

By default the app tries to load `/phoenix-graph.json`. You can also load a file
with the file picker or pass a URL:

```text
http://localhost:5173/?graph=/phoenix-graph.json
```

The viewer does not interpret architecture facts. It only filters and visualizes
raw node labels, edge labels, IDs, names, and properties from the exported graph.

One line stands for all edges of the same kind between two nodes. Dashed lines
are uncertain relations. Orange lines are code that does not run as part of its
caller, such as a launched coroutine or a registered callback. Edges from a node
to itself are only drawn if they are dashed or orange.

## Test

```sh
npm test
npm run check
npm run smoke
```

The smoke test also renders the exported page and needs a JDK on the path.

Newer exports also include `projections.pipelines`. Those projections are
viewer-ready indexes derived from the raw graph by the MCP server, so the viewer
can show pipeline rows and focused slices without parsing synthetic IDs like
`chain:12`.
