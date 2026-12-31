import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { lintDocument } from './lint-document.mjs';

const EVENTS = 'contracts/events.asyncapi.yaml';

const PARTICIPLES = 'Initiated, Reserved, Posted, Blocked, Failed, Cleared, Flagged';

const avro = (record) => ({
  payload: {
    schemaFormat: 'application/vnd.apache.avro;version=1.9.0',
    schema: { $ref: record },
  },
});

const asyncApi = (messages, extra = {}) => ({
  asyncapi: '3.0.0',
  info: { title: 'probe', version: '1' },
  components: { messages },
  ...extra,
});

const event = (name, record = name) => ({ [name]: avro(`../avro/${record}.avsc`) });

// The probe is linted alone, without the record its reference points at.
const lintWithoutRecords = async (document) =>
  (await lintDocument(EVENTS, document)).filter(([rule]) => rule !== 'invalid-ref');

const channel = (message) => ({ address: 'probe', messages: { TransferBlocked: message } });

describe('the names of an event', { concurrency: 4 }, () => {
  it('accepts a term of any service and a participle, with the record of the event', async () => {
    const document = asyncApi(
      {
        ...event('TransferBlocked'),
        ...event('FundsReserved'),
        ...event('FraudCleared'),
      },
      {
        channels: {
          transfers: channel({ $ref: '#/components/messages/TransferBlocked' }),
        },
      },
    );

    assert.deepEqual(await lintWithoutRecords(document), []);
  });

  for (const name of ['MoneyReserved', 'TransferScreeningBlocked']) {
    it(`refuses ${name}, which is not one term and a participle`, async () => {
      assert.deepEqual(await lintWithoutRecords(asyncApi(event(name))), [
        ['event-name-term', `the event "${name}" must be a business term and a participle`],
      ]);
    });
  }

  it('refuses a participle the rules do not list', async () => {
    assert.deepEqual(await lintWithoutRecords(asyncApi(event('TransferSent'))), [
      ['event-name-participle', `the event "TransferSent" must end with one of ${PARTICIPLES}`],
    ]);
  });

  const payloadViolation = [
    'event-payload-record',
    'the payload of "TransferBlocked" must be the Avro schema ../avro/TransferBlocked.avsc',
  ];

  it('refuses the record of another event', async () => {
    const document = asyncApi(event('TransferBlocked', 'TransferPosted'));

    assert.deepEqual(await lintWithoutRecords(document), [payloadViolation]);
  });

  for (const [payload, message] of [
    ['a JSON schema', { payload: { properties: { data: { type: 'object' } } } }],
    ['no schema', {}],
    ['its record with no schema format', { payload: { schema: { $ref: '../avro/TransferBlocked.avsc' } } }],
    [
      'its record declared as a JSON schema',
      { payload: { schemaFormat: 'application/schema+json;version=draft-07', schema: { $ref: '../avro/TransferBlocked.avsc' } } },
    ],
  ]) {
    it(`refuses an event whose payload is ${payload}`, async () => {
      assert.deepEqual(await lintWithoutRecords(asyncApi({ TransferBlocked: message })), [payloadViolation]);
    });
  }

  const inline = channel(avro('../avro/TransferBlocked.avsc'));
  const { components } = asyncApi(event('TransferBlocked'));
  for (const [place, extra] of [
    ['a channel', { channels: { transfers: inline } }],
    ['a component channel', { components: { ...components, channels: { transfers: inline } } }],
  ]) {
    it(`refuses a message written in ${place}`, async () => {
      const document = asyncApi(event('TransferBlocked'), extra);

      assert.deepEqual(await lintWithoutRecords(document), [
        [
          'event-message-component',
          'the channel message must be a $ref to #/components/messages/TransferBlocked',
        ],
      ]);
    });
  }

  it('refuses a version of AsyncAPI the rules do not cover', async () => {
    const document = { asyncapi: '2.6.0', info: { title: 'probe', version: '1' }, channels: {} };

    const rules = (await lintDocument(EVENTS, document)).map(([rule]) => rule);

    // Spectral reports the format too, in words of its own.
    assert.deepEqual(rules, ['contract-version', 'unrecognized-format']);
  });
});
