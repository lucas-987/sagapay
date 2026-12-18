import { spawnSync } from 'node:child_process';
import { join } from 'node:path';

export const runCommand = (command, args, environment) => {
  const result = spawnSync(command, args, {
    env: { ...process.env, ...environment },
    encoding: 'utf8',
    maxBuffer: 256 * 1024 * 1024,
    stdio: ['ignore', 'pipe', 'inherit'],
  });
  return { status: result.status, stdout: result.stdout ?? '', stderr: result.error?.message ?? '' };
};

export const createComposeProject = ({ project, infraDirectory, files, ports, run }) => {
  const base = [
    'compose',
    '-p', project,
    '--env-file', files.composeEnvironment,
    '-f', join(infraDirectory, 'docker-compose.yml'),
    '-f', join(infraDirectory, 'docker-compose.load.yml'),
  ];
  const environment = {
    SAGAPAY_SEED_MANIFEST: files.manifest,
    KEYCLOAK_REALM_DIR: files.realmDirectory,
    KEYCLOAK_ENV_FILE: files.keycloakEnvironment,
    LOAD_GATEWAY_PORT: String(ports.gateway),
    LOAD_KEYCLOAK_PORT: String(ports.keycloak),
  };

  const compose = (...args) => {
    const result = run('docker', [...base, ...args], environment);
    if (result.status !== 0) {
      throw new Error(`docker compose ${args[0]} failed with status ${result.status}: ${result.stderr}`);
    }
    return result.stdout;
  };

  return {
    up: () => compose('up', '--build', '--detach', '--wait'),
    down: () => compose('down', '--volumes', '--remove-orphans'),
    exec: (service, command) => compose('exec', '-T', service, ...command),
    readConfig: () => JSON.parse(compose('config', '--format', 'json')),
  };
};
