import cytoscape from 'cytoscape';
import { describe, expect, it } from 'vitest';
import { buildElements, syncElements } from './layout';
import type { GraphEdge, GraphNode } from './types';

const nodes: GraphNode[] = ['a', 'b'].map((id) => ({ id, label: 'Component', name: id, properties: {} }));

function call(properties: Record<string, unknown>, label = 'CALLS'): GraphEdge {
  return { fromId: 'a', toId: 'b', label, properties };
}

function drawn(...edges: GraphEdge[]) {
  return buildElements(nodes, edges, ['Component'])
    .map((element) => ({ classes: element.classes, ...element.data }))
    .filter((data) => 'source' in data) as Array<Record<string, any>>;
}

it('lets names wrap only between their parts', () => {
  const entrypoint: GraphNode = { id: 'shop.Main.kt#Screen$lambda1:ui:Button.onClick', label: 'Entrypoint', properties: {} };

  const [drawnNode] = buildElements([entrypoint], [], ['Entrypoint']);

  expect(drawnNode.data.label.split('\u200b')).toEqual(['Main.', 'kt.', 'Screen', '$lambda1 ui Button.', 'onClick']);
});

describe('drawn edges', () => {
  it('draws calls of the same kind as one line that keeps all of them', () => {
    const first = call({ toMethod: 'save' });
    const second = call({ toMethod: 'load' });

    const lines = drawn(first, second);

    expect(lines).toHaveLength(1);
    expect(lines[0].raw).toEqual([first, second]);
    expect(lines[0].label).toBe('CALLS ×2');
  });

  it('keeps a launched call apart from a direct one', () => {
    const lines = drawn(call({}), call({ execution: 'launched' }));

    expect(lines.map((line) => line.classes)).toEqual(['', 'later']);
    expect(new Set(lines.map((line) => line.id)).size).toBe(2);
  });

  it.each([
    [{ resolution: 'resolved', ambiguous: false }, ''],
    [{ resolution: 'inferred', ambiguous: true }, 'uncertain'],
    [{ resolution: 'unresolved' }, 'uncertain'],
    [{ ambiguous: true }, 'uncertain'],
    [{ execution: 'suspending' }, ''],
    [{ execution: 'composed' }, ''],
    [{ execution: 'deferred' }, 'later'],
    [{ execution: 'launched', ambiguous: true }, 'uncertain later']
  ])('marks %j as "%s"', (properties, classes) => {
    expect(drawn(call(properties))[0].classes).toBe(classes);
  });

  it('draws a line from a node to itself only if it is marked', () => {
    const within = (properties: Record<string, unknown>) => ({ ...call(properties), toId: 'a' });

    const lines = drawn(within({}), within({ execution: 'launched' }));

    expect(lines.map((line) => line.classes)).toEqual(['later']);
  });

  it('says in the tooltip what a line stands for', () => {
    const [line] = drawn(
      call({ fromMethod: 'watch', toMethod: 'save', execution: 'launched', resolution: 'inferred', ambiguous: true })
    );

    expect(line.tooltip).toBe('[CALLS]\nwatch → save (inferred, launched)');
  });

  it('limits the tooltip of a line with many calls', () => {
    const [line] = drawn(...Array.from({ length: 12 }, (_, i) => call({ fromMethod: 'run', toMethod: `step${i}` })));

    expect(line.tooltip.split('\n')).toHaveLength(10);
    expect(line.tooltip).toMatch(/run → step7\n… 4 more$/);
  });
});

describe('updating the drawn graph', () => {
  const elements = () => buildElements(nodes, [call({})], ['Component']);
  const laidOut = () => {
    const cy = cytoscape({ headless: true, elements: elements() });
    cy.getElementById('a').position({ x: 500, y: 700 });
    return cy;
  };

  it('leaves the nodes where the layout put them if the graph is the same', () => {
    const cy = laidOut();

    expect(syncElements(cy, elements())).toBe(false);
    expect(cy.getElementById('a').position()).toEqual({ x: 500, y: 700 });
  });

  it('starts the next layout from the grid if the graph changed', () => {
    const cy = laidOut();
    const next = elements().filter((element) => element.data.id !== 'b' && element.data.target !== 'b');

    expect(syncElements(cy, next)).toBe(true);
    expect(cy.getElementById('a').position()).toEqual(next[0].position);
  });
});
