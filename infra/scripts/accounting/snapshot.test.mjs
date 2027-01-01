import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, it } from 'node:test';
import { SNAPSHOT_COMMAND, takeSnapshot } from './snapshot.mjs';

const ROW = JSON.stringify({
  balances: { 'id-1': { currency: 'EUR', balance: '2000.0000' } },
  balanceTotals: { EUR: '2000.0000' },
  postingTotals: {},
});

describe('takeSnapshot', () => {
  it('queries the ledger database from its container and writes the opening state with the time it was taken', () => {
    const file = join(mkdtempSync(join(tmpdir(), 'snapshot-')), 'snapshot.json');
    const calls = [];

    const snapshot = takeSnapshot({
      compose: { exec: (service, args) => (calls.push([service, args]), `${ROW}\n`) },
      file,
      now: () => new Date('2026-12-18T10:00:00.000Z'),
    });

    assert.deepEqual(calls, [['postgres-ledger', SNAPSHOT_COMMAND]]);
    assert.deepEqual(snapshot, {
      takenAt: '2026-12-18T10:00:00.000Z',
      balances: { 'id-1': { currency: 'EUR', balance: '2000.0000' } },
      balanceTotals: { EUR: '2000.0000' },
      postingTotals: {},
    });
    assert.deepEqual(JSON.parse(readFileSync(file, 'utf8')), snapshot);
  });

  it('runs the query of the snapshot file through psql as the schema owner of the ledger database', () => {
    assert.deepEqual(SNAPSHOT_COMMAND, [
      'sh',
      '-c',
      'psql -U "$POSTGRES_USER" -d ledger_svc --no-psqlrc -At -c "$1"',
      'sh',
      readFileSync(new URL('../../load/snapshot.sql', import.meta.url), 'utf8'),
    ]);
  });
});
