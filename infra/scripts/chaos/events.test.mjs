import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { after, before, describe, it } from 'node:test';
import { compareOutboxWithTopic, countEventsStoredDuringOutage, formatMissingEvents, readPublishedEventIds } from './events.mjs';
import { hasDocker } from '../accounting/database-fixture.mjs';

const stored = (id, type = 'TransferPosted.v1', createdAt = '2026-01-01T10:00:00+00:00') => ({
  id,
  type,
  aggregateId: `transfer-of-${id}`,
  createdAt,
});

describe('compareOutboxWithTopic', () => {
  it('finds nothing missing when every stored event is in the topic', () => {
    assert.deepEqual(compareOutboxWithTopic({ events: [stored('a'), stored('b')], publishedIds: ['b', 'a'] }), {
      stored: 2,
      records: 2,
      duplicated: 0,
      missing: [],
    });
  });

  it('lists the stored event that is in no record', () => {
    assert.deepEqual(compareOutboxWithTopic({ events: [stored('a'), stored('b'), stored('c')], publishedIds: ['a', 'c'] }), {
      stored: 3,
      records: 2,
      duplicated: 0,
      missing: [stored('b')],
    });
  });

  it('accepts an event sent twice, and counts it', () => {
    assert.deepEqual(compareOutboxWithTopic({ events: [stored('a'), stored('b')], publishedIds: ['a', 'b', 'a', 'a'] }), {
      stored: 2,
      records: 4,
      duplicated: 1,
      missing: [],
    });
  });

  it('ignores a record of an event the outbox does not hold', () => {
    assert.deepEqual(compareOutboxWithTopic({ events: [stored('a')], publishedIds: ['a', 'z'] }).missing, []);
  });
});

describe('formatMissingEvents', () => {
  const comparison = (outbox, topic, missing) => ({ outbox, topic, stored: 30, records: 30, duplicated: 0, missing });

  it('names each missing event of each outbox that misses some', () => {
    assert.equal(
      formatMissingEvents([
        comparison('orchestrator outbox', 'payments.transfers', [stored('a'), stored('b', 'TransferFailed.v1')]),
        comparison('fraud outbox', 'payments.fraud.results', []),
      ]),
      '2 event(s) of the outboxes are not in Kafka\n' +
        'FAIL orchestrator outbox: 2 event(s) missing from payments.transfers\n' +
        '  a TransferPosted.v1 of transfer transfer-of-a\n' +
        '  b TransferFailed.v1 of transfer transfer-of-b',
    );
  });

  it('cuts the names of an outbox at twenty and still counts all of them', () => {
    const missing = Array.from({ length: 23 }, (_, index) => stored(`e${index}`));

    const lines = formatMissingEvents([comparison('fraud outbox', 'payments.fraud.results', missing)]).split('\n');

    assert.deepEqual(
      [lines[1], lines.length, lines.at(-2), lines.at(-1)],
      [
        'FAIL fraud outbox: 23 event(s) missing from payments.fraud.results',
        23,
        '  e19 TransferPosted.v1 of transfer transfer-of-e19',
        '  and 3 more',
      ],
    );
  });
});

describe('countEventsStoredDuringOutage', () => {
  it('counts the events stored from the stop of Kafka to its restart, both included', () => {
    const events = [
      stored('before', 'x', '2026-01-01T10:00:09.999999+00:00'),
      stored('at-stop', 'x', '2026-01-01T10:00:10+00:00'),
      stored('during', 'x', '2026-01-01T11:00:20+01:00'),
      stored('at-restart', 'x', '2026-01-01T10:00:50+00:00'),
      stored('after', 'x', '2026-01-01T10:00:50.001+00:00'),
    ];

    assert.equal(
      countEventsStoredDuringOutage({ events, outage: { killedAt: '2026-01-01T10:00:00.000Z', downAt: '2026-01-01T10:00:10.000Z', restartedAt: '2026-01-01T10:00:50.000Z' } }),
      3,
    );
  });
});

describe('readPublishedEventIds, the answers of Kafka', () => {
  const composeAnswering = (offsets, lines) => {
    const calls = [];
    return {
      calls,
      exec: (service, command) => {
        calls.push(service);
        return command.join(' ').includes('kafka-get-offsets.sh') ? offsets : lines;
      },
    };
  };

  it('fails when fewer records are read than the topic holds', () => {
    const compose = composeAnswering('payments.transfers:0:2\npayments.transfers:1:1\n', 'a\nb\n');

    assert.throws(() => readPublishedEventIds({ compose, topic: 'payments.transfers' }), {
      message: 'read 2 of the 3 records of payments.transfers',
    });
  });

  it('reads nothing from a topic that holds no record', () => {
    const compose = composeAnswering('payments.transfers:0:0\npayments.transfers:1:0\n', 'unexpected\n');

    assert.deepEqual(readPublishedEventIds({ compose, topic: 'payments.transfers' }), []);
    assert.deepEqual(compose.calls, ['kafka']);
  });

  it('fails when Kafka prints no offset for the topic', () => {
    const compose = composeAnswering('', '');

    assert.throws(() => readPublishedEventIds({ compose, topic: 'payments.transfers' }), {
      message: 'Kafka printed no offset of payments.transfers: ""',
    });
  });

  it('fails when a line Kafka prints holds no offset', () => {
    const compose = composeAnswering('payments.transfers:0:2\nWARNING: a partition has no leader\n', 'unexpected\n');

    assert.throws(() => readPublishedEventIds({ compose, topic: 'payments.transfers' }), {
      message: 'Kafka printed no offset of payments.transfers: "payments.transfers:0:2\\nWARNING: a partition has no leader\\n"',
    });
    assert.deepEqual(compose.calls, ['kafka']);
  });
});

describe('readPublishedEventIds against a broker', { skip: hasDocker ? false : 'Docker is not available' }, () => {
  const TOPIC = 'payments.transfers';
  const READY_ATTEMPTS = 30;
  let container;

  const docker = (args, input) => {
    const result = spawnSync('docker', args, { encoding: 'utf8', input });
    assert.equal(result.status, 0, `docker ${args.join(' ')} failed: ${result.stderr}`);
    return result.stdout;
  };
  const kafkaTool = (tool, args, input) =>
    docker(['exec', '-i', container, `/opt/kafka/bin/${tool}`, '--bootstrap-server', 'localhost:9092', ...args], input);
  // Stands for the running stack: the service is ignored, the command runs in the one broker.
  const compose = { exec: (_service, command) => docker(['exec', container, ...command]) };

  before(() => {
    container = docker(['run', '-d', '--rm', 'apache/kafka:4.2.2']).trim();
    // Each attempt takes the start of a JVM and its own request timeout, so the attempts need no delay between them.
    for (let attempt = 0; attempt < READY_ATTEMPTS; attempt += 1) {
      const ready = spawnSync('docker', ['exec', container, '/opt/kafka/bin/kafka-broker-api-versions.sh', '--bootstrap-server', 'localhost:9092']);
      if (ready.status === 0) {
        break;
      }
    }
    kafkaTool('kafka-topics.sh', ['--create', '--topic', TOPIC, '--partitions', '3']);
  });

  after(() => {
    if (container !== undefined) {
      spawnSync('docker', ['stop', '-t', '0', container]);
    }
  });

  it('reads the id of every record of the topic, the repeated ones included, and a dash for a record without one', () => {
    const record = (key, id) => `ce_specversion:1.0,ce_id:${id},ce_type:TransferPosted.v1,traceparent:null\t${key}\tpayload`;
    kafkaTool(
      'kafka-console-producer.sh',
      ['--topic', TOPIC, '--reader-property', 'parse.headers=true', '--reader-property', 'parse.key=true'],
      `${[
        record('alice', 'id-1'),
        record('bob', 'id-2'),
        record('carol', 'id-3'),
        record('alice', 'id-1'),
        'ce_specversion:1.0,ce_type:TransferPosted.v1,ce_id:id-4\tbob\tpayload',
        'ce_specversion:1.0,ce_type:TransferPosted.v1\tcarol\tpayload',
      ].join('\n')}\n`,
    );

    assert.deepEqual(readPublishedEventIds({ compose, topic: TOPIC }).sort(), ['-', 'id-1', 'id-1', 'id-2', 'id-3', 'id-4']);
  });
});
