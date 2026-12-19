import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, it } from 'node:test';
import { buildK6Command, prepareLoadStack, runLoad, runWorkload } from './load-run.mjs';

const harness = ({ failAt } = {}) => {
  const directory = mkdtempSync(join(tmpdir(), 'load-'));
  const snapshotFile = join(directory, 'snapshot.json');
  const events = [];
  const step = (name, action = () => undefined) => async () => {
    events.push(name);
    if (failAt === name) {
      throw new Error(`${name} failed`);
    }
    return action();
  };
  const steps = {
    prepare: step('prepare', () => ({ snapshotFile })),
    start: step('start'),
    report: step('report'),
    snapshot: step('snapshot', () => writeFileSync(snapshotFile, '{}')),
    workload: step('workload', () => {
      assert.ok(existsSync(snapshotFile), 'the snapshot must exist before the first transfer');
      return 0;
    }),
    stop: step('stop'),
  };
  return { steps, events };
};

describe('runLoad', () => {
  it('prepares, starts, reports the settings, snapshots, runs the workload and stops the stack, in that order', async () => {
    const { steps, events } = harness();

    assert.equal(await runLoad({ steps, keep: false }), 0);
    assert.deepEqual(events, ['prepare', 'start', 'report', 'snapshot', 'workload', 'stop']);
  });

  it('returns the exit status of the workload', async () => {
    const { steps } = harness();
    steps.workload = async () => 99;

    assert.equal(await runLoad({ steps, keep: false }), 99);
  });

  it('leaves the stack up when asked to keep it', async () => {
    const { steps, events } = harness();

    await runLoad({ steps, keep: true });

    assert.deepEqual(events, ['prepare', 'start', 'report', 'snapshot', 'workload']);
  });

  for (const failing of ['start', 'report', 'snapshot', 'workload']) {
    it(`stops the stack and passes the failure on when the ${failing} step fails`, async () => {
      const { steps, events } = harness({ failAt: failing });

      await assert.rejects(runLoad({ steps, keep: false }), { message: `${failing} failed` });
      assert.equal(events.at(-1), 'stop');
    });
  }

  it('keeps the failure of a step as the one reported when the stack cannot be removed either, and says so apart', async () => {
    const { steps } = harness({ failAt: 'workload' });
    steps.stop = async () => {
      throw new Error('down failed');
    };
    const warnings = [];

    await assert.rejects(runLoad({ steps, keep: false, warn: (message) => warnings.push(message) }), {
      message: 'workload failed',
    });
    assert.deepEqual(warnings, ['the stack could not be removed: down failed']);
  });

  it('reports a stack that cannot be removed after a clean run', async () => {
    const { steps } = harness();
    steps.stop = async () => {
      throw new Error('down failed');
    };

    await assert.rejects(runLoad({ steps, keep: false, warn: () => assert.fail('nothing else failed') }), {
      message: 'down failed',
    });
  });

  it('starts nothing when the preparation fails', async () => {
    const { steps, events } = harness({ failAt: 'prepare' });

    await assert.rejects(runLoad({ steps, keep: false }), { message: 'prepare failed' });
    assert.deepEqual(events, ['prepare']);
  });
});

describe('buildK6Command', () => {
  it('runs the workload in the k6 image on the host network, with the run directory writable and the scripts read-only', () => {
    assert.deepEqual(
      buildK6Command({ runDirectory: '/tmp/run', infraDirectory: '/repo/infra', image: 'grafana/k6:1.0.0', user: '1000:1000' }),
      {
        command: 'docker',
        args: [
          'run', '--rm',
          '--network', 'host',
          '--user', '1000:1000',
          '-v', '/tmp/run:/run-data',
          '-v', '/repo/infra:/infra:ro',
          '-e', 'RUN_DIRECTORY=/run-data',
          'grafana/k6:1.0.0',
          'run', '/infra/load/workload.mjs',
        ],
      },
    );
  });
});

describe('runWorkload', () => {
  const k6Command = { command: 'docker', args: ['run', '--rm', 'grafana/k6:1.0.0'] };

  it('returns the exit status of k6, so that a failed threshold stays visible', () => {
    const calls = [];
    const run = (command, args, environment) => {
      calls.push([command, args, environment]);
      return { status: 99, stdout: '', stderr: '' };
    };

    assert.equal(runWorkload(k6Command, run), 99);
    assert.deepEqual(calls, [['docker', ['run', '--rm', 'grafana/k6:1.0.0'], {}]]);
  });

  it('fails with the command and the error when k6 did not finish, rather than reporting a success', () => {
    const run = () => ({ status: null, stdout: '', stderr: 'spawnSync docker ENOENT' });

    assert.throws(() => runWorkload(k6Command, run), {
      message: 'k6 did not finish: docker run --rm grafana/k6:1.0.0; stderr: spawnSync docker ENOENT',
    });
  });
});

describe('prepareLoadStack', () => {
  const prepare = async (options) => {
    const ports = [4001, 4002, 4003, 4004];
    const calls = [];
    const run = (command, args, environment) => {
      calls.push({ args, environment });
      return { status: 0, stdout: '{}', stderr: '', timedOut: false };
    };
    const prepared = await prepareLoadStack({
      profileName: 'functional',
      seed: 1,
      runDirectory: mkdtempSync(join(tmpdir(), 'prepare-')),
      findPort: async () => ports.shift(),
      run,
      ...options,
    });
    prepared.compose.readConfig();
    return { prepared, call: calls[0] };
  };

  it('publishes Prometheus and Grafana on the ports found after the gateway and Keycloak, and gives the address of Grafana', async () => {
    const { prepared, call } = await prepare({ observability: true });

    assert.equal(prepared.grafanaUrl, 'http://127.0.0.1:4004');
    assert.equal(call.environment.LOAD_GATEWAY_PORT, '4001');
    assert.equal(call.environment.LOAD_KEYCLOAK_PORT, '4002');
    assert.equal(call.environment.PROMETHEUS_HOST_PORT, '4003');
    assert.equal(call.environment.GRAFANA_HOST_PORT, '4004');
    assert.equal(call.args.join(' ').includes('--profile observability'), true);
  });

  it('publishes no observability port and gives no address of Grafana without observability', async () => {
    const { prepared, call } = await prepare({ observability: false });

    assert.equal(prepared.grafanaUrl, undefined);
    assert.equal('PROMETHEUS_HOST_PORT' in call.environment, false);
    assert.equal('GRAFANA_HOST_PORT' in call.environment, false);
    assert.equal(call.args.includes('--profile'), false);
  });
});
