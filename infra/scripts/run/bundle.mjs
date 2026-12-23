import { buildSync } from 'esbuild';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

export const WORKLOAD_BUNDLE = 'workload.js';

const ENTRY_POINT = fileURLToPath(new URL('../../load/workload.mjs', import.meta.url));

// k6 resolves no npm package: the workload and everything it imports go to it as one file, which
// keeps only the imports of k6's own modules.
export const bundleWorkload = (directory) => {
  buildSync({
    entryPoints: [ENTRY_POINT],
    outfile: join(directory, WORKLOAD_BUNDLE),
    bundle: true,
    format: 'esm',
    platform: 'neutral',
    mainFields: ['module', 'main'],
    external: ['k6', 'k6/*'],
    logLevel: 'silent',
  });
};
