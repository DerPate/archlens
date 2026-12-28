import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { expect, test } from '@playwright/test';

const RENDERER = resolve('../src/main/java/dev/dominikbreu/archlens/renderer/GraphViewerHtmlRenderer.java');

// Indented like the server's export, and with text that has to survive the embedding.
const GRAPH_JSON = JSON.stringify(
  {
    snapshot: {
      metadata: { includedNodeCount: 2, includedEdgeCount: 1 },
      nodes: [
        { id: 'shop.Main.kt', label: 'Component', name: 'Main.kt', properties: {} },
        { id: 'shop.Store', label: 'Component', name: "Store's \"new\"\nline \\ </script>", properties: {} }
      ],
      edges: [{ fromId: 'shop.Main.kt', toId: 'shop.Store', label: 'CALLS', properties: {} }]
    },
    projections: { pipelines: [] }
  },
  null,
  2
);

// The renderer uses only the JDK, so it compiles without Maven.
function renderExport(): string {
  const classes = mkdtempSync(join(tmpdir(), 'archlens-export-'));
  try {
    execFileSync('javac', ['-d', classes, RENDERER, resolve('tests/RenderExport.java')]);
    return execFileSync('java', ['-cp', classes, 'RenderExport'], {
      input: GRAPH_JSON,
      encoding: 'utf8'
    });
  } finally {
    rmSync(classes, { recursive: true, force: true });
  }
}

test('the page written by export_graph_viewer opens and shows its graph', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', (error) => errors.push(error.message));

  await page.setContent(renderExport());

  await expect(page.locator('#meta')).toContainText('2 visible nodes, 1 visible edges');
  await expect.poll(() => page.locator('#sigma-container canvas').count()).toBeGreaterThan(0);
  expect(errors).toEqual([]);
});
