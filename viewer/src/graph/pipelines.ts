import type { GraphEdge, GraphNode, GraphPayload, PipelineProjection, PipelineSegmentProjection } from './types';

export type PipelineSegment = PipelineSegmentProjection & { node?: GraphNode };

export type PipelineSummary = PipelineProjection & { node?: GraphNode };

export interface PipelineGraph {
  nodes: GraphNode[];
  edges: GraphEdge[];
}

export function pipelineSummaries(payload: GraphPayload): PipelineSummary[] {
  return withDistinctTitles(collectPipelines(payload));
}

/** Pipelines that start at the same entrypoint also name where they continue. */
function withDistinctTitles(pipelines: PipelineSummary[]): PipelineSummary[] {
  const count = new Map<string, number>();
  for (const { title } of pipelines) count.set(title, (count.get(title) ?? 0) + 1);
  return pipelines.map((pipeline) => {
    if (count.get(pipeline.title) === 1) return pipeline;
    const next = pipeline.segments.slice(1).map((segment) => segment.title.replace(/ #\*$/, ''));
    return { ...pipeline, title: [pipeline.title, ...next].join(' → ') };
  });
}

function collectPipelines(payload: GraphPayload): PipelineSummary[] {
  if (payload.projections?.pipelines) {
    const nodeById = new Map(payload.snapshot.nodes.map((node) => [node.id, node]));
    return payload.projections.pipelines.map((pipeline) => ({
      ...pipeline,
      node: nodeById.get(pipeline.id),
      segments: pipeline.segments.map((segment) => ({ ...segment, node: nodeById.get(segment.id) }))
    }));
  }

  const nodeById = new Map(payload.snapshot.nodes.map((node) => [node.id, node]));
  return payload.snapshot.nodes
    .filter((node) => node.label === 'PipelineChain')
    .map((chain) => {
      const rootEntrypointId = stringProperty(chain, 'rootEntrypointId') || chain.id;
      const segmentEdges = segmentEdgesFor(payload, chain.id);
      const segments = segmentEdges
        .map((edge): PipelineSegment | null => {
          const node = nodeById.get(edge.toId);
          if (!node) return null;
          return {
            id: node.id,
            index: numberProperty(edge, 'segmentIndex'),
            title: dataFlowPathTitle(node),
            linkKind: stringProperty(edge, 'linkKind') || undefined,
            viaChannel: stringProperty(edge, 'viaChannel') || undefined,
            node
          };
        })
        .filter((segment): segment is PipelineSegment => Boolean(segment));

      const linkKinds = stringProperty(chain, 'linkKinds');
      const segmentCount = numberProperty(chain, 'segmentCount') || segments.length;
      return {
        id: chain.id,
        title: entrypointTitle(rootEntrypointId),
        subtitle: [linkKinds, `${segmentCount} segments`].filter(Boolean).join(', '),
        rootEntrypointId,
        segments,
        segmentIds: segments.map((segment) => segment.id),
        nodeIds: selectedPipelineGraph(payload, chain.id).nodes.map((node) => node.id),
        edgeKeys: selectedPipelineGraph(payload, chain.id).edges.map((edge, index) => edgeKey(edge, index)),
        node: chain
      };
    })
    .sort((a, b) => a.title.localeCompare(b.title));
}

export function selectedPipelineGraph(payload: GraphPayload, chainId: string): PipelineGraph {
  const nodeById = new Map(payload.snapshot.nodes.map((node) => [node.id, node]));
  const projectedPipeline = payload.projections?.pipelines.find((pipeline) => pipeline.id === chainId);
  if (projectedPipeline) {
    const boundarySinkIds = new Set(projectedPipeline.segments.flatMap((segment) => segment.endNodeIds ?? []));
    return pipelineSpine(payload, new Set(projectedPipeline.segmentIds), boundarySinkIds);
  }

  const segmentEdges = segmentEdgesFor(payload, chainId);
  const boundarySinkIds = new Set(segmentEdges.map((edge) => stringProperty(edge, 'incomingSinkId')).filter(Boolean));
  return pipelineSpine(payload, new Set(segmentEdges.map((edge) => edge.toId)), boundarySinkIds);
}

function pipelineSpine(payload: GraphPayload, segmentIds: Set<string>, boundarySinkIds: Set<string>): PipelineGraph {
  const nodeById = new Map(payload.snapshot.nodes.map((node) => [node.id, node]));
  const selectedIds = new Set(segmentIds);
  const selectedEdges: GraphEdge[] = [];

  for (const edge of payload.snapshot.edges) {
    if (edge.label === 'HAS_SEGMENT') continue;
    if (isPipelineSpineEdge(edge, segmentIds, boundarySinkIds)) {
      selectedEdges.push(edge);
      selectedIds.add(edge.fromId);
      selectedIds.add(edge.toId);
    }
  }

  for (const edge of payload.snapshot.edges) {
    if (selectedEdges.includes(edge)) continue;
    if (isBoundarySinkTargetEdge(edge, nodeById, boundarySinkIds)) {
      selectedEdges.push(edge);
      selectedIds.add(edge.fromId);
      selectedIds.add(edge.toId);
    }
  }

  for (const edge of payload.snapshot.edges) {
    if (edge.label !== 'HAS_SEGMENT' && selectedIds.has(edge.fromId) && selectedIds.has(edge.toId) && !selectedEdges.includes(edge)) {
      selectedEdges.push(edge);
    }
  }

  const nodes = [...selectedIds]
    .map((id) => nodeById.get(id))
    .filter((node): node is GraphNode => Boolean(node))
    .filter((node) => node.label !== 'PipelineChain');
  const visibleIds = new Set(nodes.map((node) => node.id));
  const edges = selectedEdges.filter((edge) => visibleIds.has(edge.fromId) && visibleIds.has(edge.toId));
  return { nodes, edges };
}

function isBoundarySinkTargetEdge(edge: GraphEdge, nodeById: Map<string, GraphNode>, boundarySinkIds: Set<string>): boolean {
  if (!boundarySinkIds.has(edge.fromId)) return false;
  if (nodeById.get(edge.fromId)?.label !== 'DataFlowSink') return false;
  return edge.label === 'AT_COMPONENT' || edge.label === 'ON_FIELD';
}

function isPipelineSpineEdge(edge: GraphEdge, segmentIds: Set<string>, boundarySinkIds: Set<string>): boolean {
  if (edge.label === 'ORIGINATES') return segmentIds.has(edge.toId);
  if (edge.label === 'REACHES') return segmentIds.has(edge.fromId) && boundarySinkIds.has(edge.toId);
  if (edge.label === 'LINKS_TO') return boundarySinkIds.has(edge.fromId) && segmentIds.has(edge.toId);
  if (edge.label === 'WORKFLOW_LINK') return segmentIds.has(edge.fromId) && segmentIds.has(edge.toId);
  return false;
}

function edgeKey(edge: GraphEdge, index: number): string {
  return `${edge.fromId}->${edge.toId}:${edge.label}:${index}`;
}

export function entrypointTitle(entrypointId: string): string {
  const [ownerAndMethod, firstDetail, secondDetail, thirdDetail] = entrypointId.split(':');
  const methodSeparator = ownerAndMethod.lastIndexOf('#');
  const owner = methodSeparator >= 0 ? ownerAndMethod.slice(0, methodSeparator) : ownerAndMethod;
  const method = methodSeparator >= 0 ? ownerAndMethod.slice(methodSeparator + 1) : '';
  // A Kotlin file such as shop.Main.kt keeps its extension.
  const simpleOwner = owner.split('.').slice(owner.endsWith('.kt') ? -2 : -1).join('.') || owner;

  if (firstDetail === 'spring-listener' && secondDetail) {
    return `${simpleOwner}.${method} ${[secondDetail, thirdDetail].filter(Boolean).join(' ')}`;
  }
  if (firstDetail && secondDetail) return `${simpleOwner}.${method} ${firstDetail} ${secondDetail}`;
  if (firstDetail) return `${simpleOwner}.${method} ${firstDetail}`;
  return method ? `${simpleOwner}.${method}` : simpleOwner;
}

function dataFlowPathTitle(node: GraphNode): string {
  const entrypointId = stringProperty(node, 'entrypointId') || node.id.replace(/^df:/, '').split('#').slice(0, -1).join('#');
  const trackedParam = stringProperty(node, 'trackedParam');
  return [entrypointTitle(entrypointId), trackedParam ? `#${trackedParam}` : ''].filter(Boolean).join(' ');
}

function segmentEdgesFor(payload: GraphPayload, chainId: string): GraphEdge[] {
  return payload.snapshot.edges
    .filter((edge) => edge.fromId === chainId && edge.label === 'HAS_SEGMENT')
    .sort((a, b) => numberProperty(a, 'segmentIndex') - numberProperty(b, 'segmentIndex'));
}

function stringProperty(item: GraphNode | GraphEdge, key: string): string {
  const value = item.properties[key];
  return typeof value === 'string' ? value : '';
}

function numberProperty(item: GraphNode | GraphEdge, key: string): number {
  const value = item.properties[key];
  return typeof value === 'number' ? value : 0;
}
