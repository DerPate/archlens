import { execFileSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { gunzipSync } from 'node:zlib';
import { expect, test } from '@playwright/test';

const RENDERER = resolve('../src/main/java/dev/dominikbreu/archlens/renderer/GraphViewerHtmlRenderer.java');

// With text that has to survive the embedding.
const HOSTILE_NAME = 'Store\'s "new"\nline \\ </script><!-- $& ';
const GRAPH_JSON = JSON.stringify(
  {
    snapshot: {
      metadata: {
        includedNodeCount: 2,
        includedEdgeCount: 2,
        labels: { Component: 2 },
        edges: { CALLS: 2 }
      },
      nodes: [
        { id: 'shop.Main.kt', label: 'Component', name: 'Main.kt', properties: {} },
        { id: 'shop.Store', label: 'Component', name: HOSTILE_NAME, properties: {} }
      ],
      edges: [
        { fromId: 'shop.Main.kt', toId: 'shop.Store', label: 'CALLS', properties: {} },
        { fromId: 'shop.Main.kt', toId: 'shop.Store', label: 'CALLS', properties: { execution: 'launched' } }
      ]
    },
    projections: { pipelines: [] }
  },
  null,
  2
);

let directory: string;

// Builds the page as Maven does and fills it with the server's renderer, which uses only the JDK.
test.beforeAll(() => {
  directory = mkdtempSync(join(tmpdir(), 'archlens-export-'));
  execFileSync('npm', ['run', 'build:embed']);
  mkdirSync(join(directory, 'viewer'));
  copyFileSync('dist-embed/index.html', join(directory, 'viewer', 'index.html'));
  execFileSync('javac', ['-d', directory, RENDERER, resolve('tests/RenderExport.java')]);
  const page = execFileSync('java', ['-cp', directory, 'RenderExport'], { input: GRAPH_JSON });
  writeFileSync(join(directory, 'export.html'), page);
});

test.afterAll(() => rmSync(directory, { recursive: true, force: true }));

test('the page written by export_graph_viewer shows its graph without a server or network', async ({ page }) => {
  const errors: string[] = [];
  const requests: string[] = [];
  page.on('pageerror', (error) => errors.push(error.message));
  page.on('console', (message) => message.type() === 'error' && errors.push(message.text()));
  page.on('request', (request) => requests.push(request.url()));
  const url = pathToFileURL(join(directory, 'export.html')).href;

  await page.goto(url);

  await expect(page.getByText('2 nodes, 2 edges loaded')).toBeVisible();
  await expect(page.getByText(/2 visible nodes, 2 visible edges/)).toBeVisible();
  await expect.poll(() => page.locator('main.canvas canvas').count()).toBeGreaterThan(0);
  await expect(page.getByLabel('Neighborhood radius')).toHaveValue('1');
  const embedded = Buffer.from((await page.locator('#archlens-graph').textContent()) ?? '', 'base64');
  expect(JSON.parse(gunzipSync(embedded).toString()).snapshot.nodes[1].name).toBe(HOSTILE_NAME);
  expect(errors).toEqual([]);
  expect(requests).toEqual([url]);
});
