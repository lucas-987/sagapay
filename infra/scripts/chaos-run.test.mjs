import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { spawnSync } from 'node:child_process';
import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { runChaos, reportChaosRun } from './chaos-run.mjs';

const at = (seconds) => new Date(Date.UTC(2026, 0, 1, 10, 0, 0) + seconds * 1000);
const scenarioTest = (id, title, body) => it(`${title} (${id})`, body);

const SETTINGS = {
  profile: 'functional',
  seed: 1,
  runDirectory: '/runs/one',
  keep: false,
  startupTimeoutSeconds: 600,
  recoveryTimeoutSeconds: 2,
  observeTimeoutSeconds: 3,
  outageAfterCompleted: 10,
  outageSeconds: 10,
  workloadTimeoutSeconds: 900,
};

const RUN = { runDirectory: '/runs/one', files: {}, settings: { profile: 'functional' } };
const SNAPSHOT = { takenAt: '2026-01-01T09:59:59.000Z', balances: {}, balanceTotals: {} };
const MACHINE = { platform: 'linux', cpuCount: 4 };
const SUMMARY = {
  metrics: {
    transfers_accepted: { values: { count: 200 } },
    http_req_duration: { values: { avg: 10, 'p(95)': 20, max: 30 } },
  },
};
const PASSING_CHECKS = ['balance-totals', 'posting-totals'].map((name) => ({ name, violations: [] }));
const NONE = { count: 0, transfers: [] };
const ONE_AFFECTED = { count: 1, transfers: [{ id: 't-affected', status: 'FAILED' }] };

// The clock moves only when the run waits, so every time of the evidence is known in advance.
const harness = (overrides = {}) => {
  let clockSeconds = 0;
  const events = [];
  const recorded = {};
  const files = [];
  const received = [];
  const stoppedWorkload = { value: false };
  const waits = [];
  const unsettledAnswers = [...(overrides.unsettledAnswers ?? [NONE])];
  const completedAnswers = [...(overrides.completedAnswers ?? [10])];
  const note = (name) => events.push(name);
  const steps = {
    prepare: async () => {
      note('prepare');
      return RUN;
    },
    recordEvidence: (_run, name, data) => {
      note(`record ${name}`);
      if (name === 'result' && overrides.resultError !== undefined) {
        throw overrides.resultError;
      }
      files.push(`${name}.json`);
      recorded[name] = structuredClone(data);
    },
    describeMachine: () => MACHINE,
    startStack: async ({ timeoutSeconds }) => {
      note(`start ${timeoutSeconds}`);
      if (overrides.startError !== undefined) {
        throw overrides.startError;
      }
    },
    findUnreadyServices: () => {
      if (overrides.unreadyError !== undefined) {
        throw overrides.unreadyError;
      }
      return overrides.unreadyServices ?? [];
    },
    reportSettings: () => note('report'),
    snapshot: async () => {
      note('snapshot');
      files.push('snapshot.json');
      return SNAPSHOT;
    },
    startWorkload: (_run, { signal, timeoutSeconds }) => {
      note(`startWorkload ${timeoutSeconds}`);
      if (overrides.workloadUntilStopped) {
        return new Promise((_resolve, reject) => {
          signal.addEventListener('abort', () => {
            stoppedWorkload.value = true;
            reject(new Error('k6 did not finish: stopped'));
          });
        });
      }
      files.push('summary.json');
      return overrides.workload ?? Promise.resolve({ status: 0, startedAt: at(0), endedAt: at(10) });
    },
    countCompleted: (snapshot) => {
      received.push(['countCompleted', snapshot]);
      note('countCompleted');
      return completedAnswers.length > 1 ? completedAnswers.shift() : completedAnswers[0];
    },
    killLedger: () => note('killLedger'),
    startLedger: async ({ timeoutSeconds }) => {
      note(`startLedger ${timeoutSeconds}`);
      if (overrides.ledgerError !== undefined) {
        throw overrides.ledgerError;
      }
    },
    findUnsettled: (snapshot) => {
      received.push(['findUnsettled', snapshot]);
      note('findUnsettled');
      return unsettledAnswers.length > 1 ? unsettledAnswers.shift() : unsettledAnswers[0];
    },
    readSummary: (run) => {
      received.push(['readSummary', run]);
      return SUMMARY;
    },
    countPostings: (snapshot) => {
      received.push(['countPostings', snapshot]);
      return 210;
    },
    findAffected: (snapshot, { readyAt }) => {
      received.push(['findAffected', snapshot]);
      note(`findAffected ${readyAt}`);
      return overrides.affected ?? ONE_AFFECTED;
    },
    runChecks: (snapshot) => {
      received.push(['runChecks', snapshot]);
      note('runChecks');
      return overrides.checks ?? PASSING_CHECKS;
    },
    removeStack: async () => {
      note('stop');
      if (overrides.stopError !== undefined) {
        throw overrides.stopError;
      }
    },
  };
  const execute = (settings = SETTINGS) =>
    runChaos({
      steps,
      settings,
      now: () => at(clockSeconds),
      wait: async (milliseconds) => {
        waits.push(milliseconds);
        clockSeconds += milliseconds / 1000;
      },
      warn: (message) => events.push(`warn ${message}`),
    });
  return { execute, events, recorded, waits, files, received, stoppedWorkload };
};

const settle = async (promise) => {
  try {
    return { value: await promise };
  } catch (error) {
    return { error };
  }
};

describe('runChaos', () => {
  scenarioTest('M6-S11', 'A passing run records its evidence', async () => {
    const { execute, recorded, files, received } = harness({ unsettledAnswers: [{ count: 2, transfers: [] }, NONE], completedAnswers: [10] });

    assert.equal(await execute(), 0);

    assert.deepEqual(recorded, {
      'chaos-settings': {
        profile: 'functional',
        seed: 1,
        startupTimeoutSeconds: 600,
        recoveryTimeoutSeconds: 2,
        observeTimeoutSeconds: 3,
        outageAfterCompleted: 10,
        outageSeconds: 10,
        workloadTimeoutSeconds: 900,
      },
      machine: MACHINE,
      outage: {
        killedAt: at(0).toISOString(),
        restartedAt: at(10).toISOString(),
        readyAt: at(10).toISOString(),
        outageSeconds: 10,
        affected: ONE_AFFECTED,
      },
      performance: {
        workloadSeconds: 10,
        settledAfterSeconds: 10.5,
        transfersAccepted: 200,
        acceptedPerSecond: 20,
        transfersCompleted: 10,
        completedPerSecond: 0.95,
        postings: 210,
        postingsPerSecond: 20,
        latencyMs: { average: 10, p95: 20, max: 30 },
        consumerLag: null,
      },
      checks: PASSING_CHECKS.map(({ name }) => ({ name, passed: true, violations: [] })),
      result: { passed: true, reason: null },
    });
    assert.deepEqual([...new Set(files)].sort(), [
      'chaos-settings.json', 'checks.json', 'machine.json', 'outage.json', 'performance.json',
      'result.json', 'snapshot.json', 'summary.json',
    ]);
    assert.deepEqual(
      received.map(([step]) => step).sort(),
      ['countCompleted', 'countCompleted', 'countPostings', 'findAffected', 'findUnsettled', 'findUnsettled', 'readSummary', 'runChecks'],
    );
    assert.deepEqual(received.filter(([step]) => step !== 'readSummary').map(([, snapshot]) => snapshot === SNAPSHOT), Array(7).fill(true));
    assert.deepEqual(received.find(([step]) => step === 'readSummary')[1], RUN);
  });

  it('runs the steps in order: stack, snapshot, workload, outage, settling, affected transfer, checks, removal', async () => {
    const { execute, events } = harness({ unsettledAnswers: [{ count: 2, transfers: [] }, NONE] });

    await execute();

    assert.deepEqual(events, [
      'prepare',
      'record chaos-settings',
      'record machine',
      'start 600',
      'report',
      'snapshot',
      'startWorkload 900',
      'countCompleted',
      'killLedger',
      'record outage',
      'startLedger 600',
      'record outage',
      'findUnsettled',
      'findUnsettled',
      'countCompleted',
      'record performance',
      `findAffected ${at(10).toISOString()}`,
      'record outage',
      'runChecks',
      'record checks',
      'stop',
      'record result',
    ]);
  });

  it('keeps the ledger down for the outage setting, and polls the completed transfers until enough are seen', async () => {
    const { execute, waits, events } = harness({ completedAnswers: [0, 4, 10] });

    await execute();

    assert.deepEqual(waits, [500, 500, 10000]);
    assert.equal(events.filter((event) => event === 'countCompleted').length, 4);
  });

  it('leaves the stack up when asked to keep it', async () => {
    const { execute, events } = harness();

    await execute({ ...SETTINGS, keep: true });

    assert.equal(events.includes('stop'), false);
  });

  describe('a run that cannot prove recovery fails and says why', () => {
    const failing = [
      {
        cause: 'the stack does not become ready in time',
        overrides: { startError: new Error('compose up failed'), unreadyServices: ['keycloak', 'kafka'] },
        reason: 'the stack did not become ready within 600s: keycloak, kafka not ready',
        kept: ['chaos-settings', 'machine', 'result'],
      },
      {
        cause: 'no transfer was caught by the outage',
        overrides: { affected: NONE },
        reason: 'the outage affected no transfer: no transfer created before the ledger was back called it afterwards',
        kept: ['chaos-settings', 'machine', 'outage', 'performance', 'result'],
      },
      {
        cause: 'the run\'s transfers do not settle in time after restart',
        overrides: {
          unsettledAnswers: [
            { count: 25, transfers: [{ id: 't-1', status: 'INITIATED' }, { id: 't-2', status: 'CLEARED' }] },
          ],
        },
        reason: '25 transfer(s) of the run still unsettled 2s after the ledger was back: t-1 (INITIATED), t-2 (CLEARED) and 23 more',
        kept: ['chaos-settings', 'machine', 'outage', 'result'],
      },
      {
        cause: 'an accounting check does not hold',
        overrides: {
          checks: [
            { name: 'balance-totals', violations: [] },
            { name: 'account-reconciliation', violations: [{ accountId: 'acc-1', opening: '10.0000', closing: '12.0000' }] },
          ],
        },
        reason:
          'an accounting check does not hold\n' +
          'FAIL account-reconciliation: 1 violation(s)\n' +
          '  {"accountId":"acc-1","opening":"10.0000","closing":"12.0000"}',
        kept: ['chaos-settings', 'machine', 'outage', 'performance', 'checks', 'result'],
      },
    ];

    for (const { cause, overrides, reason, kept } of failing) {
      scenarioTest('M6-S12', `${cause}: it fails naming its reason and keeps the evidence so far`, async () => {
        const { execute, recorded } = harness(overrides);

        const { error } = await settle(execute());

        assert.equal(error.message, reason);
        assert.deepEqual(Object.keys(recorded).sort(), [...kept].sort());
        assert.deepEqual(recorded.result, { passed: false, reason });
      });
    }
  });

  it('says why the stack did not start when no service is reported not ready', async () => {
    const { execute } = harness({ startError: new Error('docker compose up failed with status 1: build error') });

    const { error } = await settle(execute());

    assert.equal(error.message, 'the stack did not start: docker compose up failed with status 1: build error');
  });

  it('stops before the workload when the stack is not ready, and removes it', async () => {
    const { execute, events } = harness({ startError: new Error('x') });

    await settle(execute());

    assert.deepEqual(events.slice(-2), ['stop', 'record result']);
    assert.equal(events.includes('snapshot'), false);
  });

  describe('the recovery bound', () => {
    it('accepts transfers that settle exactly at the bound', async () => {
      const unsettled = { count: 1, transfers: [{ id: 't-1', status: 'CLEARED' }] };
      const { execute, waits } = harness({ unsettledAnswers: [unsettled, unsettled, unsettled, unsettled, NONE] });

      assert.equal(await execute(), 0);
      assert.deepEqual(waits, [10000, 500, 500, 500, 500]);
    });

    it('stops at the bound, counting from the moment the ledger is back', async () => {
      const unsettled = { count: 1, transfers: [{ id: 't-1', status: 'CLEARED' }] };
      const { execute, waits, events } = harness({ unsettledAnswers: [unsettled] });

      await settle(execute());

      assert.deepEqual(waits, [10000, 500, 500, 500, 500]);
      assert.equal(events.filter((event) => event === 'findUnsettled').length, 5);
    });
  });

  describe('the workload is bounded end to end', () => {
    it('stops the workload when no outage starts within the observation bound, and reports that cause', { timeout: 5000 }, async () => {
      const { execute, stoppedWorkload } = harness({ workloadUntilStopped: true, completedAnswers: [4] });

      const { error } = await settle(execute());

      assert.equal(error.message, 'no outage started: 4 of 10 transfers completed within 3s');
      assert.equal(stoppedWorkload.value, true);
    });

    it('stops the workload when the ledger does not become ready again, and reports that cause', { timeout: 5000 }, async () => {
      const { execute, stoppedWorkload } = harness({ workloadUntilStopped: true, ledgerError: new Error('timeout') });

      const { error } = await settle(execute());

      assert.equal(error.message, 'the ledger did not become ready again within 600s: timeout');
      assert.equal(stoppedWorkload.value, true);
    });

    it('does not stop a workload that ended', async () => {
      const { execute, stoppedWorkload } = harness();

      await execute();

      assert.equal(stoppedWorkload.value, false);
    });

    it('fails with the reason the workload gives when it does not end within its bound', async () => {
      const { execute } = harness({ workload: Promise.reject(new Error('the workload did not end within 900s')) });

      const { error } = await settle(execute());

      assert.equal(error.message, 'the workload did not end within 900s');
    });
  });

  describe('a failure of the evidence or of the diagnosis never hides the cause', () => {
    it('keeps the failure of the run when its result cannot be recorded, and warns', async () => {
      const { execute, events } = harness({ affected: NONE, resultError: new Error('no space left') });

      const { error } = await settle(execute());

      assert.equal(error.message, 'the outage affected no transfer: no transfer created before the ledger was back called it afterwards');
      assert.equal(events.includes('warn the result could not be recorded: no space left'), true);
    });

    it('reports the failure to start when the services not ready cannot be listed', async () => {
      const { execute } = harness({ startError: new Error('compose up failed'), unreadyError: new Error('compose ps failed') });

      const { error } = await settle(execute());

      assert.equal(error.message, 'the stack did not start: compose up failed');
    });
  });

  it('fails without an outage when too few transfers complete within the observation bound', async () => {
    const { execute, events, recorded } = harness({ completedAnswers: [4] });

    const { error } = await settle(execute());

    assert.equal(error.message, 'no outage started: 4 of 10 transfers completed within 3s');
    assert.equal(events.includes('killLedger'), false);
    assert.deepEqual(recorded.result, { passed: false, reason: error.message });
  });

  it('fails with the exit status of the workload when it fails', async () => {
    const { execute } = harness({ workload: Promise.resolve({ status: 99, startedAt: at(0), endedAt: at(10) }) });

    const { error } = await settle(execute());

    assert.equal(error.message, 'the workload failed with exit status 99');
  });

  it('does not wait for the observation bound when the workload has already failed', async () => {
    const { execute, events } = harness({
      completedAnswers: [0],
      workload: Promise.resolve({ status: 99, startedAt: at(0), endedAt: at(1) }),
    });

    await settle(execute());

    assert.equal(events.includes('killLedger'), false);
    assert.equal(events.filter((event) => event === 'countCompleted').length, 1);
  });

  it('fails with the reason of a workload that could not run', async () => {
    const { execute } = harness({ workload: Promise.reject(new Error('k6 did not finish: docker run')) });

    const { error } = await settle(execute());

    assert.equal(error.message, 'k6 did not finish: docker run');
  });

  it('names the ledger when it is not ready again within the startup bound', async () => {
    const { execute, recorded } = harness({ ledgerError: new Error('timeout') });

    const { error } = await settle(execute());

    assert.equal(error.message, 'the ledger did not become ready again within 600s: timeout');
    assert.equal(recorded.outage.killedAt, at(0).toISOString());
    assert.equal(recorded.outage.readyAt, undefined);
  });

  describe('the removal of the stack', () => {
    it('is reported when it fails after a success', async () => {
      const { execute } = harness({ stopError: new Error('down failed') });

      const { error } = await settle(execute());

      assert.equal(error.message, 'down failed');
    });

    it('is the reason of the recorded result when it fails after a success', async () => {
      const { execute, recorded } = harness({ stopError: new Error('down failed') });

      await settle(execute());

      assert.deepEqual(recorded.result, { passed: false, reason: 'down failed' });
    });

    it('is done before the result is recorded', async () => {
      const { execute, events } = harness();

      await execute();

      assert.deepEqual(events.slice(-2), ['stop', 'record result']);
    });

    it('is a warning when it fails after a failure, which stays the error', async () => {
      const { execute, events } = harness({ startError: new Error('x'), stopError: new Error('down failed') });

      const { error } = await settle(execute());

      assert.equal(error.message, 'the stack did not start: x');
      assert.deepEqual(events.slice(-2), ['warn the stack could not be removed: down failed', 'record result']);
    });
  });
});

describe('reportChaosRun', () => {
  const report = async (execute) => {
    const written = { stdout: '', stderr: '' };
    const exitCode = await reportChaosRun({
      execute,
      runDirectory: '/runs/one',
      writeStdout: (text) => (written.stdout += text),
      writeStderr: (text) => (written.stderr += text),
    });
    return { exitCode, ...written };
  };

  it('exits 0 and names the evidence on standard output when the run passes', async () => {
    assert.deepEqual(await report(async () => 0), {
      exitCode: 0,
      stdout: 'the run passed; its evidence is in /runs/one\n',
      stderr: '',
    });
  });

  it('exits 1 and names the cause and the evidence on standard error when the run fails', async () => {
    assert.deepEqual(
      await report(async () => {
        throw new Error('the outage affected no transfer');
      }),
      {
        exitCode: 1,
        stdout: '',
        stderr: 'the run failed: the outage affected no transfer\nits evidence is in /runs/one\n',
      },
    );
  });
});

describe('the chaos command as a process', () => {
  it('exits 1 naming the cause and the evidence directory when the run fails before starting anything', () => {
    const runDirectory = join(mkdtempSync(join(tmpdir(), 'chaos-run-')), 'run');
    const result = spawnSync(
      process.execPath,
      [new URL('./chaos-run.mjs', import.meta.url).pathname, '--profile', 'nope', '--run-dir', runDirectory],
      { encoding: 'utf8' },
    );

    assert.deepEqual(
      { status: result.status, stdout: result.stdout, stderr: result.stderr },
      {
        status: 1,
        stdout: '',
        stderr: `the run failed: unknown profile nope: use functional or reference\nits evidence is in ${runDirectory}\n`,
      },
    );
  });

  it('exits 1 naming the refused option, and starts nothing', () => {
    const result = spawnSync(process.execPath, [new URL('./chaos-run.mjs', import.meta.url).pathname, '--outage-seconds', '0'], {
      encoding: 'utf8',
    });

    assert.deepEqual(
      { status: result.status, stdout: result.stdout, stderr: result.stderr },
      { status: 1, stdout: '', stderr: '--outage-seconds must be a positive whole number, got "0"\n' },
    );
  });
});
