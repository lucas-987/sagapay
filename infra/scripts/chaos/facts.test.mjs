import assert from 'node:assert/strict';
import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, beforeEach, describe, it } from 'node:test';
import { countCompletedTransfers, countRunPostings, findAffectedTransfers, findUnsettledTransfers, readOutboxEvents } from './facts.mjs';
import { ORCHESTRATOR_DATABASE } from './names.mjs';
import { runAccountingChecks } from '../accounting/run.mjs';
import { hasDocker, startDatabases } from '../accounting/database-fixture.mjs';
import { takeSnapshot } from '../accounting/snapshot.mjs';

const RUN_START = '2026-01-01T10:00:00.000Z';
const READY_AT = '2026-01-01T10:05:00.000Z';
const BEFORE_RUN = "'2026-01-01T09:00:00Z'::timestamptz";
const DURING_RUN = "'2026-01-01T10:01:00Z'::timestamptz";
const BEFORE_READY = "'2026-01-01T10:04:59Z'::timestamptz";
const AFTER_READY = "'2026-01-01T10:05:30Z'::timestamptz";

const ALICE = '00000000-0000-4000-a000-000000000001';
const BOB = '00000000-0000-4000-a000-000000000002';
const id = (number) => `10000000-0000-4000-a000-${String(number).padStart(12, '0')}`;
const key = (number) => `20000000-0000-4000-a000-${String(number).padStart(12, '0')}`;

const scenarioTest = (id, title, body) => it(`${title} (${id})`, body);

let databases;

const insertTransfer = (number, status, createdAt) =>
  databases.orchestrator(`
    INSERT INTO transfers (id, idempotency_key, sender_id, sender_account_id, recipient_id, recipient_account_id, amount, currency, status, created_at)
    VALUES ('${id(number)}', '${key(number)}', '${ALICE}', '${ALICE}', '${BOB}', '${BOB}', 1, 'EUR', '${status}', ${createdAt});`);

const insertStep = (number, step, outcome, at) =>
  databases.orchestrator(`INSERT INTO saga_steps (transfer_id, step, outcome, at) VALUES ('${id(number)}', '${step}', '${outcome}', ${at});`);

describe('the queries of the chaos run against a run in PostgreSQL', { skip: hasDocker ? false : 'Docker is not available' }, () => {
  before(() => {
    databases = startDatabases();
  });

  after(() => {
    databases?.stop();
  });

  beforeEach(() => {
    databases.recreate();
  });

  describe('countCompletedTransfers', () => {
    it('counts the posted transfers of the run, and no other', () => {
      insertTransfer(1, 'POSTED', DURING_RUN);
      insertTransfer(2, 'POSTED', DURING_RUN);
      insertTransfer(3, 'POSTED', BEFORE_RUN);
      insertTransfer(4, 'FAILED', DURING_RUN);
      insertTransfer(5, 'INITIATED', DURING_RUN);

      assert.equal(countCompletedTransfers({ compose: databases.compose, runStart: RUN_START }), 2);
    });

    it('counts none on an empty run', () => {
      assert.equal(countCompletedTransfers({ compose: databases.compose, runStart: RUN_START }), 0);
    });
  });

  describe('countRunPostings', () => {
    it('counts the postings written since the run started, one per leg', () => {
      databases.ledger(`
        INSERT INTO accounts (id, handle, display_name, currency, balance) VALUES
          ('${ALICE}', 'alice', 'Alice', 'EUR', 100), ('${BOB}', 'bob', 'Bob', 'EUR', 50);
        INSERT INTO postings (entry_group, account_id, transfer_id, leg, amount, created_at) VALUES
          (gen_random_uuid(), '${ALICE}', 'old', 'DEBIT', 5, ${BEFORE_RUN}),
          (gen_random_uuid(), '${BOB}', 'old', 'CREDIT', 5, ${BEFORE_RUN}),
          ('30000000-0000-4000-a000-000000000001', '${ALICE}', '${id(1)}', 'DEBIT', 1, ${DURING_RUN}),
          ('30000000-0000-4000-a000-000000000001', '${BOB}', '${id(1)}', 'CREDIT', 1, ${DURING_RUN});`);

      assert.equal(countRunPostings({ compose: databases.compose, runStart: RUN_START }), 2);
    });
  });

  describe('findUnsettledTransfers', () => {
    it('lists the transfers of the run that are in an intermediate state or have a release due, with the whole count', () => {
      insertTransfer(1, 'INITIATED', DURING_RUN);
      insertTransfer(2, 'CLEARED', DURING_RUN);
      insertTransfer(3, 'FAILED', DURING_RUN);
      insertStep(3, 'RELEASE', 'RETRY', DURING_RUN);
      insertTransfer(4, 'FAILED', DURING_RUN);
      insertStep(4, 'RELEASE', 'RETRY', DURING_RUN);
      insertStep(4, 'RELEASE', 'COMPENSATED', DURING_RUN);
      insertTransfer(5, 'POSTED', DURING_RUN);
      insertTransfer(6, 'FAILED', DURING_RUN);
      insertTransfer(7, 'INITIATED', BEFORE_RUN);

      assert.deepEqual(findUnsettledTransfers({ compose: databases.compose, runStart: RUN_START }), {
        count: 3,
        transfers: [
          { id: id(1), status: 'INITIATED' },
          { id: id(2), status: 'CLEARED' },
          { id: id(3), status: 'FAILED' },
        ],
      });
    });

    it('lists none when every transfer of the run is settled', () => {
      insertTransfer(1, 'POSTED', DURING_RUN);

      assert.deepEqual(findUnsettledTransfers({ compose: databases.compose, runStart: RUN_START }), { count: 0, transfers: [] });
    });

    it('cuts the list at twenty transfers and still counts all of them', () => {
      databases.orchestrator(`
        INSERT INTO transfers (id, idempotency_key, sender_id, sender_account_id, recipient_id, recipient_account_id, amount, currency, status, created_at)
        SELECT gen_random_uuid(), gen_random_uuid(), '${ALICE}', '${ALICE}', '${BOB}', '${BOB}', 1, 'EUR', 'INITIATED', ${DURING_RUN}
        FROM generate_series(1, 21);`);

      const unsettled = findUnsettledTransfers({ compose: databases.compose, runStart: RUN_START });

      assert.deepEqual([unsettled.count, unsettled.transfers.length], [21, 20]);
    });
  });

  describe('findAffectedTransfers', () => {
    it('lists the transfers created before the ledger was back that called it once it was', () => {
      insertTransfer(1, 'POSTED', DURING_RUN);
      insertStep(1, 'RESERVE', 'OK', DURING_RUN);
      insertStep(1, 'POST', 'OK', AFTER_READY);
      insertTransfer(2, 'FAILED', BEFORE_READY);
      insertStep(2, 'RESERVE', 'OK', AFTER_READY);
      insertTransfer(3, 'FAILED', DURING_RUN);
      insertStep(3, 'POST', 'FAILED', DURING_RUN);
      insertStep(3, 'RELEASE', 'COMPENSATED', AFTER_READY);

      assert.deepEqual(findAffectedTransfers({ compose: databases.compose, runStart: RUN_START, readyAt: READY_AT }), {
        count: 3,
        transfers: [
          { id: id(1), status: 'POSTED' },
          { id: id(2), status: 'FAILED' },
          { id: id(3), status: 'FAILED' },
        ],
      });
    });

    it('does not list a transfer that was settled before the ledger was back', () => {
      insertTransfer(1, 'POSTED', DURING_RUN);
      insertStep(1, 'RESERVE', 'OK', DURING_RUN);
      insertStep(1, 'POST', 'OK', BEFORE_READY);

      assert.deepEqual(findAffectedTransfers({ compose: databases.compose, runStart: RUN_START, readyAt: READY_AT }), {
        count: 0,
        transfers: [],
      });
    });

    it('does not list a transfer accepted once the ledger was back', () => {
      insertTransfer(1, 'POSTED', AFTER_READY);
      insertStep(1, 'RESERVE', 'OK', AFTER_READY);

      assert.equal(findAffectedTransfers({ compose: databases.compose, runStart: RUN_START, readyAt: READY_AT }).count, 0);
    });

    it('does not list a transfer from before the run', () => {
      insertTransfer(1, 'POSTED', BEFORE_RUN);
      insertStep(1, 'POST', 'OK', AFTER_READY);

      assert.equal(findAffectedTransfers({ compose: databases.compose, runStart: RUN_START, readyAt: READY_AT }).count, 0);
    });

    it('does not count a step that does not call the ledger', () => {
      insertTransfer(1, 'POSTED', DURING_RUN);
      insertStep(1, 'SCREEN', 'OK', AFTER_READY);

      assert.equal(findAffectedTransfers({ compose: databases.compose, runStart: RUN_START, readyAt: READY_AT }).count, 0);
    });
  });

  describe('readOutboxEvents', () => {
    const insertEvent = (number, type, createdAt) =>
      databases.orchestrator(`
        INSERT INTO outbox (id, aggregate_type, aggregate_id, partition_key, event_type, payload, created_at)
        VALUES ('${key(number)}', 'Transfer', '${id(number)}', '${ALICE}', '${type}', '\\x00', ${createdAt});`);
    const read = () => readOutboxEvents({ compose: databases.compose, target: ORCHESTRATOR_DATABASE });

    it('reads every event of the outbox, oldest first, and that no row was deleted', () => {
      insertEvent(2, 'TransferPosted.v1', AFTER_READY);
      insertEvent(1, 'TransferInitiated.v1', BEFORE_RUN);

      const outbox = read();

      assert.deepEqual(
        outbox.events.map(({ createdAt, ...event }) => ({ ...event, createdAt: new Date(createdAt).toISOString() })),
        [
          { id: key(1), type: 'TransferInitiated.v1', aggregateId: id(1), createdAt: '2026-01-01T09:00:00.000Z' },
          { id: key(2), type: 'TransferPosted.v1', aggregateId: id(2), createdAt: '2026-01-01T10:05:30.000Z' },
        ],
      );
      assert.equal(outbox.deletedCount, 0);
    });

    it('counts the rows deleted from the outbox since it was created', () => {
      insertEvent(1, 'TransferInitiated.v1', DURING_RUN);
      insertEvent(2, 'TransferPosted.v1', DURING_RUN);
      // The statistics of a session are published when it ends.
      databases.orchestrator('DELETE FROM outbox;');

      assert.deepEqual(read(), { deletedCount: 2, events: [] });
    });
  });

  describe('a transfer caught by the outage', () => {
    const RESERVATION = '40000000-0000-4000-a000-000000000001';
    const caughtTransfers = [
      {
        ending: 'completed',
        status: 'POSTED',
        steps: [['RESERVE', 'OK', DURING_RUN], ['POST', 'OK', AFTER_READY]],
        ledger: `
          UPDATE accounts SET balance = 90 WHERE id = '${ALICE}';
          UPDATE accounts SET balance = 60 WHERE id = '${BOB}';
          INSERT INTO postings (entry_group, account_id, transfer_id, leg, amount, created_at) VALUES
            ('30000000-0000-4000-a000-000000000001', '${ALICE}', '${id(1)}', 'DEBIT', 10, ${AFTER_READY}),
            ('30000000-0000-4000-a000-000000000001', '${BOB}', '${id(1)}', 'CREDIT', 10, ${AFTER_READY});
          INSERT INTO reservations (id, account_id, transfer_id, amount, status, expires_at, to_account_id, created_at)
          VALUES ('${RESERVATION}', '${ALICE}', '${id(1)}', 10, 'CONSUMED', '2027-01-01T00:00:00Z', '${BOB}', ${DURING_RUN});`,
      },
      {
        ending: 'failed, its funds given back',
        status: 'FAILED',
        steps: [['RESERVE', 'OK', DURING_RUN], ['RELEASE', 'RETRY', DURING_RUN], ['RELEASE', 'COMPENSATED', AFTER_READY]],
        ledger: `
          INSERT INTO reservations (id, account_id, transfer_id, amount, status, expires_at, to_account_id, created_at)
          VALUES ('${RESERVATION}', '${ALICE}', '${id(1)}', 10, 'RELEASED', '2027-01-01T00:00:00Z', '${BOB}', ${DURING_RUN});`,
      },
    ];

    for (const { ending, status, steps, ledger } of caughtTransfers) {
      scenarioTest('M6-S03', `A transfer caught by the outage settles once the ledger is back: ${ending}`, () => {
        databases.ledger(`
          INSERT INTO accounts (id, handle, display_name, currency, balance) VALUES
            ('${ALICE}', 'alice', 'Alice', 'EUR', 100), ('${BOB}', 'bob', 'Bob', 'EUR', 50);`);
        const snapshot = takeSnapshot({
          compose: databases.compose,
          file: join(mkdtempSync(join(tmpdir(), 'chaos-facts-')), 'snapshot.json'),
          now: () => new Date(RUN_START),
        });
        databases.ledger(ledger);
        insertTransfer(1, status, DURING_RUN);
        for (const [step, outcome, at] of steps) {
          insertStep(1, step, outcome, at);
        }
        const { compose } = databases;

        assert.deepEqual(findAffectedTransfers({ compose, runStart: snapshot.takenAt, readyAt: READY_AT }), {
          count: 1,
          transfers: [{ id: id(1), status }],
        });
        assert.deepEqual(findUnsettledTransfers({ compose, runStart: snapshot.takenAt }), { count: 0, transfers: [] });
        assert.deepEqual(
          runAccountingChecks({ compose, snapshot }).filter(({ violations }) => violations.length > 0),
          [],
        );
      });
    }
  });
});

describe('a count the database does not answer with', () => {
  for (const [name, count] of [['completed-count', countCompletedTransfers], ['posting-count', countRunPostings]]) {
    for (const printed of ['', 'ERROR']) {
      it(`fails naming the query ${name}.sql when it printed ${JSON.stringify(printed)}`, () => {
        const compose = { exec: () => printed };

        assert.throws(() => count({ compose, runStart: RUN_START }), {
          message: `${name}.sql printed ${JSON.stringify(printed)}, not a whole number`,
        });
      });
    }
  }
});
