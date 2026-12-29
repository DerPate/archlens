<script lang="ts">
  import cytoscape from 'cytoscape';
  import { onDestroy, onMount, tick } from 'svelte';
  import { applyPreset, createInitialFilterState, exploreNode, incompleteNotice, visibleGraph } from './graph/filters';
  import { buildElements, cytoscapeStyle, forceLayout, pipelineLayout, syncElements } from './graph/layout';
  import { embeddedGraph, loadGraphFromFile, loadGraphFromUrl } from './graph/loadGraph';
  import { pipelineSummaries, selectedPipelineGraph } from './graph/pipelines';
  import { GRAPH_PRESETS } from './graph/presets';
  import type { PipelineSummary } from './graph/pipelines';
  import type { FilterState, GraphEdge, GraphNode, GraphPayload, Preset } from './graph/types';

  let container: HTMLElement;
  let cy: cytoscape.Core | null = null;
  let payload: GraphPayload | null = null;
  let state: FilterState | null = null;
  let selected: GraphNode | GraphEdge[] | null = null;
  let status = 'Load an exported graph JSON file.';
  let tooltip: { x: number; y: number; text: string } | null = null;
  let exploreClickedNode = false;
  let edgeOpacity = 0.26;
  let edgeOpacityChosen = false;
  let renderLabels = true;
  let renderEdgeLabels = false;
  let selectedPipelineId: string | null = null;
  let pipelineSearch = '';
  let showAllGraphData = false;

  $: nodeLabels = payload ? Object.keys(payload.snapshot.metadata.labels).sort() : [];
  $: edgeLabels = payload ? Object.keys(payload.snapshot.metadata.edges).sort() : [];
  $: shown = payload && state ? visibleGraph(payload, state) : { nodes: [], edges: [] };
  $: pipelines = payload ? pipelineSummaries(payload) : [];
  $: filteredPipelines = pipelines.filter((pipeline) =>
    `${pipeline.title} ${pipeline.subtitle} ${pipeline.segments.map((segment) => segment.title).join(' ')}`
      .toLowerCase()
      .includes(pipelineSearch.toLowerCase())
  );

  onMount(() => void loadInitial());

  async function loadInitial() {
    try {
      const embedded = await embeddedGraph();
      if (embedded) {
        setPayload(embedded);
        return;
      }
    } catch (error) {
      status = String(error);
      return;
    }
    const graphUrl = new URLSearchParams(location.search).get('graph') ?? '/phoenix-graph.json';
    void loadFromUrl(graphUrl, false);
  }

  async function loadFromUrl(url: string, loud = true) {
    try {
      status = `Loading ${url}`;
      setPayload(await loadGraphFromUrl(url));
    } catch (error) {
      status = loud ? String(error) : 'Load an exported graph JSON file.';
    }
  }

  async function loadFromInput(event: Event) {
    const file = (event.target as HTMLInputElement).files?.[0];
    if (!file) return;
    try {
      status = `Loading ${file.name}`;
      setPayload(await loadGraphFromFile(file));
    } catch (error) {
      status = String(error);
    }
  }

  function setPayload(nextPayload: GraphPayload) {
    payload = nextPayload;
    state = createInitialFilterState(nextPayload);
    selectedPipelineId = null;
    showAllGraphData = false;
    selected = null;
    status = `Loaded ${nextPayload.snapshot.metadata.includedNodeCount} nodes, ${nextPayload.snapshot.metadata.includedEdgeCount} edges`;
    void renderGraph();
  }

  function choosePreset(preset: Preset) {
    if (!state) return;
    selectedPipelineId = null;
    showAllGraphData = false;
    state = applyPreset(state, preset);
    selected = null;
    void renderGraph(true);
  }

  function resetFilters() {
    if (!payload) return;
    state = createInitialFilterState(payload);
    selectedPipelineId = null;
    showAllGraphData = false;
    selected = null;
    void renderGraph();
  }

  function choosePipeline(pipeline: PipelineSummary) {
    if (selectedPipelineId === pipeline.id) {
      clearPipelineSelection();
      return;
    }
    selectedPipelineId = pipeline.id;
    showAllGraphData = false;
    selected = pipeline.node ?? null;
    void renderGraph(true);
  }

  function clearPipelineSelection() {
    if (!payload || !state) return;
    selectedPipelineId = null;
    showAllGraphData = false;
    selected = null;
    state = {
      ...state,
      nodeLabels: new Set(Object.keys(payload.snapshot.metadata.labels)),
      edgeLabels: new Set(Object.keys(payload.snapshot.metadata.edges)),
      search: '',
      selectedNodeId: null,
      mode: 'overview'
    };
    void renderGraph();
  }

  function toggleNodeLabel(label: string, checked: boolean) {
    if (!state) return;
    showAllGraphData = false;
    const next = new Set(state.nodeLabels);
    if (checked) next.add(label);
    else next.delete(label);
    state = { ...state, nodeLabels: next };
    void renderGraph();
  }

  function toggleEdgeLabel(label: string, checked: boolean) {
    if (!state) return;
    showAllGraphData = false;
    const next = new Set(state.edgeLabels);
    if (checked) next.add(label);
    else next.delete(label);
    state = { ...state, edgeLabels: next };
    void renderGraph();
  }

  let searchDebounce: ReturnType<typeof setTimeout> | null = null;
  function updateSearch(search: string) {
    if (!state) return;
    showAllGraphData = false;
    state = { ...state, search, mode: search.trim() ? 'search' : 'overview' };
    if (searchDebounce) clearTimeout(searchDebounce);
    searchDebounce = setTimeout(() => void renderGraph(), 300);
  }

  function runForceLayout() {
    void renderGraph(true);
  }

  function updateLimit(visibleLimit: number) {
    if (!state) return;
    showAllGraphData = false;
    state = { ...state, visibleLimit };
    void renderGraph();
  }

  function updateRadius(radius: number) {
    if (!state) return;
    showAllGraphData = false;
    state = { ...state, radius };
    void renderGraph();
  }

  function updateHideIsolated(hideIsolated: boolean) {
    if (!state) return;
    showAllGraphData = false;
    state = { ...state, hideIsolated };
    void renderGraph();
  }

  async function renderGraph(useForceLayout = false) {
    if (!payload || !state || !container) return;
    await tick();
    const graphSlice = selectedPipelineId
      ? selectedPipelineGraph(payload, selectedPipelineId)
      : showAllGraphData
        ? { nodes: payload.snapshot.nodes, edges: payload.snapshot.edges }
        : visibleGraph(payload, state);

    // Faint lines keep dense graphs readable but are hard to see in small ones.
    if (!edgeOpacityChosen) edgeOpacity = graphSlice.edges.length > 300 ? 0.26 : 0.8;
    const elements = buildElements(graphSlice.nodes, graphSlice.edges, nodeLabels);
    const isNeighborhood = !selectedPipelineId && state.mode === 'neighborhood';

    let topologyChanged = true;
    if (!cy) {
      // Create once — handlers live on this instance forever.
      cy = cytoscape({
        container,
        elements,
        style: cytoscapeStyle(edgeOpacity, renderEdgeLabels, renderLabels),
        layout: { name: 'preset', animate: false }
      });
      cy.on('tap', 'node', (event) => {
        const nodeId = event.target.id() as string;
        selected = event.target.data('raw') as GraphNode;
        if (state?.mode === 'neighborhood' || exploreClickedNode) {
          state = exploreNode(payload!, state!, nodeId);
          selectedPipelineId = null;
          showAllGraphData = false;
          void renderGraph();
        }
      });
      cy.on('tap', 'edge', (event) => {
        selected = event.target.data('raw') as GraphEdge[];
      });
      cy.on('mouseover', 'node, edge', (event) => {
        const orig = event.originalEvent as MouseEvent;
        tooltip = { x: orig.clientX + 14, y: orig.clientY + 14, text: event.target.data('tooltip') as string };
      });
      cy.on('mousemove', 'node, edge', (event) => {
        if (!tooltip) return;
        const orig = event.originalEvent as MouseEvent;
        tooltip = { ...tooltip, x: orig.clientX + 14, y: orig.clientY + 14 };
      });
      cy.on('mouseout', 'node, edge', () => { tooltip = null; });
    } else {
      cy.style(cytoscapeStyle(edgeOpacity, renderEdgeLabels, renderLabels));
      topologyChanged = syncElements(cy, elements);
    }

    let layoutName = 'fcose';
    if (!topologyChanged && !useForceLayout) {
      layoutName = 'preserved';
    } else if (selectedPipelineId) {
      cy.layout(pipelineLayout()).run();
      layoutName = 'dagre LR';
    } else if (graphSlice.nodes.length <= 1000) {
      // fast=true on routine renders (filter, search), full quality on explicit button
      cy.layout(forceLayout(graphSlice.nodes.length, !useForceLayout)).run();
      layoutName = 'fcose';
    } else {
      cy.layout({ name: 'preset', animate: false }).run();
      layoutName = 'grouped grid';
    }
    if (topologyChanged || useForceLayout) cy.fit(cy.nodes(), 24);

    status = `${graphSlice.nodes.length} visible nodes, ${graphSlice.edges.length} visible edges. Layout: ${layoutName}`;
  }

  onDestroy(() => { cy?.destroy(); cy = null; });

  function exploreSelectedNode() {
    if (!payload || !state || !selected || !('id' in selected)) return;
    state = exploreNode(payload, state, selected.id);
    selectedPipelineId = null;
    showAllGraphData = false;
    void renderGraph(true);
  }

  function soloNodeLabel(label: string) {
    if (!state) return;
    selectedPipelineId = null;
    showAllGraphData = false;
    state = { ...state, nodeLabels: new Set([label]), mode: 'overview', selectedNodeId: null };
    selected = null;
    void renderGraph(true);
  }
</script>

<div class="app-shell">
  <aside class="sidebar">
    <h1>ArchLens Graph Viewer</h1>
    <p class="meta">{payload ? `${payload.snapshot.metadata.includedNodeCount} nodes, ${payload.snapshot.metadata.includedEdgeCount} edges loaded` : status}</p>
    {#if payload}
      <p class="meta">{status}</p>
      {#if incompleteNotice(payload.snapshot.metadata)}
        <p class="meta incomplete" role="status">{incompleteNotice(payload.snapshot.metadata)}</p>
      {/if}
    {/if}

    <section>
      <h2>Load</h2>
      <input type="file" accept="application/json,.json" on:change={loadFromInput} />
    </section>

    <section>
      <h2>Pipeline Explorer</h2>
      {#if selectedPipelineId}
        <button type="button" class="secondary-action" on:click={clearPipelineSelection}>Show graph data</button>
      {/if}
      <input
        type="search"
        placeholder="Filter pipelines..."
        bind:value={pipelineSearch}
      />
      <div class="pipeline-list">
        {#each filteredPipelines as pipeline}
          <button
            type="button"
            class:selected-row={selectedPipelineId === pipeline.id}
            on:click={() => choosePipeline(pipeline)}
          >
            <strong>{pipeline.title}</strong>
            <span>{pipeline.subtitle}</span>
          </button>
        {/each}
      </div>
    </section>

    <section>
      <h2>Raw Quick Views</h2>
      <div class="button-grid">
        {#each GRAPH_PRESETS as preset}
          <button type="button" on:click={() => choosePreset(preset)}>{preset.name}</button>
        {/each}
      </div>
      <button type="button" on:click={resetFilters}>Reset overview</button>
    </section>

    <section>
      <h2>Search</h2>
      <input
        type="search"
        placeholder="Node id, label, property..."
        value={state?.search ?? ''}
        on:input={(event) => updateSearch((event.target as HTMLInputElement).value)}
      />
    </section>

    <section>
      <h2>Explore</h2>
      <button type="button" on:click={runForceLayout}>Relayout (high quality)</button>
      <label><input type="checkbox" bind:checked={exploreClickedNode} /> Auto-explore clicked node</label>
      <label><input type="checkbox" checked={state?.hideIsolated ?? false} on:change={(event) => updateHideIsolated((event.target as HTMLInputElement).checked)} /> Hide isolated</label>
      <label><input type="checkbox" bind:checked={renderLabels} on:change={() => void renderGraph()} /> Node names</label>
      <label><input type="checkbox" bind:checked={renderEdgeLabels} on:change={() => void renderGraph()} /> Edge labels</label>
      <label>
        Visible nodes
        <input type="number" min="25" max="5000" step="25" value={state?.visibleLimit ?? 350} on:change={(event) => updateLimit(Number((event.target as HTMLInputElement).value))} />
      </label>
      <label>
        Neighborhood radius
        <select value={String(state?.radius ?? 1)} on:change={(event) => updateRadius(Number((event.target as HTMLSelectElement).value))}>
          <option value="1">1 hop</option>
          <option value="2">2 hops</option>
          <option value="3">3 hops</option>
        </select>
      </label>
      <label>
        Edge opacity
        <input type="range" min="0.05" max="0.8" step="0.01" bind:value={edgeOpacity} on:change={() => { edgeOpacityChosen = true; void renderGraph(); }} />
      </label>
    </section>

    <section>
      <h2>Node Types</h2>
      {#each nodeLabels as label}
        <label class="filter-row">
          <input type="checkbox" checked={state?.nodeLabels.has(label)} on:change={(event) => toggleNodeLabel(label, (event.target as HTMLInputElement).checked)} />
          <span>{label}</span>
          <button type="button" class="solo" on:click={() => soloNodeLabel(label)}>solo</button>
        </label>
      {/each}
    </section>

    <section>
      <h2>Edge Types</h2>
      {#each edgeLabels as label}
        <label><input type="checkbox" checked={state?.edgeLabels.has(label)} on:change={(event) => toggleEdgeLabel(label, (event.target as HTMLInputElement).checked)} /> {label}</label>
      {/each}
    </section>
  </aside>

  <main bind:this={container} class="canvas" aria-label="Interactive graph canvas"></main>

  <aside class="inspector">
    <h2>Selection</h2>
    {#if selectedPipelineId}
      {@const pipeline = pipelines.find((item) => item.id === selectedPipelineId)}
      {#if pipeline}
        <div class="pipeline-detail">
          <h3>{pipeline.title}</h3>
          <p>{pipeline.subtitle}</p>
          <ol>
            {#each pipeline.segments as segment}
              <li>
                <strong>{segment.title}</strong>
                {#if segment.linkKind || segment.viaChannel}
                  <span>{[segment.linkKind, segment.viaChannel].filter(Boolean).join(' / ')}</span>
                {/if}
              </li>
            {/each}
          </ol>
          <button type="button" on:click={clearPipelineSelection}>Show graph data</button>
        </div>
      {/if}
    {/if}
    {#if selected && 'id' in selected}
      <button type="button" on:click={exploreSelectedNode}>Show neighborhood</button>
    {/if}
    <pre>{selected ? JSON.stringify(Array.isArray(selected) && selected.length === 1 ? selected[0] : selected, null, 2) : 'Click a node or edge.'}</pre>
  </aside>
</div>

{#if tooltip}
  <div class="node-tooltip" style="left:{tooltip.x}px;top:{tooltip.y}px">{tooltip.text}</div>
{/if}
