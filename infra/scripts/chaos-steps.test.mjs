import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, it } from 'node:test';
import { createChaosSteps } from './chaos-steps.mjs';

const harness = ({ workloadResult = { status: 0, stdout: '', stderr: '' }, execOutput = '7' } = {}) => {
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
      return execOutput;
    },
    down: () => calls.push(['down']),
  };
  const run = { runDirectory, files: { snapshot: join(runDirectory, 'snapshot.json') }, settings: { profile: 'functional' } };
  const steps = createChaosSteps({
    prepareStack: async () => ({ run, compose }),
    getWorkloadCommand: (directory) => ({ command: 'docker', args: ['run', directory] }),
    startCommand: async (command, args) => {
      calls.push(['startCommand', command, args]);
      return workloadResult;
    },
    now: () => times.shift(),
    describeMachine: () => ({ cpuCount: 2 }),
    reportSettings: (arguments_) => calls.push(['reportSettings', arguments_.settings, arguments_.compose === compose]),
  });
  return { steps, run, runDirectory, calls };
};

describe('createChaosSteps', () => {
  it('prepares the stack once and hands its run over', async () => {
    const { steps, run } = harness();

    assert.equal(await steps.prepare(), run);
  });

  it('writes the evidence as a JSON file of the run directory', async () => {
    const { steps, run, runDirectory } = harness();

    steps.record(run, 'outage', { killedAt: 'x' });

    assert.equal(readFileSync(join(runDirectory, 'outage.json'), 'utf8'), '{\n  "killedAt": "x"\n}\n');
  });

  it('starts the stack with the startup bound', async () => {
    const { steps, run, calls } = harness();
    await steps.prepare();

    await steps.start(run, { timeoutSeconds: 90 });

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

  it('lists the services that are not ready', async () => {
    const { steps } = harness();
    await steps.prepare();

    assert.deepEqual(await steps.findUnreadyServices(), ['keycloak']);
  });

  it('reports the settings of the run read from the Compose project', async () => {
    const { steps, run, calls } = harness();
    await steps.prepare();

    await steps.report(run);

    assert.deepEqual(calls, [['reportSettings', { profile: 'functional' }, true]]);
  });

  it('writes the opening snapshot in the run directory and returns it', async () => {
    const { steps, run } = harness({ execOutput: '{"balances":{}}' });
    await steps.prepare();

    const snapshot = await steps.snapshot(run);

    assert.deepEqual(snapshot, { takenAt: '2026-01-01T10:00:00.000Z', balances: {} });
    assert.deepEqual(JSON.parse(readFileSync(run.files.snapshot, 'utf8')), snapshot);
  });

  it('removes the stack', async () => {
    const { steps, run, calls } = harness();
    await steps.prepare();

    await steps.stop(run);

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

      const result = await steps.startWorkload(run);

      assert.deepEqual(result, {
        status: 0,
        startedAt: new Date('2026-01-01T10:00:00.000Z'),
        endedAt: new Date('2026-01-01T10:00:07.000Z'),
      });
      assert.deepEqual(calls, [['startCommand', 'docker', ['run', runDirectory]]]);
    });

    it('gives the exit status of a failed k6 as it is', async () => {
      const { steps, run } = harness({ workloadResult: { status: 99, stdout: '', stderr: '' } });

      assert.equal((await steps.startWorkload(run)).status, 99);
    });

    it('rejects when k6 never ran to its end', async () => {
      const { steps, run } = harness({ workloadResult: { status: null, stdout: '', stderr: 'spawn docker ENOENT' } });

      await assert.rejects(steps.startWorkload(run), { message: 'k6 did not finish: docker run ' + run.runDirectory + '; stderr: spawn docker ENOENT' });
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
