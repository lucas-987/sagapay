// The deployment step that fills the registry before the services start: they never register a
// schema themselves, and the registry of a new environment is empty.
import { fileURLToPath } from 'node:url';
import { createRegistry } from './registry.mjs';
import { readRequiredSchemas } from './schemas.mjs';

const USAGE = 'usage: SCHEMA_REGISTRY_URL=<url> node register-schemas.mjs <schema directory>';

export const registerSchemas = async (registry, schemas, log) => {
  for (const { subject, schema } of schemas) {
    await registry.setCompatibilityRule(subject);
    log(`${subject} is schema ${await registry.register(subject, schema)}`);
  }
};

const main = async ([directory], { SCHEMA_REGISTRY_URL: url }) => {
  if (!directory || !url) {
    throw new Error(USAGE);
  }
  await registerSchemas(createRegistry(url), readRequiredSchemas(directory), console.log);
};

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2), process.env).catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
