import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { lintDocument } from './lint-document.mjs';

const DESCRIPTORS = 'target/protobuf-descriptors.json';

const descriptorSet = (protoPackage, ...methods) => ({
  file: [
    {
      name: 'probe.proto',
      package: protoPackage,
      service: [{ name: 'LedgerService', method: methods.map((name) => ({ name })) }],
    },
  ],
});

const LEDGER_VERBS = 'Get, Find, List, Lookup, Compute, Reserve, Release, Post, Expire, Register';

const verbRefused = (rpc, verbs) => [
  'rpc-verb',
  `"LedgerService.${rpc}" of probe.proto must be one of ${verbs}, then what it acts on`,
];
const termRefused = (rpc) => [
  'rpc-term',
  `"LedgerService.${rpc}" of probe.proto must act on a business term of its service`,
];

describe('the names of an RPC', { concurrency: 4 }, () => {
  it('accepts names of the service', async () => {
    const document = descriptorSet('sagapay.ledger.v1', 'ReserveFunds', 'GetBalance');

    assert.deepEqual(await lintDocument(DESCRIPTORS, document), []);
  });

  it('refuses a verb the service does not have', async () => {
    const document = descriptorSet('sagapay.ledger.v1', 'ConfirmTransfer');

    assert.deepEqual(await lintDocument(DESCRIPTORS, document), [
      verbRefused('ConfirmTransfer', LEDGER_VERBS),
    ]);
  });

  it('refuses a name that acts on no term of the service', async () => {
    const document = descriptorSet('sagapay.ledger.v1', 'ReserveMoney');

    assert.deepEqual(await lintDocument(DESCRIPTORS, document), [termRefused('ReserveMoney')]);
  });

  it('refuses every command of a package no listed service owns', async () => {
    const document = descriptorSet('sagapay.fraud.v1', 'ReserveFunds');

    assert.deepEqual(await lintDocument(DESCRIPTORS, document), [
      termRefused('ReserveFunds'),
      verbRefused('ReserveFunds', 'Get, Find, List, Lookup, Compute'),
    ]);
  });
});
