import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createComposeProject } from './compose.mjs';

const FILES = {
  manifest: '/run/manifest.json',
  realmDirectory: '/run/realm',
  keycloakEnvironment: '/run/keycloak.env',
  composeEnvironment: '/run/compose.env',
};

const project = (answer = { status: 0, stdout: '' }) => {
  const calls = [];
  const compose = createComposeProject({
    project: 'sagapay-load-x',
    infraDirectory: '/repo/infra',
    files: FILES,
    ports: { gateway: 18080, keycloak: 18180 },
    run: (command, args, environment) => {
      calls.push({ command, args, environment });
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
  LOAD_GATEWAY_PORT: '18080',
  LOAD_KEYCLOAK_PORT: '18180',
};

describe('createComposeProject', () => {
  it('builds and starts the project and waits for its health checks', () => {
    const { compose, calls } = project();

    compose.up();

    assert.deepEqual(calls, [{ command: 'docker', args: [...BASE, 'up', '--build', '--detach', '--wait'], environment: ENVIRONMENT }]);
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
