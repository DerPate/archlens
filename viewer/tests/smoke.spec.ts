import { expect, test } from '@playwright/test';
import type { GraphPayload } from '../src/graph/types';

// More nodes than the viewer's default limit of 350, so the limit is exercised.
function syntheticGraph(): GraphPayload {
  const nodes = Array.from({ length: 400 }, (_, i) => ({
    id: `component:${i}`,
    label: 'Component',
    name: `Component${i}`,
    properties: {}
  }));
  const edges = nodes.slice(1).map((node, i) => ({
    fromId: nodes[i].id,
    toId: node.id,
    label: 'CALLS',
    properties: {}
  }));
  const pipelineNodeIds = nodes.slice(0, 3).map((node) => node.id);

  return {
    snapshot: {
      metadata: {
        nodeCount: nodes.length,
        edgeCount: edges.length,
        includedNodeCount: nodes.length,
        includedEdgeCount: edges.length,
        truncated: false,
        labels: { Component: nodes.length },
        edges: { CALLS: edges.length }
      },
      nodes,
      edges
    },
    projections: {
      pipelines: [
        {
          id: 'chain:0',
          title: 'Sample pipeline',
          subtitle: '1 segment',
          rootEntrypointId: nodes[0].id,
          segments: [{ id: 'segment:0', index: 0, title: 'Sample segment', nodeIds: pipelineNodeIds }],
          segmentIds: ['segment:0'],
          nodeIds: pipelineNodeIds,
          edgeKeys: []
        }
      ]
    }
  };
}

test('loads exported graph data and renders the graph canvas', async ({ page }) => {
  const consoleErrors: string[] = [];
  page.on('console', (message) => {
    if (message.type() === 'error') consoleErrors.push(message.text());
  });

  await page.route('**/phoenix-graph.json', (route) => route.fulfill({ json: syntheticGraph() }));
  await page.goto('/');
  await expect(page.getByRole('heading', { name: 'ArchLens Graph Viewer' })).toBeVisible();
  await expect(page.getByText(/visible nodes, .* visible edges/)).toBeVisible();
  await expect(page.getByText(/Layout: fcose/)).toBeVisible();

  await page.locator('.pipeline-list button').first().click();
  await expect(page.getByText(/Layout: dagre LR/)).toBeVisible();
  await page.getByRole('button', { name: 'Show graph data' }).first().click();
  await expect(page.getByText(/350 visible nodes, .* visible edges/)).toBeVisible();
  await expect(page.getByText(/Layout: fcose/)).toBeVisible();

  const canvases = page.locator('main.canvas canvas');
  await expect.poll(() => canvases.count()).toBeGreaterThan(0);
  const firstCanvasBox = await canvases.first().boundingBox();
  expect(firstCanvasBox?.width).toBeGreaterThan(100);
  expect(firstCanvasBox?.height).toBeGreaterThan(100);

  expect(consoleErrors).toEqual([]);
});

test('names of nodes do not cover each other', async ({ page }) => {
  const component = { id: 'shop.Main.kt', label: 'Component', name: 'Main.kt', properties: {} };
  const entrypoints = ['Button.onClick', 'TextField.onValueChange', 'Checkbox.onCheckedChange', 'application'].map(
    (event) => ({ id: `shop.Main.kt#Screen$lambda1$lambda1:ui:${event}`, label: 'Entrypoint', properties: {} })
  );
  const graph = syntheticGraph();
  graph.snapshot.nodes = [component, ...entrypoints];
  graph.snapshot.metadata.labels = { Component: 1, Entrypoint: 4 };
  graph.snapshot.metadata.edges = { STARTS_AT: 4 };
  // The last one stays unconnected; such nodes are placed separately.
  graph.snapshot.edges = entrypoints
    .slice(0, 2)
    .map(({ id }) => ({ fromId: id, toId: component.id, label: 'STARTS_AT', properties: {} }));
  await page.route('**/phoenix-graph.json', (route) => route.fulfill({ json: graph }));
  await page.goto('/');

  for (const button of ['Calls', 'Relayout (high quality)']) {
    await page.getByRole('button', { name: button, exact: true }).click();
    await expect(page.getByText(/5 visible nodes.*Layout: fcose/)).toBeVisible();
    const overlaps = await page.locator('main.canvas').evaluate((container) => {
      const cy = (container as any)._cyreg.cy;
      const boxes = cy.nodes().map((node: any) => ({ id: node.id(), ...node.boundingBox({ includeOverlays: false }) }));
      return boxes.flatMap((a: any, i: number) =>
        boxes
          .slice(i + 1)
          .filter((b: any) => a.x1 < b.x2 && b.x1 < a.x2 && a.y1 < b.y2 && b.y1 < a.y2)
          .map((b: any) => `${a.id} / ${b.id}`)
      );
    });
    expect(overlaps, button).toEqual([]);
  }
});
