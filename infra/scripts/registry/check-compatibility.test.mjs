import assert from 'node:assert/strict';
import { after, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { findIncompatibilities } from './check-compatibility.mjs';
import { createFakeRegistry, listenFakeRegistry } from './fake-registry.mjs';
import { createRegistry } from './registry.mjs';
import { createSchemaDirectories, record, runScript } from './test-support.mjs';

const SCRIPT = fileURLToPath(new URL('check-compatibility.mjs', import.meta.url));

const directories = createSchemaDirectories();

const emptyDirectory = () => directories.directoryOf({});

const directoryWithARecord = () => directories.directoryOf({ 'A.avsc': record('dev', 'A') });

const schema = (subject) => ({ subject, schema: `"${subject}"` });

const refusing = (...subjects) =>
  createFakeRegistry((method, path) => {
    const refused = subjects.find((subject) => path.startsWith(`/compatibility/subjects/${subject}/`));
    return refused && { status: 200, text: `{"is_compatible":false,"messages":["${refused} reason one","reason two"]}` };
  });

const find = (fake, base, candidate) =>
  findIncompatibilities(createRegistry('http://registry/api', { fetch: fake.fetch }), base, candidate);

describe('findIncompatibilities', () => {
  it('asks about each candidate, and writes nothing in the registry', async () => {
    const fake = createFakeRegistry();

    const found = await find(fake, [schema('dev.A')], [schema('dev.A'), schema('dev.New')]);

    assert.deepEqual(found, []);
    assert.deepEqual(
      fake.calls.map(({ method, path }) => `${method} ${path}`),
      [
        'POST /compatibility/subjects/dev.A/versions/latest?verbose=true',
        'POST /compatibility/subjects/dev.New/versions/latest?verbose=true',
      ],
    );
  });

  it('reports every candidate the registry refuses, with its reasons', async () => {
    const found = await find(refusing('dev.A', 'dev.B'), [], [schema('dev.A'), schema('dev.B'), schema('dev.C')]);

    assert.deepEqual(found, [
      'dev.A is incompatible: dev.A reason one; reason two',
      'dev.B is incompatible: dev.B reason one; reason two',
    ]);
  });

  it('reports a base schema the candidates no longer hold, which its consumers still expect', async () => {
    const found = await find(createFakeRegistry(), [schema('dev.A'), schema('dev.B')], [schema('dev.B'), schema('dev.Renamed')]);

    assert.deepEqual(found, ['dev.A is removed or renamed']);
  });

  it('reports a removal together with a refusal', async () => {
    const found = await find(refusing('dev.B'), [schema('dev.A'), schema('dev.B')], [schema('dev.B')]);

    assert.deepEqual(found, ['dev.A is removed or renamed', 'dev.B is incompatible: dev.B reason one; reason two']);
  });
});

describe('check-compatibility.mjs', () => {
  after(() => directories.removeAll());

  const usage = 'usage: SCHEMA_REGISTRY_URL=<url> node check-compatibility.mjs <base directory> <candidate directory>\n';
  const registry = { SCHEMA_REGISTRY_URL: 'http://localhost:1' };

  it('refuses to run without the address of a registry', async () => {
    assert.deepEqual(await runScript(SCRIPT, ['a', 'b'], {}), { exitCode: 1, stdout: '', stderr: usage });
  });

  it('refuses to run without the candidate directory', async () => {
    assert.deepEqual(await runScript(SCRIPT, ['a'], registry), { exitCode: 1, stdout: '', stderr: usage });
  });

  it('passes without a registry call when the base has no schema yet', async () => {
    assert.deepEqual(await runScript(SCRIPT, [emptyDirectory(), directoryWithARecord()], registry), {
      exitCode: 0,
      stdout: 'the base has no schema to compare with\n',
      stderr: '',
    });
  });

  it('fails on a candidate directory with no schema, which would compare nothing', async () => {
    const candidate = emptyDirectory();

    assert.deepEqual(await runScript(SCRIPT, [emptyDirectory(), candidate], registry), {
      exitCode: 1,
      stdout: '',
      stderr: `no schema in ${candidate}\n`,
    });
  });

  const againstARegistry = async (answer) => {
    const server = await listenFakeRegistry(answer);
    try {
      return await runScript(SCRIPT, [directoryWithARecord(), directoryWithARecord()], { SCHEMA_REGISTRY_URL: server.url });
    } finally {
      server.close();
    }
  };

  it('registers the base schemas under their rule before it asks about the candidates', async () => {
    const server = await listenFakeRegistry();

    try {
      assert.deepEqual(
        await runScript(SCRIPT, [directoryWithARecord(), directoryWithARecord()], { SCHEMA_REGISTRY_URL: server.url }),
        { exitCode: 0, stdout: 'the schemas are compatible with the base\n', stderr: '' },
      );
      assert.deepEqual(server.calls, [
        'PUT /config/dev.A',
        'POST /subjects/dev.A/versions',
        'POST /compatibility/subjects/dev.A/versions/latest?verbose=true',
      ]);
    } finally {
      server.close();
    }
  });

  it('fails on a schema the registry refuses, with its reasons', async () => {
    const refusal = (method, path) =>
      path.startsWith('/compatibility/') ? { status: 200, text: '{"is_compatible":false,"messages":["b at /fields/0"]}' } : undefined;

    assert.deepEqual(await againstARegistry(refusal), { exitCode: 1, stdout: '', stderr: 'dev.A is incompatible: b at /fields/0\n' });
  });
});
