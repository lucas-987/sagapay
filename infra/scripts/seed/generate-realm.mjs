import { readFileSync, writeFileSync } from 'node:fs';
import { parseArgs } from 'node:util';
import { ManifestError, parseManifest } from './manifest.mjs';
import { generateRealm } from './realm.mjs';

const USAGE = 'usage: generate-realm.mjs --manifest <file> --base <file> --out <file>';

const main = () => {
  const { values } = parseArgs({
    options: { manifest: { type: 'string' }, base: { type: 'string' }, out: { type: 'string' } },
  });
  if (!values.manifest || !values.base || !values.out) {
    throw new ManifestError(USAGE);
  }
  const identities = parseManifest(readFileSync(values.manifest, 'utf8'), values.manifest);
  const base = JSON.parse(readFileSync(values.base, 'utf8'));
  writeFileSync(values.out, `${JSON.stringify(generateRealm(base, identities), null, 2)}\n`);
};

try {
  main();
} catch (error) {
  if (!(error instanceof ManifestError)) {
    throw error;
  }
  process.stderr.write(`${error.message}\n`);
  process.exitCode = 1;
}
