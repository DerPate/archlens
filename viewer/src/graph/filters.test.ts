import { describe, expect, it } from 'vitest';
import { applyPreset, createInitialFilterState, exploreNode, incompleteNotice, visibleGraph } from './filters';
import { GRAPH_PRESETS, PIPELINE_PRESET } from './presets';
import type { GraphPayload } from './types';

const payload: GraphPayload = {
  snapshot: {
    metadata: {
      nodeCount: 12,
      edgeCount: 11,
      includedNodeCount: 12,
      includedEdgeCount: 11,
      truncated: false,
      labels: {
        Component: 3,
        Container: 1,
        DataFlowPath: 1,
        DataFlowSink: 1,
        PipelineChain: 1,
        RuntimeFlow: 1,
        RuntimeFlowStep: 1,
        Entrypoint: 1,
        Interface: 2
      },
      edges: {
        CALLS: 2,
        CONTAINS: 1,
        EXPOSES: 2,
        HAS_STEP: 1,
        ORIGINATES: 1,
        REACHES: 1,
        STARTED_BY: 1,
        STARTS_AT: 1,
        VISITS: 1,
        DEPENDS_ON: 1
      }
    },
    nodes: [
      { id: 'api', label: 'Container', name: 'api', properties: {} },
      { id: 'chain', label: 'PipelineChain', name: 'Onboarding', properties: {} },
      { id: 'flow', label: 'RuntimeFlow', name: 'flow:validate', properties: {} },
      { id: 'step', label: 'RuntimeFlowStep', name: 'validate', properties: {} },
      { id: 'path', label: 'DataFlowPath', name: 'POST /people #pageable', properties: { trackedParam: 'pageable' } },
      { id: 'sink', label: 'DataFlowSink', name: 'PersonRepository', properties: { sinkKind: 'persistence' } },
      { id: 'entry', label: 'Entrypoint', name: 'POST /people', properties: {} },
      { id: 'rest-interface', label: 'Interface', name: 'POST /people', properties: { interfaceType: 'rest_endpoint' } },
      { id: 'message-interface', label: 'Interface', name: 'people.created', properties: { interfaceType: 'messaging_producer' } },
      { id: 'controller', label: 'Component', name: 'Controller', properties: { packageName: 'app.api' } },
      { id: 'service', label: 'Component', name: 'PersonService', properties: { packageName: 'app.pipeline' } },
      { id: 'repo', label: 'Component', name: 'PersonRepository', properties: { packageName: 'app.persistence' } }
    ],
    edges: [
      { fromId: 'api', toId: 'service', label: 'CONTAINS', properties: {} },
      { fromId: 'flow', toId: 'entry', label: 'STARTED_BY', properties: {} },
      { fromId: 'step', toId: 'service', label: 'VISITS', properties: {} },
      { fromId: 'chain', toId: 'step', label: 'HAS_STEP', properties: {} },
      { fromId: 'entry', toId: 'path', label: 'ORIGINATES', properties: {} },
      { fromId: 'path', toId: 'sink', label: 'REACHES', properties: {} },
      { fromId: 'rest-interface', toId: 'service', label: 'EXPOSES', properties: {} },
      { fromId: 'message-interface', toId: 'service', label: 'EXPOSES', properties: {} },
      { fromId: 'entry', toId: 'controller', label: 'STARTS_AT', properties: {} },
      { fromId: 'controller', toId: 'service', label: 'CALLS', properties: {} },
      { fromId: 'service', toId: 'repo', label: 'CALLS', properties: {} },
      { fromId: 'repo', toId: 'service', label: 'DEPENDS_ON', properties: {} }
    ]
  }
};

describe('graph filters', () => {
  it('applies pipeline preset to raw node and edge labels', () => {
    const state = applyPreset(createInitialFilterState(payload), PIPELINE_PRESET);
    const graph = visibleGraph(payload, state);

    expect(graph.nodes.map((node) => node.id)).toEqual(['entry', 'controller', 'service', 'repo']);
    expect(graph.edges.map((edge) => edge.label)).toEqual(['STARTS_AT', 'CALLS', 'CALLS', 'DEPENDS_ON']);
  });

  it('keeps helper nodes out of interpreted search results', () => {
    const state = createInitialFilterState(payload);
    state.mode = 'search';
    state.search = 'flow';
    state.nodeLabels.add('Container');
    state.nodeLabels.add('DataFlowPath');
    state.nodeLabels.add('DataFlowSink');
    state.nodeLabels.add('PipelineChain');
    state.nodeLabels.add('RuntimeFlow');
    state.nodeLabels.add('RuntimeFlowStep');

    const graph = visibleGraph(payload, state);

    expect(graph.nodes).toEqual([]);
    expect(graph.edges).toEqual([]);
  });

  it('searches node ids, names, labels, and raw properties', () => {
    const state = createInitialFilterState(payload);
    state.mode = 'search';
    state.search = 'persistence';

    const graph = visibleGraph(payload, state);

    expect(graph.nodes.map((node) => node.id)).toEqual(['repo']);
    expect(graph.edges).toEqual([]);
  });

  it('keeps REST interface duplicates out while allowing messaging interfaces', () => {
    const state = createInitialFilterState(payload);
    state.mode = 'search';
    state.search = 'people';

    const graph = visibleGraph(payload, state);

    expect(graph.nodes.map((node) => node.id)).toEqual(['entry', 'message-interface']);
    expect(graph.edges).toEqual([]);
  });

  it('keeps data-flow trace helper nodes out of interpreted search results', () => {
    const state = createInitialFilterState(payload);
    state.mode = 'search';
    state.search = 'pageable';
    state.nodeLabels.add('DataFlowPath');
    state.nodeLabels.add('DataFlowSink');

    const graph = visibleGraph(payload, state);

    expect(graph.nodes).toEqual([]);
    expect(graph.edges).toEqual([]);
  });

  it('expands selected node neighborhoods using enabled edge labels', () => {
    const state = createInitialFilterState(payload);
    state.mode = 'neighborhood';
    state.selectedNodeId = 'service';
    state.radius = 1;
    state.edgeLabels = new Set(['CALLS']);

    const graph = visibleGraph(payload, state);

    expect(graph.nodes.map((node) => node.id)).toEqual(['service', 'controller', 'repo']);
    expect(graph.edges.map((edge) => edge.label)).toEqual(['CALLS', 'CALLS']);
  });

  it('expands entrypoint neighborhoods through the owning component to direct service calls', () => {
    const state = createInitialFilterState(payload);
    state.mode = 'neighborhood';
    state.selectedNodeId = 'entry';
    state.radius = 1;
    state.edgeLabels = new Set(['STARTS_AT', 'CALLS']);

    const graph = visibleGraph(payload, state);

    expect(graph.nodes.map((node) => node.id)).toEqual(['entry', 'controller', 'service']);
    expect(graph.edges.map((edge) => edge.label)).toEqual(['STARTS_AT', 'CALLS']);
  });

  it.each([
    ['calls', 'REGISTERS', 'Component'],
    ['calls', 'STARTS_AT', 'Entrypoint'],
    ['dependencies', 'USES_EXTERNAL_TYPE', 'ExternalType']
  ])('shows in the %s view also %s edges to %s nodes', (id, edgeLabel, nodeLabel) => {
    const preset = GRAPH_PRESETS.find((candidate) => candidate.id === id);

    expect(preset?.edgeLabels).toContain(edgeLabel);
    expect(preset?.nodeLabels).toContain(nodeLabel);
  });

  it('expands entrypoint neighborhoods to the code its component registers', () => {
    const registering: GraphPayload = {
      snapshot: {
        ...payload.snapshot,
        edges: [
          { fromId: 'entry', toId: 'controller', label: 'STARTS_AT', properties: {} },
          { fromId: 'controller', toId: 'service', label: 'REGISTERS', properties: {} }
        ]
      }
    };
    const state = createInitialFilterState(registering);
    state.mode = 'neighborhood';
    state.selectedNodeId = 'entry';
    state.edgeLabels = new Set(['STARTS_AT', 'REGISTERS']);

    expect(visibleGraph(registering, state).nodes.map((node) => node.id)).toEqual(['entry', 'controller', 'service']);
  });

  it('shows entrypoints and sinks only together with their component, whatever the limit', () => {
    const cut: GraphPayload = {
      snapshot: {
        ...payload.snapshot,
        nodes: [
          { id: 'entry', label: 'Entrypoint', properties: {} },
          { id: 'producer', label: 'Interface', properties: {} },
          { id: 'controller', label: 'Component', properties: {} },
          { id: 'sender', label: 'Component', properties: {} }
        ],
        edges: [
          { fromId: 'entry', toId: 'controller', label: 'STARTS_AT', properties: {} },
          { fromId: 'producer', toId: 'sender', label: 'EXPOSES', properties: {} }
        ]
      }
    };
    const state = createInitialFilterState(payload);
    const at = (visibleLimit: number) => visibleGraph(cut, { ...state, visibleLimit }).nodes.map((node) => node.id);

    expect(at(1)).toEqual(['entry', 'controller']);
    expect(at(2)).toEqual(['entry', 'producer', 'controller', 'sender']);
  });

  it('connects entrypoints in every quick view that shows them', () => {
    for (const preset of GRAPH_PRESETS.filter((candidate) => candidate.nodeLabels.includes('Entrypoint'))) {
      expect(preset.edgeLabels, preset.id).toContain('STARTS_AT');
    }
  });

  it('explores the neighbors of a node also if the current view hides them', () => {
    const state = { ...createInitialFilterState(payload), nodeLabels: new Set(['Entrypoint']), edgeLabels: new Set<string>() };

    const explored = exploreNode(payload, state, 'entry');

    expect(visibleGraph(payload, explored).nodes.map((node) => node.id)).toEqual(['entry', 'controller', 'service']);
  });

  it('keeps the filters while moving from neighbor to neighbor', () => {
    const state = exploreNode(payload, createInitialFilterState(payload), 'entry');

    const next = exploreNode(payload, { ...state, edgeLabels: new Set(['CALLS']) }, 'controller');

    expect([...next.edgeLabels]).toEqual(['CALLS']);
    expect(next.selectedNodeId).toBe('controller');
  });
});

describe('notice about an incomplete export', () => {
  const metadata = payload.snapshot.metadata;

  it('is absent for a complete export', () => {
    expect(incompleteNotice(metadata)).toBeNull();
  });

  it('lists what was left out', () => {
    expect(incompleteNotice({ ...metadata, truncated: true, omitted: { DataFlowStep: 1200, DataFlowNode: 34 } })).toBe(
      'Incomplete: 1234 nodes are not in this export (1200 DataFlowStep, 34 DataFlowNode). Export with a higher limit to see them.'
    );
  });

  it('warns about lost neighbors in exports of older versions', () => {
    expect(incompleteNotice({ ...metadata, truncated: true })).toBe(
      'Incomplete: this export is cut off, so nodes may lack their neighbors. Export it again.'
    );
  });
});
