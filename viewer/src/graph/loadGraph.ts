import type { GraphPayload } from './types';

export async function loadGraphFromUrl(url: string): Promise<GraphPayload> {
  const response = await fetch(url);
  if (!response.ok) throw new Error(`Failed to load ${url}: ${response.status} ${response.statusText}`);
  return parseGraphPayload(await response.json());
}

export async function loadGraphFromFile(file: File): Promise<GraphPayload> {
  return parseGraphPayload(JSON.parse(await file.text()));
}

/** The graph that `export_graph_viewer` wrote into this page, if any. It is gzip in Base64. */
export async function embeddedGraph(): Promise<GraphPayload | null> {
  const packed = document.getElementById('archlens-graph')?.textContent?.trim();
  if (!packed) return null;
  if (!('DecompressionStream' in window)) throw new Error('This browser is too old to open the graph. Please update it.');
  const bytes = Uint8Array.from(atob(packed), (char) => char.charCodeAt(0));
  const json = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'));
  return parseGraphPayload(await new Response(json).json());
}

export function parseGraphPayload(value: unknown): GraphPayload {
  if (!isRecord(value)) throw new Error('Graph data must be a JSON object.');
  if (!isRecord(value.snapshot)) throw new Error('Graph data is missing snapshot.');
  if (!Array.isArray(value.snapshot.nodes)) throw new Error('Graph snapshot is missing nodes.');
  if (!Array.isArray(value.snapshot.edges)) throw new Error('Graph snapshot is missing edges.');
  if (!isRecord(value.snapshot.metadata)) throw new Error('Graph snapshot is missing metadata.');
  return value as unknown as GraphPayload;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === 'object' && !Array.isArray(value);
}
