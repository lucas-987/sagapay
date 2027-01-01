import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, it } from 'node:test';
import { createChaosSteps } from './steps.mjs';

const harness = ({ workloadResult = { status: 0, stdout: '', stderr: '', timedOut: false }, execOutput = '7' } = {}) => {
  const requested = [];
  const runDirectory = mkdtempSync(join(tmpdir(), 'chaos-steps-'));
  const calls = [];
  const times = [new Date('2026-01-01T10:00:00.000Z'), new Date('2026-01-01T10:00:07.000Z')];
  const compose = {
    up: (options) => calls.push(['up', options]),
    kill: (service) => calls.push(['kill', service]),
    startService: (service, options) => calls.push(['startService', service, options]),
    listUnreadyServices: () => ['keycloak'],
    exec: (service, command) => {
      calls.push(['exec', service, command]);
      return typeof execOutput === 'function' ? execOutput(service) : execOutput;
    },
    down: () => calls.push(['down']),
  };
  const run = { runDirectory, files: { snapshot: join(runDirectory, 'snapshot.json') }, settings: { profile: 'functional' } };
  const steps = createChaosSteps({
    prepareStack: async () => ({ run, compose, grafanaUrl: 'http://127.0.0.1:3000' }),
    fetchJson: async (url) => {
      requested.push(new URL(url));
      return { ok: true, json: async () => ({ answered: true, traces: [], data: { result: [] } }) };
    },
    getWorkloadCommand: (directory) => ({ command: 'docker', args: ['run', directory] }),
    startCommand: async (command, args, environment, options) => {
      calls.push(['startCommand', command, args, environment, options]);
      return workloadResult;
    },
    now: () => times.shift(),
    describeMachine: () => ({ cpuCount: 2 }),
    reportSettings: (arguments_) => calls.push(['reportSettings', arguments_.settings, arguments_.compose === compose]),
  });
  return { steps, run, runDirectory, calls, requested };
};

const signal = new AbortController().signal;

describe('createChaosSteps, the telemetry', () => {
  const SNAPSHOT = { takenAt: '2026-01-01T09:59:00.000Z' };

  it('reads the logs of the submission trace and the logs of the transfer through Grafana, from the opening of the run to now', async () => {
    const { steps, requested } = harness();
    await steps.prepare();

    const logs = await steps.readFollowedTransferLogs(SNAPSHOT, { transferId: 'transfer-1', submission: { traceId: 'trace-1' } });

    assert.deepEqual(Object.keys(logs), ['traceLogs', 'transferLogs']);
    assert.equal(requested.length, 2);
    assert.ok(requested.every((url) => url.origin + url.pathname === 'http://127.0.0.1:3000/api/datasources/proxy/uid/loki/loki/api/v1/query_range'));
    assert.deepEqual(
      requested.map((url) => ['query', 'start', 'end'].map((name) => url.searchParams.get(name))),
      [
        ['{service_name=~".+"} | trace_id="trace-1"', '1767261540000000000', '1767261600000000000'],
        ['{service_name=~".+"} | transfer_id="transfer-1"', '1767261540000000000', '1767261600000000000'],
      ],
    );
  });

  it('reads the telemetry of an outage through Grafana, from the opening of the run', async () => {
    const { steps, requested } = harness();
    await steps.prepare();
    const outage = {
      killedAt: '2026-01-01T10:00:10.000Z',
      restartedAt: '2026-01-01T10:00:30.000Z',
      readyAt: '2026-01-01T10:00:40.000Z',
      affected: { count: 1, transfers: [{ id: 'transfer-1', status: 'POSTED' }] },
    };

    const telemetry = await steps.readOutageTelemetry(SNAPSHOT, outage);

    assert.deepEqual(Object.keys(telemetry), ['up', 'balance', 'unsettled', 'settled', 'transfers']);
    assert.ok(requested.every((url) => url.origin === 'http://127.0.0.1:3000' && url.pathname.startsWith('/api/datasources/proxy/uid/')));
    assert.equal(requested.find((url) => url.searchParams.get('query')?.includes('transfer initiated')).searchParams.get('start'), '1767261540000000000');
  });
});

describe('createChaosSteps', () => {
  it('prepares the stack once and hands its run over', async () => {
    const { steps, run } = harness();

    assert.equal(await steps.prepare(), run);
  });

  it('writes the evidence as a JSON file of the run directory', async () => {
    const { steps, run, runDirectory } = harness();

    steps.recordEvidence(run, 'outage', { killedAt: 'x' });

    assert.equal(readFileSync(join(runDirectory, 'outage.json'), 'utf8'), '{\n  "killedAt": "x"\n}\n');
  });

  it('starts the stack with the startup bound', async () => {
    const { steps, run, calls } = harness();
    await steps.prepare();

    await steps.startStack({ timeoutSeconds: 90 });

    assert.deepEqual(calls, [['up', { timeoutSeconds: 90 }]]);
  });

  it('kills the ledger and starts it again with the startup bound', async () => {
    const { steps, calls } = harness();
    await steps.prepare();

    await steps.killLedger();
    await steps.startLedger({ timeoutSeconds: 45 });

    assert.deepEqual(calls, [
      ['kill', 'ledger-accounts-service'],
      ['startService', 'ledger-accounts-service', { timeoutSeconds: 45 }],
    ]);
  });

  it('kills Kafka and starts it again with the startup bound', async () => {
    const { steps, calls } = harness();
    await steps.prepare();

    await steps.killKafka();
    await steps.startKafka({ timeoutSeconds: 45 });

    assert.deepEqual(calls, [
      ['kill', 'kafka'],
      ['startService', 'kafka', { timeoutSeconds: 45 }],
    ]);
  });

  const OUTBOX_QUERY = readFileSync(new URL('../../load/chaos/outbox-events.sql', import.meta.url), 'utf8');

  for (const [service, database] of [
    ['postgres-orchestrator', 'orchestrator_svc'],
    ['postgres-fraud', 'fraud_svc'],
  ]) {
    it(`reads the outbox of ${database} with the query of the outbox events, and returns what it prints`, async () => {
      const event = { id: 'e-1', type: 'TransferPosted.v1', aggregateId: 't-1', createdAt: '2026-01-01T10:00:00.000Z' };
      const { steps, calls } = harness({ execOutput: `${JSON.stringify({ deletedCount: 2, events: [event] })}\n` });
      await steps.prepare();

      const outbox = await steps.readOutboxEvents({ service, database });

      assert.deepEqual(outbox, { deletedCount: 2, events: [event] });
      assert.deepEqual(calls, [
        [
          'exec',
          service,
          ['sh', '-c', `printf "%s" "$1" | psql -U "$POSTGRES_USER" -d ${database} --no-psqlrc -At -v ON_ERROR_STOP=1 -f -`, 'sh', OUTBOX_QUERY],
        ],
      ]);
    });
  }

  it('reads the ids published to the topic it is given', async () => {
    const answers = ['payments.fraud.results:0:1\n', 'f-1\n'];
    const { steps, calls } = harness({ execOutput: () => answers.shift() });
    await steps.prepare();

    assert.deepEqual(await steps.readPublishedEventIds('payments.fraud.results'), ['f-1']);
    assert.deepEqual(
      calls.map(([method, service, command]) => [method, service, command.slice(-2)]),
      [
        ['exec', 'kafka', ['--topic', 'payments.fraud.results']],
        ['exec', 'kafka', ['payments.fraud.results', '1']],
      ],
    );
  });

  it('lists the services that are not ready', async () => {
    const { steps } = harness();
    await steps.prepare();

    assert.deepEqual(await steps.findUnreadyServices(), ['keycloak']);
  });

  it('reports the settings of the run read from the Compose project', async () => {
    const { steps, run, calls } = harness();
    await steps.prepare();

    await steps.reportSettings(run);

    assert.deepEqual(calls, [['reportSettings', { profile: 'functional' }, true]]);
  });

  it('writes the opening snapshot in the run directory and returns it', async () => {
    const { steps, run } = harness({ execOutput: '{"balances":{}}' });
    await steps.prepare();

    const snapshot = await steps.snapshot(run);

    assert.deepEqual(snapshot, { takenAt: '2026-01-01T10:00:00.000Z', balances: {} });
    assert.deepEqual(JSON.parse(readFileSync(run.files.snapshot, 'utf8')), snapshot);
  });

  it('counts the postings of the run in the ledger database from the time of the snapshot', async () => {
    const { steps, calls } = harness({ execOutput: '42' });
    await steps.prepare();

    assert.equal(await steps.countPostings({ takenAt: '2026-01-01T09:59:59.000Z' }), 42);
    assert.deepEqual([calls[0][1], calls[0][2].at(-1)], ['postgres-ledger', 'run_start=2026-01-01T09:59:59.000Z']);
  });

  it('lists the unsettled transfers of the run from the time of the snapshot', async () => {
    const unsettled = { count: 1, transfers: [{ id: 't-1', status: 'CLEARED' }] };
    const { steps, calls } = harness({ execOutput: JSON.stringify(unsettled) });
    await steps.prepare();

    assert.deepEqual(await steps.findUnsettled({ takenAt: '2026-01-01T09:59:59.000Z' }), unsettled);
    assert.deepEqual(calls[0][2].slice(-2), ['run_start=2026-01-01T09:59:59.000Z', 'list_limit=20']);
  });

  it('lists the affected transfers from the time of the snapshot and of the ledger being back', async () => {
    const affected = { count: 1, transfers: [{ id: 't-1', status: 'FAILED' }] };
    const { steps, calls } = harness({ execOutput: JSON.stringify(affected) });
    await steps.prepare();

    const found = await steps.findAffected({ takenAt: '2026-01-01T09:59:59.000Z' }, { readyAt: '2026-01-01T10:05:00.000Z' });

    assert.deepEqual(found, affected);
    assert.deepEqual(calls[0][2].slice(-3), [
      'run_start=2026-01-01T09:59:59.000Z',
      'ready_at=2026-01-01T10:05:00.000Z',
      'list_limit=20',
    ]);
  });

  it('runs the seven accounting checks on the snapshot and the closing facts', async () => {
    const facts = {
      'postgres-ledger': { balances: {}, runPostings: {}, runEffects: {}, activeReservations: [] },
      'postgres-orchestrator': { duplicates: [], completedTransferIds: [], completedByRecipient: {}, intermediate: [], releasesDue: [] },
    };
    const { steps } = harness({ execOutput: (service) => JSON.stringify(facts[service]) });
    await steps.prepare();
    const snapshot = { takenAt: '2026-01-01T09:59:59.000Z', balances: {}, balanceTotals: {}, postingTotals: {} };

    assert.deepEqual(
      (await steps.runChecks(snapshot)).map(({ name, violations }) => [name, violations]),
      [
        ['balance-totals', []],
        ['posting-totals', []],
        ['account-reconciliation', []],
        ['half-done-transfers', []],
        ['repeated-keys', []],
        ['negative-balances', []],
        ['recipient-credits', []],
      ],
    );
  });

  it('removes the stack', async () => {
    const { steps, run, calls } = harness();
    await steps.prepare();

    await steps.removeStack(run);

    assert.deepEqual(calls, [['down']]);
  });

  it('counts the completed transfers of the run in the orchestrator database from the time of the snapshot', async () => {
    const { steps, calls } = harness();
    await steps.prepare();

    assert.equal(await steps.countCompleted({ takenAt: '2026-01-01T09:59:59.000Z' }), 7);
    assert.equal(calls[0][1], 'postgres-orchestrator');
    assert.equal(calls[0][2].at(-1), 'run_start=2026-01-01T09:59:59.000Z');
  });

  describe('the workload', () => {
    it('runs k6 for the run directory and gives its status with the times it started and ended', async () => {
      const { steps, run, runDirectory, calls } = harness();

      const result = await steps.startWorkload(run, { signal, timeoutSeconds: 900 });

      assert.deepEqual(result, {
        status: 0,
        startedAt: new Date('2026-01-01T10:00:00.000Z'),
        endedAt: new Date('2026-01-01T10:00:07.000Z'),
      });
      assert.deepEqual(calls, [['startCommand', 'docker', ['run', runDirectory], {}, { timeoutMs: 900000, signal }]]);
    });

    it('gives the exit status of a failed k6 as it is', async () => {
      const { steps, run } = harness({ workloadResult: { status: 99, stdout: '', stderr: '' } });

      assert.equal((await steps.startWorkload(run, { signal, timeoutSeconds: 900 })).status, 99);
    });

    it('rejects when k6 never ran to its end', async () => {
      const { steps, run } = harness({ workloadResult: { status: null, stdout: '', stderr: 'spawn docker ENOENT' } });

      await assert.rejects(steps.startWorkload(run, { signal, timeoutSeconds: 900 }), { message: 'k6 did not finish: docker run ' + run.runDirectory + '; stderr: spawn docker ENOENT' });
    });

    it('rejects naming its bound when k6 did not end within it', async () => {
      const { steps, run } = harness({ workloadResult: { status: null, stdout: '', stderr: '', timedOut: true } });

      await assert.rejects(steps.startWorkload(run, { signal, timeoutSeconds: 900 }), { message: 'the workload did not end within 900s' });
    });

    it('reads the summary k6 left in the run directory', async () => {
      const { steps, run, runDirectory } = harness();
      writeFileSync(join(runDirectory, 'summary.json'), '{"metrics":{}}');

      assert.deepEqual(await steps.readSummary(run), { metrics: {} });
    });

    it('names the file when k6 left no summary', async () => {
      const { steps, run, runDirectory } = harness();

      assert.throws(() => steps.readSummary(run), { message: `cannot read ${join(runDirectory, 'summary.json')}: ENOENT` });
    });
  });
});
