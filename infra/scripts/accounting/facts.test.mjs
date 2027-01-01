import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { buildFactsCommand, readAccountingFacts } from './facts.mjs';

const read = (name) => readFileSync(new URL(`../../load/checks/${name}`, import.meta.url), 'utf8');

describe('buildFactsCommand', () => {
  it('pipes the query into psql as the schema owner of the database, with the start of the run as a variable', () => {
    assert.deepEqual(buildFactsCommand({ database: 'ledger_svc', query: 'SELECT 1', runStart: '2026-12-18T10:00:00.000Z' }), [
      'sh',
      '-c',
      'printf "%s" "$1" | psql -U "$POSTGRES_USER" -d ledger_svc --no-psqlrc -At -v ON_ERROR_STOP=1 -v "run_start=$2" -f -',
      'sh',
      'SELECT 1',
      '2026-12-18T10:00:00.000Z',
    ]);
  });
});

describe('readAccountingFacts', () => {
  it('reads the ledger facts in the ledger database container and the orchestrator facts in its own', () => {
    const calls = [];
    const answers = { 'postgres-ledger': '{"balances":{}}\n', 'postgres-orchestrator': '{"duplicates":[]}\n' };

    const facts = readAccountingFacts({
      compose: { exec: (service, command) => (calls.push([service, command]), answers[service]) },
      snapshot: { takenAt: '2026-12-18T10:00:00.000Z' },
    });

    assert.deepEqual(facts, { ledger: { balances: {} }, orchestrator: { duplicates: [] } });
    assert.deepEqual(calls, [
      ['postgres-ledger', buildFactsCommand({ database: 'ledger_svc', query: read('ledger-facts.sql'), runStart: '2026-12-18T10:00:00.000Z' })],
      [
        'postgres-orchestrator',
        buildFactsCommand({ database: 'orchestrator_svc', query: read('orchestrator-facts.sql'), runStart: '2026-12-18T10:00:00.000Z' }),
      ],
    ]);
  });
});
