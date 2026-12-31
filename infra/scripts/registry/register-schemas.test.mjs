import assert from 'node:assert/strict';
import { after, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { createFakeRegistry, listenFakeRegistry } from './fake-registry.mjs';
import { registerSchemas } from './register-schemas.mjs';
import { createRegistry } from './registry.mjs';
import { createSchemaDirectories, record, runScript } from './test-support.mjs';

const SCRIPT = fileURLToPath(new URL('register-schemas.mjs', import.meta.url));

const directories = createSchemaDirectories();

describe('registerSchemas', () => {
  it('sets the rule of each subject before registering its schema, so that the registration obeys it', async () => {
    const { fetch, calls } = createFakeRegistry();
    const lines = [];

    await registerSchemas(
      createRegistry('http://registry/api', { fetch }),
      [{ subject: 'dev.A', schema: '"string"' }, { subject: 'dev.B', schema: '"long"' }],
      (line) => lines.push(line),
    );

    assert.deepEqual(
      calls.map(({ method, path }) => `${method} ${path}`),
      ['PUT /config/dev.A', 'POST /subjects/dev.A/versions', 'PUT /config/dev.B', 'POST /subjects/dev.B/versions'],
    );
    assert.deepEqual(lines, ['dev.A is schema 1', 'dev.B is schema 1']);
  });
});

describe('register-schemas.mjs', () => {
  after(() => directories.removeAll());

  const usage = 'usage: SCHEMA_REGISTRY_URL=<url> node register-schemas.mjs <schema directory>\n';

  it('refuses to run without the address of a registry', async () => {
    assert.deepEqual(await runScript(SCRIPT, [directories.directoryOf({})], {}), { exitCode: 1, stdout: '', stderr: usage });
  });

  it('refuses to run without a schema directory', async () => {
    assert.deepEqual(await runScript(SCRIPT, [], { SCHEMA_REGISTRY_URL: 'http://localhost:1' }), { exitCode: 1, stdout: '', stderr: usage });
  });

  it('fails on a directory with no schema, which would leave the registry empty', async () => {
    const directory = directories.directoryOf({});

    assert.deepEqual(await runScript(SCRIPT, [directory], { SCHEMA_REGISTRY_URL: 'http://localhost:1' }), {
      exitCode: 1,
      stdout: '',
      stderr: `no schema in ${directory}\n`,
    });
  });

  it('registers the schemas of the directory and says the id of each', async () => {
    const directory = directories.directoryOf({ 'A.avsc': record('dev', 'A') });
    const server = await listenFakeRegistry();

    try {
      assert.deepEqual(await runScript(SCRIPT, [directory], { SCHEMA_REGISTRY_URL: server.url }), {
        exitCode: 0,
        stdout: 'dev.A is schema 1\n',
        stderr: '',
      });
    } finally {
      server.close();
    }
  });

  it('stops the deployment at the first schema the registry refuses', async () => {
    const directory = directories.directoryOf({ 'A.avsc': record('dev', 'A'), 'B.avsc': record('dev', 'B') });
    const server = await listenFakeRegistry((method, path) =>
      path === '/subjects/dev.A/versions' ? { status: 409, text: '{"message":"incompatible"}' } : undefined,
    );

    try {
      assert.deepEqual(await runScript(SCRIPT, [directory], { SCHEMA_REGISTRY_URL: server.url }), {
        exitCode: 1,
        stdout: '',
        stderr: `POST ${server.url}/subjects/dev.A/versions answered 409: {"message":"incompatible"}\n`,
      });
      assert.deepEqual(server.calls, ['PUT /config/dev.A', 'POST /subjects/dev.A/versions']);
    } finally {
      server.close();
    }
  });
});
