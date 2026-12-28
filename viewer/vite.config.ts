import { svelte } from '@sveltejs/vite-plugin-svelte';
import type { Plugin } from 'vite';
import { defineConfig } from 'vitest/config';

const LICENSES = 'licenses.md';

/** Puts script, styles and the licenses of the bundled libraries into index.html, the only file that is written. */
function singleFile(): Plugin {
  return {
    name: 'archlens-single-file',
    enforce: 'post',
    generateBundle: {
      order: 'post',
      handler(_options, bundle) {
        const text = (name: string): string => {
          const file = bundle[name];
          if (!file) this.error(`${name} is missing from the bundle`);
          delete bundle[name];
          return file.type === 'chunk' ? file.code : String(file.source);
        };
        const page = bundle['index.html'];
        if (page?.type !== 'asset') return this.error('index.html is missing from the bundle');
        // Replacements are functions because the code contains "$&" and the like.
        const licenses = text(LICENSES).replaceAll('--', '- -');
        page.source = String(page.source)
          .replace(/<script type="module"[^>]* src="\.?\/([^"]+)"><\/script>/, (_tag, name) => {
            return `<script type="module">${text(name).replaceAll('</script', '<\\/script')}</script>`;
          })
          .replace(/<link rel="stylesheet"[^>]* href="\.?\/([^"]+)">/, (_tag, name) => `<style>${text(name)}</style>`)
          .replace('</body>', () => `<!--\n${licenses}\n-->\n</body>`);
        const left = Object.keys(bundle).filter((name) => name !== 'index.html');
        if (left.length) this.error(`Not embedded: ${left.join(', ')}`);
      }
    }
  };
}

export default defineConfig(({ mode }) => ({
  plugins: [svelte(), ...(mode === 'embed' ? [singleFile()] : [])],
  // public/ holds graphs that developers exported; they must never end up in the server's JAR.
  ...(mode === 'embed' && {
    publicDir: false as const,
    build: { outDir: 'dist-embed', license: { fileName: LICENSES }, chunkSizeWarningLimit: 1000 }
  }),
  test: {
    environment: 'node',
    include: ['src/**/*.test.ts']
  }
}));
