import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createComposeProject, runCommand, startCommand } from './compose.mjs';

const FILES = {
  manifest: '/run/manifest.json',
  realmDirectory: '/run/realm',
  keycloakEnvironment: '/run/keycloak.env',
  certificatesDirectory: '/run/certs',
  composeEnvironment: '/run/compose.env',
};

const project = (answer = { status: 0, stdout: '' }, observability = undefined) => {
  const calls = [];
  const compose = createComposeProject({
    project: 'sagapay-load-x',
    infraDirectory: '/repo/infra',
    files: FILES,
    ports: { gateway: 18080, keycloak: 18180 },
    observability,
    run: (command, args, environment, timeoutMs) => {
      calls.push({ command, args, environment, timeoutMs });
      return answer;
    },
  });
  return { compose, calls };
};

const BASE = [
  'compose',
  '-p', 'sagapay-load-x',
  '--env-file', '/run/compose.env',
  '-f', '/repo/infra/docker-compose.yml',
  '-f', '/repo/infra/docker-compose.load.yml',
];

const ENVIRONMENT = {
  SAGAPAY_SEED_MANIFEST: '/run/manifest.json',
  KEYCLOAK_REALM_DIR: '/run/realm',
  KEYCLOAK_ENV_FILE: '/run/keycloak.env',
  SAGAPAY_CERTS_DIR: '/run/certs',
  LOAD_GATEWAY_PORT: '18080',
  LOAD_KEYCLOAK_PORT: '18180',
};

describe('createComposeProject', () => {
  it('builds and starts the project and waits for its health checks', () => {
    const { compose, calls } = project();

    compose.up();

    assert.deepEqual(calls, [
      { command: 'docker', args: [...BASE, 'up', '--build', '--detach', '--wait'], environment: ENVIRONMENT, timeoutMs: undefined },
    ]);
  });

  it('removes the project with its volumes and orphans', () => {
    const { compose, calls } = project();

    compose.down();

    assert.deepEqual(calls[0].args, [...BASE, 'down', '--volumes', '--remove-orphans']);
  });

  it('runs a command in a service without a terminal and returns what it printed', () => {
    const { compose, calls } = project({ status: 0, stdout: 'out' });

    assert.equal(compose.exec('postgres', ['psql', '-c', 'select 1']), 'out');
    assert.deepEqual(calls[0].args, [...BASE, 'exec', '-T', 'postgres', 'psql', '-c', 'select 1']);
  });

  it('reads the resolved configuration as JSON', () => {
    const { compose, calls } = project({ status: 0, stdout: '{"services":{}}' });

    assert.deepEqual(compose.readConfig(), { services: {} });
    assert.deepEqual(calls[0].args, [...BASE, 'config', '--format', 'json']);
  });

  it('stops with the command and its status when docker fails', () => {
    const { compose } = project({ status: 3, stdout: '', stderr: 'no daemon' });

    assert.throws(() => compose.up(), { message: 'docker compose up failed with status 3: no daemon' });
  });
});

describe('createComposeProject with the observability profile', () => {
  const OBSERVABILITY = { prometheusPort: 19090, grafanaPort: 13000 };

  it('selects the profile in every call, so that what it starts is also killed and removed', () => {
    const { compose, calls } = project({ status: 0, stdout: '' }, OBSERVABILITY);

    compose.up();
    compose.kill('ledger-accounts-service');
    compose.down();

    assert.deepEqual(
      calls.map(({ args }) => args),
      [
        [...BASE, '--profile', 'observability', 'up', '--build', '--detach', '--wait'],
        [...BASE, '--profile', 'observability', 'kill', 'ledger-accounts-service'],
        [...BASE, '--profile', 'observability', 'down', '--volumes', '--remove-orphans'],
      ],
    );
  });

  it('publishes Prometheus and Grafana on the host ports it is given', () => {
    const { compose, calls } = project({ status: 0, stdout: '' }, OBSERVABILITY);

    compose.up();

    assert.deepEqual(calls[0].environment, { ...ENVIRONMENT, PROMETHEUS_HOST_PORT: '19090', GRAFANA_HOST_PORT: '13000' });
  });
});

describe('createComposeProject, bounded start and the outage of one service', () => {
  it('bounds the wait for the health checks when given a number of seconds', () => {
    const { compose, calls } = project();

    compose.up({ timeoutSeconds: 90 });

    assert.deepEqual(calls[0].args, [...BASE, 'up', '--build', '--detach', '--wait', '--wait-timeout', '90']);
  });

  it('kills one service', () => {
    const { compose, calls } = project();

    compose.kill('ledger-accounts-service');

    assert.deepEqual(calls[0].args, [...BASE, 'kill', 'ledger-accounts-service']);
  });

  it('starts one service again without its dependencies and waits for it to be healthy', () => {
    const { compose, calls } = project();

    compose.startService('ledger-accounts-service', { timeoutSeconds: 45 });

    assert.deepEqual(calls[0].args, [
      ...BASE, 'up', '--detach', '--wait', '--wait-timeout', '45', '--no-deps', 'ledger-accounts-service',
    ]);
  });

  it('lists the services that are not ready, from a JSON array', () => {
    const containers = [
      { Service: 'postgres', State: 'running', Health: 'healthy' },
      { Service: 'keycloak', State: 'running', Health: 'starting' },
      { Service: 'redis', State: 'running', Health: '' },
      { Service: 'seed', State: 'exited', ExitCode: 0, Health: '' },
      { Service: 'kafka', State: 'exited', ExitCode: 1, Health: '' },
      { Service: 'api-gateway', State: 'running', Health: 'unhealthy' },
    ];
    const { compose, calls } = project({ status: 0, stdout: JSON.stringify(containers) });

    assert.deepEqual(compose.listUnreadyServices(), ['keycloak', 'kafka', 'api-gateway']);
    assert.deepEqual(calls[0].args, [...BASE, 'ps', '--all', '--format', 'json']);
  });

  it('lists the services that are not ready, from one JSON object per line', () => {
    const lines = [
      { Service: 'postgres', State: 'running', Health: 'healthy' },
      { Service: 'keycloak', State: 'created', Health: '' },
    ];
    const { compose } = project({ status: 0, stdout: `${lines.map((line) => JSON.stringify(line)).join('\n')}\n` });

    assert.deepEqual(compose.listUnreadyServices(), ['keycloak']);
  });

  it('lists no service when the project has no container', () => {
    const { compose } = project({ status: 0, stdout: '' });

    assert.deepEqual(compose.listUnreadyServices(), []);
  });
});

describe('startCommand', () => {
  it('runs the command without waiting for it and resolves with its status and output', async () => {
    const running = startCommand(process.execPath, ['-e', 'process.stdout.write("out"); process.exit(3)'], {});

    assert.deepEqual(await running, { status: 3, stdout: 'out', stderr: '', timedOut: false });
  });

  it('passes the environment to the command', async () => {
    const running = startCommand(process.execPath, ['-e', 'process.stdout.write(process.env.CHAOS_TEST)'], { CHAOS_TEST: 'yes' });

    assert.equal((await running).stdout, 'yes');
  });

  it('resolves with a null status and the reason when the command cannot start', async () => {
    const result = await startCommand('/nonexistent/command', [], {});

    assert.equal(result.status, null);
    assert.match(result.stderr, /ENOENT/);
  });
});

describe('the bound of every Compose call', () => {
  it('bounds the whole start, build included, by the startup bound plus the grace left to Compose to report its own', () => {
    const { compose, calls } = project();

    compose.up({ timeoutSeconds: 90 });

    assert.equal(calls[0].timeoutMs, 120000);
  });

  it('bounds the start of one service the same way', () => {
    const { compose, calls } = project();

    compose.startService('ledger-accounts-service', { timeoutSeconds: 45 });

    assert.equal(calls[0].timeoutMs, 75000);
  });

  it('bounds the kill, the listing, the removal, a command in a service and the configuration by 180 seconds', () => {
    const { compose, calls } = project({ status: 0, stdout: '{}' });

    compose.kill('ledger-accounts-service');
    compose.listUnreadyServices();
    compose.down();
    compose.exec('postgres', ['true']);
    compose.readConfig();

    assert.deepEqual(calls.map(({ timeoutMs }) => timeoutMs), [180000, 180000, 180000, 180000, 180000]);
  });

  it('names the command and its bound when the command did not finish in time', () => {
    const { compose } = project({ status: null, stdout: '', stderr: 'spawnSync docker ETIMEDOUT', timedOut: true });

    assert.throws(() => compose.exec('postgres', ['true']), { message: 'docker compose exec did not finish within 180s' });
  });

  it('names the bound of a start that did not finish in time', () => {
    const { compose } = project({ status: null, stdout: '', stderr: 'spawnSync docker ETIMEDOUT', timedOut: true });

    assert.throws(() => compose.up({ timeoutSeconds: 90 }), { message: 'docker compose up did not finish within 120s' });
  });
});

describe('runCommand', () => {
  it('runs the command to its end when no bound is given, and returns its status and output', () => {
    const result = runCommand(process.execPath, ['-e', 'process.stdout.write("out"); process.exit(3)'], {});

    assert.deepEqual(result, { status: 3, stdout: 'out', stderr: '', timedOut: false });
  });

  it('kills a command that does not finish within its bound and says so', () => {
    const result = runCommand(process.execPath, ['-e', 'setTimeout(() => {}, 60000)'], {}, 200);

    assert.equal(result.status, null);
    assert.equal(result.timedOut, true);
  });
});

describe('startCommand, bounded and stopped', () => {
  it('kills a command that does not end within its bound and says so', async () => {
    const result = await startCommand(process.execPath, ['-e', 'setTimeout(() => {}, 60000)'], {}, { timeoutMs: 200 });

    assert.deepEqual(result, { status: null, stdout: '', stderr: '', timedOut: true });
  });

  it('kills a command when asked to stop it', async () => {
    const controller = new AbortController();
    const running = startCommand(process.execPath, ['-e', 'setTimeout(() => {}, 60000)'], {}, { signal: controller.signal });

    controller.abort();

    assert.deepEqual(await running, { status: null, stdout: '', stderr: '', timedOut: false });
  });

  it('does not wait for a command that ended before the bound', async () => {
    const result = await startCommand(process.execPath, ['-e', 'process.exit(0)'], {}, { timeoutMs: 60000 });

    assert.deepEqual(result, { status: 0, stdout: '', stderr: '', timedOut: false });
  });
});
