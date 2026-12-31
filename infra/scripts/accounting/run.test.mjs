import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readdirSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, beforeEach, describe, it } from 'node:test';
import { formatAccountingReport, runAccountingChecks } from './run.mjs';
import { takeSnapshot } from './snapshot.mjs';

// These tests run the real queries against a PostgreSQL 17 container whose two databases are built
// by the services' own migrations, with the placeholders Flyway fills in replaced by fixed words.
const REPOSITORY_ROOT = new URL('../../../', import.meta.url);
const DATABASE_USER = 'sagapay';
const IMAGE = 'postgres:17';
// Without Docker the tests are skipped on a developer machine, but a CI run (CI is set) must fail
// instead of staying green without proving any scenario.
const isDockerRequired = process.env.CI !== undefined && process.env.CI !== '';
const hasDocker = isDockerRequired || spawnSync('docker', ['info'], { stdio: 'ignore' }).status === 0;

const ALICE = '00000000-0000-4000-a000-000000000001';
const BOB = '00000000-0000-4000-a000-000000000002';
const CAROL = '00000000-0000-4000-a000-000000000003';
const T1 = '10000000-0000-4000-a000-000000000001';
const T2 = '10000000-0000-4000-a000-000000000002';
const T3 = '10000000-0000-4000-a000-000000000003';
const T4 = '10000000-0000-4000-a000-000000000004';
const T9 = '10000000-0000-4000-a000-000000000009';
const RESERVATION_OF_T9 = '40000000-0000-4000-a000-000000000009';
const RESERVATION_OF_T2 = '40000000-0000-4000-a000-000000000002';
const KEY = '20000000-0000-4000-a000-000000000001';
const KEY_OF_T4 = '20000000-0000-4000-a000-000000000004';
const KEY_OF_T2 = '20000000-0000-4000-a000-000000000002';

const ALL_PASS = {
  'balance-totals': [],
  'posting-totals': [],
  'account-reconciliation': [],
  'half-done-transfers': [],
  'repeated-keys': [],
  'negative-balances': [],
  'recipient-credits': [],
};

let container;

const docker = (args, input) => {
  const result = spawnSync('docker', args, { encoding: 'utf8', input });
  assert.equal(result.status, 0, `docker ${args.join(' ')} failed: ${result.stderr}`);
  return result.stdout;
};

const sql = (database, text) =>
  docker(['exec', '-i', container, 'psql', '-U', DATABASE_USER, '-d', database, '-q', '-v', 'ON_ERROR_STOP=1', '-f', '-'], text);

const migrations = (service) => {
  const directory = new URL(`${service}/src/main/resources/db/migration/`, REPOSITORY_ROOT);
  return readdirSync(directory)
    .sort((left, right) => Number(left.slice(1).split('__')[0]) - Number(right.slice(1).split('__')[0]))
    .map((file) => readFileSync(new URL(file, directory), 'utf8').replace(/\$\{(\w+?)(Username|Password)\}/g, '$1_$2'))
    // Flyway runs each migration in a transaction, which a table lock needs.
    .map((migration) => `BEGIN;\n${migration}\nCOMMIT;`);
};

const compose = { exec: (_service, command) => docker(['exec', container, ...command]) };

const recreateDatabases = () => {
  for (const [database, template] of [['ledger_svc', 'ledger_template'], ['orchestrator_svc', 'orchestrator_template']]) {
    sql('postgres', `DROP DATABASE IF EXISTS ${database} WITH (FORCE); CREATE DATABASE ${database} TEMPLATE ${template};`);
  }
};

const ledger = (text) => sql('ledger_svc', text);
const orchestrator = (text) => sql('orchestrator_svc', text);

// Opening state: three accounts, one posting made before the snapshot (already in its balances).
const openRun = () => {
  ledger(`
    INSERT INTO accounts (id, handle, display_name, currency, balance) VALUES
      ('${ALICE}', 'alice', 'Alice', 'EUR', 100),
      ('${BOB}', 'bob', 'Bob', 'EUR', 50),
      ('${CAROL}', 'carol', 'Carol', 'USD', 20);
    INSERT INTO postings (entry_group, account_id, transfer_id, leg, amount, created_at) VALUES
      (gen_random_uuid(), '${ALICE}', 'before-the-run', 'DEBIT', 5, now() - interval '1 hour'),
      (gen_random_uuid(), '${BOB}', 'before-the-run', 'CREDIT', 5, now() - interval '1 hour');`);
  const file = join(mkdtempSync(join(tmpdir(), 'accounting-')), 'snapshot.json');
  return takeSnapshot({ compose, file, now: () => new Date() });
};

const afterSnapshot = (snapshot) => `'${snapshot.takenAt}'::timestamptz + interval '1 second'`;

// The run: T1 alice to bob 10 completed; T2 alice to bob 4 failed and released; T3 bob to alice 6
// completed, under the same key as T2 (a key belongs to its sender, so the two are not a repetition).
const runTransfers = (snapshot) => {
  const at = afterSnapshot(snapshot);
  ledger(`
    INSERT INTO postings (entry_group, account_id, transfer_id, leg, amount, created_at) VALUES
      ('30000000-0000-4000-a000-000000000001', '${ALICE}', '${T1}', 'DEBIT', 10, ${at}),
      ('30000000-0000-4000-a000-000000000001', '${BOB}', '${T1}', 'CREDIT', 10, ${at}),
      ('30000000-0000-4000-a000-000000000003', '${BOB}', '${T3}', 'DEBIT', 6, ${at}),
      ('30000000-0000-4000-a000-000000000003', '${ALICE}', '${T3}', 'CREDIT', 6, ${at});
    UPDATE accounts SET balance = 96 WHERE id = '${ALICE}';
    UPDATE accounts SET balance = 54 WHERE id = '${BOB}';
    INSERT INTO reservations (id, account_id, transfer_id, amount, status, expires_at, to_account_id, created_at) VALUES
      (gen_random_uuid(), '${ALICE}', '${T1}', 10, 'CONSUMED', now() + interval '1 day', '${BOB}', ${at}),
      ('${RESERVATION_OF_T2}', '${ALICE}', '${T2}', 4, 'RELEASED', now() + interval '1 day', '${BOB}', ${at}),
      (gen_random_uuid(), '${BOB}', '${T3}', 6, 'CONSUMED', now() + interval '1 day', '${ALICE}', ${at});`);
  orchestrator(`
    INSERT INTO transfers (id, idempotency_key, sender_id, sender_account_id, recipient_id, recipient_account_id, amount, currency, status, failure_reason, created_at) VALUES
      ('${T1}', '${KEY}', '${ALICE}', '${ALICE}', '${BOB}', '${BOB}', 10, 'EUR', 'POSTED', NULL, ${at}),
      ('${T2}', '${KEY_OF_T2}', '${ALICE}', '${ALICE}', '${BOB}', '${BOB}', 4, 'EUR', 'FAILED', 'POST_REJECTED', ${at}),
      ('${T3}', '${KEY_OF_T2}', '${BOB}', '${BOB}', '${ALICE}', '${ALICE}', 6, 'EUR', 'POSTED', NULL, ${at});
    INSERT INTO saga_steps (transfer_id, step, outcome) VALUES
      ('${T2}', 'RELEASE', 'RETRY'),
      ('${T2}', 'RELEASE', 'OK');`);
};

const check = (snapshot) => Object.fromEntries(runAccountingChecks({ compose, snapshot }).map(({ name, violations }) => [name, violations]));

const scenarioTest = (id, title, body) => it(`${title} (${id})`, body);

describe('the accounting checks against a run in PostgreSQL', { skip: hasDocker ? false : 'Docker is not available' }, () => {
  let snapshot;

  before(() => {
    container = docker(['run', '-d', '--rm', '-e', `POSTGRES_USER=${DATABASE_USER}`, '-e', 'POSTGRES_PASSWORD=unused', IMAGE]).trim();
    for (let attempt = 0; attempt < 60; attempt += 1) {
      // Only the final server listens on TCP: the temporary one of the image's initialisation is socket-only.
      const ready = spawnSync('docker', ['exec', container, 'psql', '-h', '127.0.0.1', '-U', DATABASE_USER, '-d', 'postgres', '-c', 'select 1']);
      if (ready.status === 0) {
        break;
      }
      Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 500);
    }
    sql('postgres', 'CREATE DATABASE ledger_template; CREATE DATABASE orchestrator_template;');
    sql('ledger_template', migrations('ledger-accounts-service').join('\n'));
    sql('orchestrator_template', migrations('transfer-orchestrator').join('\n'));
  });

  after(() => {
    if (container !== undefined) {
      spawnSync('docker', ['stop', '-t', '0', container]);
    }
  });

  beforeEach(() => {
    recreateDatabases();
    snapshot = openRun();
    runTransfers(snapshot);
  });

  scenarioTest('M6-S01', 'The total of all balances is unchanged in each currency', () => {
    assert.deepEqual(check(snapshot)['balance-totals'], []);
  });

  scenarioTest('M6-S02', 'Every account reconciles with the postings of the run', () => {
    const results = check(snapshot);

    assert.deepEqual([results['posting-totals'], results['account-reconciliation']], [[], []]);
  });

  scenarioTest('M6-S04', 'No transfer of the run is left half-done', () => {
    assert.deepEqual(check(snapshot)['half-done-transfers'], []);
  });

  scenarioTest('M6-S05', 'A submission repeated under the same key moves the money at most once', () => {
    assert.deepEqual(check(snapshot)['repeated-keys'], []);
  });

  scenarioTest('M6-S06', 'No balance goes negative, the hot recipient\'s included', () => {
    const results = check(snapshot);

    assert.deepEqual([results['negative-balances'], results['recipient-credits']], [[], []]);
  });

  it('passes every check on the whole healthy run', () => {
    assert.deepEqual(check(snapshot), ALL_PASS);
  });

  it('lets two senders use the same key', () => {
    assert.deepEqual(check(snapshot)['repeated-keys'], []);
  });

  it('credits a recipient of several completed transfers once for each', () => {
    const at = afterSnapshot(snapshot);
    ledger(`
      INSERT INTO postings (entry_group, account_id, transfer_id, leg, amount, created_at) VALUES
        ('30000000-0000-4000-a000-000000000004', '${ALICE}', '${T4}', 'DEBIT', 2, ${at}),
        ('30000000-0000-4000-a000-000000000004', '${BOB}', '${T4}', 'CREDIT', 2, ${at});
      UPDATE accounts SET balance = 94 WHERE id = '${ALICE}';
      UPDATE accounts SET balance = 56 WHERE id = '${BOB}';`);
    orchestrator(`
      INSERT INTO transfers (id, idempotency_key, sender_id, sender_account_id, recipient_id, recipient_account_id, amount, currency, status, failure_reason, created_at)
        VALUES ('${T4}', '${KEY_OF_T4}', '${ALICE}', '${ALICE}', '${BOB}', '${BOB}', 2, 'EUR', 'POSTED', NULL, ${at});`);

    assert.deepEqual(check(snapshot), ALL_PASS);
  });

  describe('keeps out what was created before the snapshot', () => {
    const beforeSnapshot = () => `'${snapshot.takenAt}'::timestamptz - interval '1 second'`;
    const oldTransfer = (id, key, status, at) => `
      INSERT INTO transfers (id, idempotency_key, sender_id, sender_account_id, recipient_id, recipient_account_id, amount, currency, status, failure_reason, created_at)
        VALUES ('${id}', '${key}', '${ALICE}', '${ALICE}', '${BOB}', '${BOB}', 1, 'EUR', '${status}', NULL, ${at});`;

    const olderRows = [
      {
        name: 'an active reservation',
        write: (at) =>
          ledger(`INSERT INTO reservations (id, account_id, transfer_id, amount, status, expires_at, to_account_id, created_at)
            VALUES (gen_random_uuid(), '${ALICE}', 'before-the-run', 1, 'ACTIVE', now() + interval '1 day', '${BOB}', ${at});`),
      },
      { name: 'a transfer left CLEARED', write: (at) => orchestrator(oldTransfer(T9, KEY_OF_T4, 'CLEARED', at)) },
      {
        name: 'a completed transfer without an effect',
        write: (at) => orchestrator(oldTransfer(T9, KEY_OF_T4, 'POSTED', at)),
      },
      {
        name: 'a second transfer under one sender and key',
        write: (at) =>
          orchestrator(`ALTER TABLE transfers DROP CONSTRAINT uq_transfer_idem; ${oldTransfer(T9, KEY, 'FAILED', at)}`),
      },
      {
        name: 'a release still due',
        write: (at) =>
          orchestrator(`${oldTransfer(T9, KEY_OF_T4, 'FAILED', at)}
            INSERT INTO saga_steps (transfer_id, step, outcome) VALUES ('${T9}', 'RELEASE', 'RETRY');`),
      },
      {
        name: 'an extra credit',
        write: (at) =>
          ledger(`INSERT INTO postings (entry_group, account_id, transfer_id, leg, amount, created_at)
            VALUES (gen_random_uuid(), '${BOB}', 'before-the-run', 'CREDIT', 3, ${at});`),
      },
      {
        name: 'a second accounting effect of a transfer of the run',
        write: (at) =>
          ledger(`INSERT INTO postings (entry_group, account_id, transfer_id, leg, amount, created_at) VALUES
            ('30000000-0000-4000-a000-0000000000f1', '${ALICE}', '${T1}', 'DEBIT', 10, ${at}),
            ('30000000-0000-4000-a000-0000000000f1', '${BOB}', '${T1}', 'CREDIT', 10, ${at});`),
      },
    ];

    for (const { name, write } of olderRows) {
      it(`ignores ${name}`, () => {
        write(beforeSnapshot());

        assert.deepEqual(check(snapshot), ALL_PASS);
      });
    }
  });

  describe('the bound of the run is the instant of the snapshot, excluded', () => {
    const rowsAt = (instant) => ({
      posting: () =>
        ledger(`INSERT INTO postings (entry_group, account_id, transfer_id, leg, amount, created_at)
          VALUES (gen_random_uuid(), '${BOB}', '${T9}', 'CREDIT', 3, ${instant});`),
      reservation: () =>
        ledger(`INSERT INTO reservations (id, account_id, transfer_id, amount, status, expires_at, to_account_id, created_at)
          VALUES ('${RESERVATION_OF_T9}', '${ALICE}', '${T9}', 1, 'ACTIVE', now() + interval '1 day', '${BOB}', ${instant});`),
      transfer: () =>
        orchestrator(`INSERT INTO transfers (id, idempotency_key, sender_id, sender_account_id, recipient_id, recipient_account_id, amount, currency, status, failure_reason, created_at)
          VALUES ('${T9}', '${KEY_OF_T4}', '${ALICE}', '${ALICE}', '${BOB}', '${BOB}', 1, 'EUR', 'CLEARED', NULL, ${instant});`),
    });
    const atSnapshot = () => `'${snapshot.takenAt}'::timestamptz`;
    const justAfterSnapshot = () => `'${snapshot.takenAt}'::timestamptz + interval '1 millisecond'`;

    for (const kind of ['posting', 'reservation', 'transfer']) {
      it(`ignores a ${kind} created exactly at the snapshot`, () => {
        rowsAt(atSnapshot())[kind]();

        assert.deepEqual(check(snapshot), ALL_PASS);
      });
    }

    it('counts a posting created one millisecond after the snapshot', () => {
      rowsAt(justAfterSnapshot()).posting();

      assert.deepEqual(check(snapshot), {
        ...ALL_PASS,
        'posting-totals': [{ currency: 'EUR', debit: '16.0000', credit: '19.0000' }],
        'account-reconciliation': [
          { accountId: BOB, opening: '50.0000', credit: '13.0000', debit: '6.0000', expected: '57.0000', closing: '54.0000' },
        ],
        'recipient-credits': [{ accountId: BOB, completed: 1, credited: 2 }],
      });
    });

    it('counts a reservation created one millisecond after the snapshot', () => {
      rowsAt(justAfterSnapshot()).reservation();

      assert.deepEqual(check(snapshot), {
        ...ALL_PASS,
        'half-done-transfers': [
          { reason: 'ACTIVE_RESERVATION', transferId: T9, reservationId: RESERVATION_OF_T9, accountId: ALICE, amount: '1.0000' },
        ],
      });
    });

    it('counts a transfer created one millisecond after the snapshot', () => {
      rowsAt(justAfterSnapshot()).transfer();

      assert.deepEqual(check(snapshot), {
        ...ALL_PASS,
        'half-done-transfers': [{ reason: 'INTERMEDIATE_TRANSFER', transferId: T9, status: 'CLEARED' }],
      });
    });
  });

  describe('fails, naming the culprits, once the invariant is broken on purpose', () => {
    const brokenRuns = [
      {
        name: 'an extra credit',
        break: (at) =>
          ledger(`
            INSERT INTO postings (entry_group, account_id, transfer_id, leg, amount, created_at)
              VALUES (gen_random_uuid(), '${BOB}', '${T9}', 'CREDIT', 3, ${at});
            UPDATE accounts SET balance = 57 WHERE id = '${BOB}';`),
        expected: {
          'balance-totals': [{ currency: 'EUR', opening: '150.0000', closing: '153.0000' }],
          'posting-totals': [{ currency: 'EUR', debit: '16.0000', credit: '19.0000' }],
          'recipient-credits': [{ accountId: BOB, completed: 1, credited: 2 }],
        },
      },
      {
        name: 'a balance moved without a posting',
        break: () => ledger(`UPDATE accounts SET balance = 55 WHERE id = '${BOB}';`),
        expected: {
          'balance-totals': [{ currency: 'EUR', opening: '150.0000', closing: '151.0000' }],
          'account-reconciliation': [
            { accountId: BOB, opening: '50.0000', credit: '10.0000', debit: '6.0000', expected: '54.0000', closing: '55.0000' },
          ],
        },
      },
      {
        name: 'a transfer left CLEARED',
        break: () => orchestrator(`UPDATE transfers SET status = 'CLEARED', failure_reason = NULL WHERE id = '${T2}';`),
        expected: { 'half-done-transfers': [{ reason: 'INTERMEDIATE_TRANSFER', transferId: T2, status: 'CLEARED' }] },
      },
      {
        name: 'a held reservation',
        break: () => ledger(`UPDATE reservations SET status = 'ACTIVE' WHERE transfer_id = '${T2}';`),
        expected: {
          'half-done-transfers': [
            { reason: 'ACTIVE_RESERVATION', transferId: T2, reservationId: RESERVATION_OF_T2, accountId: ALICE, amount: '4.0000' },
          ],
        },
      },
      {
        name: 'a release still due',
        break: () => orchestrator(`DELETE FROM saga_steps WHERE transfer_id = '${T2}' AND outcome = 'OK';`),
        expected: { 'half-done-transfers': [{ reason: 'RELEASE_DUE', transferId: T2, status: 'FAILED' }] },
      },
      {
        name: 'a duplicated accounting effect',
        break: (at) =>
          ledger(`
            INSERT INTO postings (entry_group, account_id, transfer_id, leg, amount, created_at) VALUES
              ('30000000-0000-4000-a000-0000000000f1', '${ALICE}', '${T1}', 'DEBIT', 10, ${at}),
              ('30000000-0000-4000-a000-0000000000f1', '${BOB}', '${T1}', 'CREDIT', 10, ${at});
            UPDATE accounts SET balance = 86 WHERE id = '${ALICE}';
            UPDATE accounts SET balance = 64 WHERE id = '${BOB}';`),
        expected: {
          'repeated-keys': [{ reason: 'SEVERAL_EFFECTS', transferId: T1, effects: 2 }],
          'recipient-credits': [{ accountId: BOB, completed: 1, credited: 2 }],
        },
      },
      {
        name: 'a completed transfer without any effect',
        break: () => ledger(`DELETE FROM postings WHERE transfer_id = '${T1}'; UPDATE accounts SET balance = 106 WHERE id = '${ALICE}'; UPDATE accounts SET balance = 44 WHERE id = '${BOB}';`),
        expected: {
          'repeated-keys': [{ reason: 'COMPLETED_WITHOUT_EFFECT', transferId: T1 }],
          'recipient-credits': [{ accountId: BOB, completed: 1, credited: 0 }],
        },
      },
      {
        name: 'a second transfer under one sender and key',
        break: (at) =>
          orchestrator(`
            ALTER TABLE transfers DROP CONSTRAINT uq_transfer_idem;
            INSERT INTO transfers (id, idempotency_key, sender_id, sender_account_id, recipient_id, recipient_account_id, amount, currency, status, failure_reason, created_at)
              VALUES ('${T9}', '${KEY}', '${ALICE}', '${ALICE}', '${BOB}', '${BOB}', 10, 'EUR', 'FAILED', 'POST_REJECTED', ${at});`),
        expected: { 'repeated-keys': [{ reason: 'SEVERAL_TRANSFERS', senderId: ALICE, idempotencyKey: KEY, transferIds: [T1, T9] }] },
      },
      {
        name: 'a negative balance',
        break: () =>
          ledger(`
            ALTER TABLE accounts DROP CONSTRAINT accounts_balance_check;
            UPDATE accounts SET balance = -2 WHERE id = '${ALICE}';
            DELETE FROM postings WHERE transfer_id = '${T3}';
            UPDATE accounts SET balance = 0 WHERE id = '${BOB}';`),
        expected: {
          'balance-totals': [{ currency: 'EUR', opening: '150.0000', closing: '-2.0000' }],
          'account-reconciliation': [
            { accountId: ALICE, opening: '100.0000', credit: '0.0000', debit: '10.0000', expected: '90.0000', closing: '-2.0000' },
            { accountId: BOB, opening: '50.0000', credit: '10.0000', debit: '0.0000', expected: '60.0000', closing: '0.0000' },
          ],
          'negative-balances': [{ accountId: ALICE, balance: '-2.0000' }],
          'repeated-keys': [{ reason: 'COMPLETED_WITHOUT_EFFECT', transferId: T3 }],
          'recipient-credits': [{ accountId: ALICE, completed: 1, credited: 0 }],
        },
      },
    ];

    for (const brokenRun of brokenRuns) {
      it(brokenRun.name, () => {
        brokenRun.break(afterSnapshot(snapshot));
        const results = check(snapshot);

        assert.deepEqual(results, { ...ALL_PASS, ...brokenRun.expected });
      });
    }
  });
});

describe('formatAccountingReport', () => {
  it('prints a passing check on one line and a failing one with each culprit on its own line', () => {
    assert.equal(
      formatAccountingReport([
        { name: 'balance-totals', violations: [] },
        { name: 'negative-balances', violations: [{ accountId: 'a', balance: '-1.0000' }, { accountId: 'b', balance: '-2.0000' }] },
      ]),
      [
        'PASS balance-totals',
        'FAIL negative-balances: 2 violation(s)',
        '  {"accountId":"a","balance":"-1.0000"}',
        '  {"accountId":"b","balance":"-2.0000"}',
      ].join('\n'),
    );
  });
});
