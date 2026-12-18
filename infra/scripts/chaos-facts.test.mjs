import assert from 'node:assert/strict';
import { after, before, beforeEach, describe, it } from 'node:test';
import { countCompletedTransfers, countRunPostings, findAffectedTransfers, findUnsettledTransfers } from './chaos-facts.mjs';
import { hasDocker, startDatabases } from './database-fixture.mjs';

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
});
