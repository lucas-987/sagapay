import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { lintDocument } from './lint-document.mjs';

const ORCHESTRATOR = 'transfer-orchestrator/openapi.yaml';
const LEDGER = 'ledger-accounts-service/openapi.yaml';

const openApi = (paths, extra = {}) => ({
  openapi: '3.1.0',
  info: { title: 'probe', version: '1' },
  paths,
  ...extra,
});

const operation = (path, operationId, method = 'post') =>
  openApi({ [path]: { [method]: { operationId } } });

const ORCHESTRATOR_VERBS =
  'get, find, list, lookup, compute, initiate, confirm, expire, resume, apply, advance, relay, open';
const LEDGER_VERBS = 'get, find, list, lookup, compute, reserve, release, post, expire, register';

const verbRefused = (operationId, verbs) => [
  'operation-id-verb',
  `"${operationId}" must be one of ${verbs}, then what it acts on`,
];
const termRefused = (operationId) => [
  'operation-id-term',
  `"${operationId}" must act on a business term of its service`,
];

describe('the names of a REST contract', { concurrency: 4 }, () => {
  it('accepts resources, custom methods and names of the service', async () => {
    const document = openApi(
      {
        '/v1/transfers': {
          post: { operationId: 'initiateTransfer' },
          get: { operationId: 'listTransfers' },
        },
        '/v1/transfers/{id}:confirm': { post: { operationId: 'confirmTransfer' } },
        '/v1/activities:stream': { get: { operationId: 'openActivityStream' } },
        '/v2/money-requests/{requestId}': { get: { operationId: 'getTransferRequest' } },
      },
      { components: { schemas: { TransferRequest: { type: 'object' } } } },
    );

    assert.deepEqual(await lintDocument(ORCHESTRATOR, document), []);
  });

  it('accepts the plural of a term', async () => {
    const document = operation('/v1/activities', 'listActivities', 'get');

    assert.deepEqual(await lintDocument(ORCHESTRATOR, document), []);
  });

  it('refuses an operation with no operationId', async () => {
    const document = openApi({ '/v1/transfers': { post: {} } });

    assert.deepEqual(await lintDocument(ORCHESTRATOR, document), [
      ['operation-operationId', 'Operation must have "operationId".'],
    ]);
  });

  it('refuses an operationId used twice', async () => {
    const document = openApi({
      '/v1/transfers': { get: { operationId: 'listTransfers' } },
      '/v1/transfers/{id}': { get: { operationId: 'listTransfers' } },
    });

    assert.deepEqual(await lintDocument(ORCHESTRATOR, document), [
      ['operation-operationId-unique', 'Every operation must have unique "operationId".'],
    ]);
  });

  it('refuses a verb the service does not have', async () => {
    const document = operation('/v1/wallet', 'confirmWallet');

    assert.deepEqual(await lintDocument(LEDGER, document), [
      verbRefused('confirmWallet', LEDGER_VERBS),
    ]);
  });

  it('refuses a name that acts on no term of the service', async () => {
    const document = operation('/v1/wallet', 'getWallet', 'get');

    assert.deepEqual(await lintDocument(ORCHESTRATOR, document), [termRefused('getWallet')]);
  });

  it('refuses every command of a service the rules do not list', async () => {
    const document = operation('/v1/transfers', 'initiateTransfer');

    assert.deepEqual(await lintDocument('api-gateway/openapi.yaml', document), [
      termRefused('initiateTransfer'),
      verbRefused('initiateTransfer', 'get, find, list, lookup, compute'),
    ]);
  });

  for (const [path, reason] of [
    ['/transfers', 'must be a major version then a resource, as in /v1/transfers'],
    ['/v1', 'must be a major version then a resource, as in /v1/transfers'],
    ['/v1/Transfers', 'the segment "Transfers" must be lowercase kebab-case or a {parameter}'],
    ['/v1/transfers/', 'the segment "" must be lowercase kebab-case or a {parameter}'],
    [
      '/v1/transfers/{id}/confirm',
      '"confirm" is a verb: an action is written after a colon, not as a segment',
    ],
    ['/v1/transfers:Confirm', 'a custom method is one colon and a camelCase verb'],
    ['/v1/transfers:confirm:expire', 'a custom method is one colon and a camelCase verb'],
  ]) {
    it(`refuses the path ${path}`, async () => {
      const document = operation(path, 'initiateTransfer');
      const message = reason.startsWith('must') ? `"${path}" ${reason}` : `"${path}": ${reason}`;

      assert.deepEqual(await lintDocument(ORCHESTRATOR, document), [['path-shape', message]]);
    });
  }

  it('refuses a custom method that takes neither GET nor POST', async () => {
    const document = operation('/v1/transfers/{id}:confirm', 'confirmTransfer', 'put');

    assert.deepEqual(await lintDocument(ORCHESTRATOR, document), [
      ['path-shape', '"/v1/transfers/{id}:confirm": a custom method takes GET or POST, not PUT'],
    ]);
  });

  it('refuses a schema that is not PascalCase', async () => {
    const document = openApi({}, { components: { schemas: { transfer_request: {} } } });

    assert.deepEqual(await lintDocument(ORCHESTRATOR, document), [
      ['schema-name-pascal-case', 'the schema "transfer_request" must be PascalCase'],
    ]);
  });

  const unread = { post: { operationId: 'listTransfers' } };
  for (const [place, document] of [
    ['a webhook', openApi({}, { webhooks: { sent: unread } })],
    ['a component path item', openApi({}, { components: { pathItems: { sent: unread } } })],
    ['a component callback', openApi({}, { components: { callbacks: { sent: {} } } })],
    [
      'the callback of an operation',
      openApi({
        '/v1/transfers': { get: { operationId: 'getTransfer', callbacks: { sent: {} } } },
      }),
    ],
  ]) {
    it(`refuses ${place}, which the name rules do not read`, async () => {
      assert.deepEqual(await lintDocument(ORCHESTRATOR, document), [
        [
          'operation-outside-paths',
          'the naming rules only read the operations declared directly under paths',
        ],
      ]);
    });
  }

  it('refuses a version of OpenAPI the rules do not cover', async () => {
    const document = { openapi: '3.0.3', info: { title: 'probe', version: '1' }, paths: {} };

    assert.deepEqual(await lintDocument(ORCHESTRATOR, document), [
      ['contract-version', 'the naming rules only cover OpenAPI 3.1 and AsyncAPI 3.0'],
    ]);
  });
});
