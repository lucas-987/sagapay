import { spawn, spawnSync } from 'node:child_process';
import { join } from 'node:path';

const MILLISECONDS_PER_SECOND = 1000;
// A call that Compose bounds itself (a start with --wait-timeout) gets this long more to report its
// own failure before the process is killed; every other call is bounded by this many seconds.
const START_GRACE_SECONDS = 30;
const COMMAND_TIMEOUT_SECONDS = 180;
const MAX_OUTPUT_BYTES = 256 * 1024 * 1024;

// A command with a bound is killed when it does not end in time (timedOut); without one it runs to its end.
export const runCommand = (command, args, environment, timeoutMs) => {
  const result = spawnSync(command, args, {
    env: { ...process.env, ...environment },
    encoding: 'utf8',
    maxBuffer: MAX_OUTPUT_BYTES,
    stdio: ['ignore', 'pipe', 'inherit'],
    timeout: timeoutMs,
    killSignal: 'SIGKILL',
  });
  return {
    status: result.status,
    stdout: result.stdout ?? '',
    stderr: result.error?.message ?? '',
    timedOut: result.error?.code === 'ETIMEDOUT',
  };
};

// Resolves, never rejects: a command that cannot start has a null status and the reason as stderr,
// as with runCommand. A command that exceeds its bound, or whose signal is aborted, is killed: its
// status is null, and timedOut says whether the bound was the cause.
export const startCommand = (command, args, environment, { timeoutMs, signal } = {}) =>
  new Promise((resolveResult) => {
    const child = spawn(command, args, { env: { ...process.env, ...environment }, stdio: ['ignore', 'pipe', 'inherit'] });
    const chunks = [];
    let timedOut = false;
    const timer = timeoutMs === undefined ? undefined : setTimeout(() => {
      timedOut = true;
      child.kill('SIGTERM');
    }, timeoutMs);
    const stop = () => child.kill('SIGTERM');
    signal?.addEventListener('abort', stop, { once: true });
    child.stdout.on('data', (chunk) => chunks.push(chunk));
    child.once('error', (error) => {
      clearTimeout(timer);
      resolveResult({ status: null, stdout: '', stderr: error.message, timedOut: false });
    });
    child.once('close', (status) => {
      clearTimeout(timer);
      signal?.removeEventListener('abort', stop);
      resolveResult({ status, stdout: Buffer.concat(chunks).toString('utf8'), stderr: '', timedOut });
    });
  });

const isServiceReady = ({ State: state, Health: health, ExitCode: exitCode }) =>
  state === 'running' ? health === undefined || health === '' || health === 'healthy' : state === 'exited' && exitCode === 0;

const parseContainers = (text) => {
  const trimmed = text.trim();
  if (trimmed === '') {
    return [];
  }
  return trimmed.startsWith('[') ? JSON.parse(trimmed) : trimmed.split('\n').map((line) => JSON.parse(line));
};

const OBSERVABILITY_PROFILE = 'observability';

// With the observability profile, every call selects it: a call without it would leave out the
// services of the profile, and `down` would not remove them.
export const createComposeProject = ({ project, infraDirectory, files, ports, observability, run }) => {
  const base = [
    'compose',
    '-p', project,
    '--env-file', files.composeEnvironment,
    '-f', join(infraDirectory, 'docker-compose.yml'),
    '-f', join(infraDirectory, 'docker-compose.load.yml'),
    ...(observability === undefined ? [] : ['--profile', OBSERVABILITY_PROFILE]),
  ];
  const environment = {
    SAGAPAY_SEED_MANIFEST: files.manifest,
    KEYCLOAK_REALM_DIR: files.realmDirectory,
    KEYCLOAK_ENV_FILE: files.keycloakEnvironment,
    SAGAPAY_CERTS_DIR: files.certificatesDirectory,
    LOAD_GATEWAY_PORT: String(ports.gateway),
    LOAD_KEYCLOAK_PORT: String(ports.keycloak),
    ...(observability === undefined
      ? {}
      : { PROMETHEUS_HOST_PORT: String(observability.prometheusPort), GRAFANA_HOST_PORT: String(observability.grafanaPort) }),
  };

  const composeWithin = (timeoutSeconds, ...args) => {
    const result = run('docker', [...base, ...args], environment, timeoutSeconds === undefined ? undefined : timeoutSeconds * MILLISECONDS_PER_SECOND);
    if (result.timedOut) {
      throw new Error(`docker compose ${args[0]} did not finish within ${timeoutSeconds}s`);
    }
    if (result.status !== 0) {
      throw new Error(`docker compose ${args[0]} failed with status ${result.status}: ${result.stderr}`);
    }
    return result.stdout;
  };
  const compose = (...args) => composeWithin(COMMAND_TIMEOUT_SECONDS, ...args);

  return {
    up: ({ timeoutSeconds } = {}) =>
      composeWithin(
        timeoutSeconds === undefined ? undefined : timeoutSeconds + START_GRACE_SECONDS,
        'up', '--build', '--detach', '--wait', ...(timeoutSeconds === undefined ? [] : ['--wait-timeout', String(timeoutSeconds)]),
      ),
    kill: (service) => compose('kill', service),
    startService: (service, { timeoutSeconds }) =>
      composeWithin(timeoutSeconds + START_GRACE_SECONDS, 'up', '--detach', '--wait', '--wait-timeout', String(timeoutSeconds), '--no-deps', service),
    listUnreadyServices: () =>
      parseContainers(compose('ps', '--all', '--format', 'json'))
        .filter((container) => !isServiceReady(container))
        .map(({ Service: service }) => service),
    down: () => compose('down', '--volumes', '--remove-orphans'),
    exec: (service, command) => compose('exec', '-T', service, ...command),
    readConfig: () => JSON.parse(compose('config', '--format', 'json')),
  };
};
