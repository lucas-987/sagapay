// The check of a pull request: what its schemas change for a consumer of the base branch's ones,
// as the registry of a deployment would judge it. It needs a new registry of its own.
import { fileURLToPath } from 'node:url';
import { registerSchemas } from './register-schemas.mjs';
import { createRegistry } from './registry.mjs';
import { readRequiredSchemas, readSchemas } from './schemas.mjs';

const USAGE = 'usage: SCHEMA_REGISTRY_URL=<url> node check-compatibility.mjs <base directory> <candidate directory>';

// The registry has to hold the base schemas already.
export const findIncompatibilities = async (registry, base, candidates) => {
  // A registry compares a schema with the earlier ones of its own subject only, so a record that
  // disappears is seen here.
  const kept = new Set(candidates.map(({ subject }) => subject));
  const found = base.filter(({ subject }) => !kept.has(subject)).map(({ subject }) => `${subject} is removed or renamed`);
  for (const { subject, schema } of candidates) {
    const { isCompatible, reasons } = await registry.getCompatibility(subject, schema);
    if (!isCompatible) {
      found.push(`${subject} is incompatible: ${reasons.join('; ')}`);
    }
  }
  return found;
};

const main = async ([baseDirectory, candidateDirectory], { SCHEMA_REGISTRY_URL: url }) => {
  if (!baseDirectory || !candidateDirectory || !url) {
    throw new Error(USAGE);
  }
  const candidates = readRequiredSchemas(candidateDirectory);
  const base = readSchemas(baseDirectory);
  if (base.length === 0) {
    console.log('the base has no schema to compare with');
    return;
  }
  const registry = createRegistry(url);
  await registerSchemas(registry, base, () => {});
  const found = await findIncompatibilities(registry, base, candidates);
  if (found.length > 0) {
    throw new Error(found.join('\n'));
  }
  console.log('the schemas are compatible with the base');
};

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2), process.env).catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
