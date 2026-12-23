import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { lintDocument } from './lint-document.mjs';

const EVENTS = 'contracts/events.asyncapi.yaml';

const PARTICIPLES = 'Initiated, Reserved, Posted, Blocked, Failed, Cleared, Flagged';

const asyncApi = (messages, extra = {}) => ({
  asyncapi: '3.0.0',
  info: { title: 'probe', version: '1' },
  components: {
    messages,
    schemas: Object.fromEntries(
      Object.keys(messages).map((event) => [`${event}Data`, { type: 'object' }]),
    ),
  },
  ...extra,
});

const dataOf = (schema) => ({ properties: { data: { $ref: `#/components/schemas/${schema}` } } });

const event = (name, data = `${name}Data`) => ({
  [name]: { payload: { allOf: [dataOf(data)] } },
});

const channel = (message) => ({ address: 'probe', messages: { TransferBlocked: message } });

describe('the names of an event', { concurrency: 4 }, () => {
  it('accepts a term of any service and a participle, with the data of the event', async () => {
    const document = asyncApi(
      {
        ...event('TransferBlocked'),
        ...event('FundsReserved'),
        FraudCleared: { payload: dataOf('FraudClearedData') },
      },
      {
        channels: {
          transfers: channel({ $ref: '#/components/messages/TransferBlocked' }),
        },
      },
    );

    assert.deepEqual(await lintDocument(EVENTS, document), []);
  });

  for (const name of ['MoneyReserved', 'TransferScreeningBlocked']) {
    it(`refuses ${name}, which is not one term and a participle`, async () => {
      assert.deepEqual(await lintDocument(EVENTS, asyncApi(event(name))), [
        ['event-name-term', `the event "${name}" must be a business term and a participle`],
      ]);
    });
  }

  it('refuses a participle the rules do not list', async () => {
    assert.deepEqual(await lintDocument(EVENTS, asyncApi(event('TransferSent'))), [
      ['event-name-participle', `the event "TransferSent" must end with one of ${PARTICIPLES}`],
    ]);
  });

  it('refuses the data of another event', async () => {
    const document = asyncApi({
      ...event('TransferBlocked', 'TransferPostedData'),
      ...event('TransferPosted'),
    });

    assert.deepEqual(await lintDocument(EVENTS, document), [
      [
        'event-payload-data',
        'the data of "TransferBlocked" must be #/components/schemas/TransferBlockedData',
      ],
    ]);
  });

  const inline = channel({ payload: dataOf('TransferBlockedData') });
  const { components } = asyncApi(event('TransferBlocked'));
  for (const [place, extra] of [
    ['a channel', { channels: { transfers: inline } }],
    ['a component channel', { components: { ...components, channels: { transfers: inline } } }],
  ]) {
    it(`refuses a message written in ${place}`, async () => {
      const document = asyncApi(event('TransferBlocked'), extra);

      assert.deepEqual(await lintDocument(EVENTS, document), [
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
