import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createFakeRegistry } from './fake-registry.mjs';
import { createRegistry } from './registry.mjs';

const URL = 'http://registry/api';

const registryAnswering = (status, text) =>
  createRegistry(URL, { fetch: createFakeRegistry(() => ({ status, text })).fetch });

describe('createRegistry', () => {
  it('sets the BACKWARD rule of a subject', async () => {
    const { fetch, calls } = createFakeRegistry();

    await createRegistry(URL, { fetch }).setBackwardRule('dev.A');

    assert.deepEqual(calls, [{ method: 'PUT', path: '/config/dev.A', body: { compatibility: 'BACKWARD' } }]);
  });

  it('registers a schema and returns its id', async () => {
    const { fetch, calls } = createFakeRegistry(() => ({ status: 200, text: '{"id":7}' }));

    const id = await createRegistry(URL, { fetch }).register('dev.A', '"string"');

    assert.equal(id, 7);
    assert.deepEqual(calls, [{ method: 'POST', path: '/subjects/dev.A/versions', body: { schema: '"string"' } }]);
  });

  it('asks whether a schema is compatible with the latest one of its subject, with the reasons', async () => {
    const { fetch, calls } = createFakeRegistry(() => ({ status: 200, text: '{"is_compatible":false,"messages":["b at /fields/1"]}' }));

    const verdict = await createRegistry(URL, { fetch }).getCompatibility('dev.A', '"string"');

    assert.deepEqual(verdict, { isCompatible: false, reasons: ['b at /fields/1'] });
    assert.deepEqual(calls, [
      { method: 'POST', path: '/compatibility/subjects/dev.A/versions/latest?verbose=true', body: { schema: '"string"' } },
    ]);
  });

  it('gives no reason for a compatible schema', async () => {
    const verdict = await registryAnswering(200, '{"is_compatible":true}').getCompatibility('dev.A', '"string"');

    assert.deepEqual(verdict, { isCompatible: true, reasons: [] });
  });

  it('reports the request the registry refuses, with its status and answer', async () => {
    const registry = registryAnswering(409, '{"message":"incompatible"}');

    await assert.rejects(() => registry.register('dev.A', '"string"'), {
      message: 'POST http://registry/api/subjects/dev.A/versions answered 409: {"message":"incompatible"}',
    });
  });

  for (const { reasonBehind, inner, shown } of [
    { reasonBehind: 'the message', inner: new Error('connect ECONNREFUSED 127.0.0.1:8080'), shown: 'connect ECONNREFUSED 127.0.0.1:8080' },
    // What a host name with several addresses gives when none of them answers.
    { reasonBehind: 'the code', inner: Object.assign(new AggregateError([], ''), { code: 'ECONNREFUSED' }), shown: 'ECONNREFUSED' },
  ]) {
    it(`reports the request that gets no answer, with its cause and ${reasonBehind} of the reason behind it`, async () => {
      const cause = new TypeError('fetch failed', { cause: inner });
      const registry = createRegistry(URL, { fetch: async () => Promise.reject(cause) });

    await assert.rejects(() => registry.setBackwardRule('dev.A'), {
      message: 'PUT http://registry/api/config/dev.A got no answer: fetch failed: connect ECONNREFUSED 127.0.0.1:8080',
      cause,
    });
  }

  it('gives up on a registry that takes the request and never answers', async () => {
    const neverAnswering = (url, { signal }) =>
      new Promise((resolve, reject) => signal.addEventListener('abort', () => reject(signal.reason)));
    const registry = createRegistry(URL, { fetch: neverAnswering, timeoutMs: 10 });
    // The abort timer alone does not keep the test process alive.
    const alive = setInterval(() => {}, 1_000);

    try {
      await assert.rejects(() => registry.setCompatibilityRule('dev.A'), {
        message: 'PUT http://registry/api/config/dev.A got no answer: The operation was aborted due to timeout',
      });
    } finally {
      clearInterval(alive);
    }
  });

  it('reports an answer that cannot be read, with the request it answers', async () => {
    const cause = new Error('terminated');
    const registry = createRegistry(URL, { fetch: async () => ({ text: () => Promise.reject(cause) }) });

    await assert.rejects(() => registry.setCompatibilityRule('dev.A'), {
      message: 'PUT http://registry/api/config/dev.A got no answer: terminated',
      cause,
    });
  });

  it('reports an accepted request answered with something else than JSON', async () => {
    const registry = registryAnswering(200, '<html>');

    await assert.rejects(() => registry.register('dev.A', '"string"'), {
      message: 'POST http://registry/api/subjects/dev.A/versions answered 200 with no JSON: <html>',
    });
  });
});
