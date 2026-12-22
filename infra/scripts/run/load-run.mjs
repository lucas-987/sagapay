import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { parseArgs } from 'node:util';
import { fileURLToPath } from 'node:url';
import { createComposeProject, runCommand } from './compose.mjs';
import { takeSnapshot } from '../accounting/snapshot.mjs';
import { WORKLOAD_BUNDLE, bundleWorkload } from './bundle.mjs';
import { prepareRunFiles } from './files.mjs';

const INFRA_DIRECTORY = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const REPOSITORY_ROOT = dirname(INFRA_DIRECTORY);
export const K6_IMAGE = process.env.K6_IMAGE ?? 'grafana/k6:2.4.0';
const K6_RUN_DIRECTORY = '/run-data';
const PASSWORD_BYTES = 18;
const FRAUD_SERVICE = 'fraud-detection-service';

export const buildK6Command = ({ runDirectory, image, user }) => ({
  command: 'docker',
  args: [
    'run', '--rm',
    '--network', 'host',
    '--user', user,
    '-v', `${runDirectory}:${K6_RUN_DIRECTORY}`,
    '-e', `RUN_DIRECTORY=${K6_RUN_DIRECTORY}`,
    image,
    'run', `${K6_RUN_DIRECTORY}/${WORKLOAD_BUNDLE}`,
  ],
});

// A status of null means k6 never ran to its end (the command could not start, or a signal killed
// it): a run that sent no load must not look like a success.
export const runWorkload = ({ command, args }, run) => {
  const result = run(command, args, {});
  if (result.status === null) {
    throw new Error(`k6 did not finish: ${command} ${args.join(' ')}; stderr: ${result.stderr}`);
  }
  return result.status;
};

// The snapshot of the opening state is written before the workload can send its first transfer.
// When the stack cannot be removed after a failure, that failure stays the one reported.
export const runLoad = async ({ steps, keep, warn = (message) => process.stderr.write(`${message}\n`) }) => {
  const run = await steps.prepare();
  let hasFailed = false;
  try {
    await steps.start(run);
    await steps.report(run);
    await steps.snapshot(run);
    return await steps.workload(run);
  } catch (error) {
    hasFailed = true;
    throw error;
  } finally {
    if (!keep) {
      try {
        await steps.stop(run);
      } catch (stopError) {
        if (!hasFailed) {
          throw stopError;
        }
        warn(`the stack could not be removed: ${stopError.message}`);
      }
    }
  }
};

const findFreePort = () =>
  new Promise((resolvePort, reject) => {
    const server = createServer();
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      server.close(() => resolvePort(port));
    });
  });

const createPassword = () => randomBytes(PASSWORD_BYTES).toString('base64url');

const getActiveFraudSettings = (config) =>
  Object.fromEntries(
    Object.entries(config.services[FRAUD_SERVICE].environment).filter(([name]) => name.startsWith('FRAUD_RULES_')),
  );

export const getDefaultRunDirectory = () => join(tmpdir(), 'sagapay-load', new Date().toISOString().replace(/[^0-9TZ]/g, ''));

// The files of a run and the Compose project that will start its stack; nothing is started yet. With
// observability, Prometheus and Grafana are published on free loopback ports like the gateway.
export const prepareLoadStack = async ({ profileName, seed, runDirectory, observability = false, findPort = findFreePort, run: runDocker = runCommand }) => {
  const ports = { gateway: await findPort(), keycloak: await findPort() };
  const observabilityPorts = observability ? { prometheusPort: await findPort(), grafanaPort: await findPort() } : undefined;
  const run = prepareRunFiles({
    profileName,
    seed,
    runDirectory: resolve(runDirectory),
    repositoryRoot: REPOSITORY_ROOT,
    baseRealm: JSON.parse(readFileSync(join(INFRA_DIRECTORY, 'seed/sagapay-realm.base.json'), 'utf8')),
    ports,
    createPassword,
    observability,
  });
  bundleWorkload(resolve(runDirectory));
  const compose = createComposeProject({
    project: run.project,
    infraDirectory: INFRA_DIRECTORY,
    files: run.files,
    ports,
    observability: observabilityPorts,
    run: runDocker,
  });
  const grafanaUrl = observability ? `http://127.0.0.1:${observabilityPorts.grafanaPort}` : undefined;
  return { run: { ...run, runDirectory: resolve(runDirectory) }, compose, grafanaUrl };
};

export const reportActiveSettings = ({ settings, compose }) => {
  const fraud = getActiveFraudSettings(compose.readConfig());
  process.stdout.write(`${JSON.stringify({ settings, fraudRules: fraud }, null, 2)}\n`);
};

export const getWorkloadCommand = (runDirectory) =>
  buildK6Command({
    runDirectory,
    image: K6_IMAGE,
    user: `${process.getuid()}:${process.getgid()}`,
  });

const main = async () => {
  const { values } = parseArgs({
    options: {
      profile: { type: 'string', default: 'functional' },
      seed: { type: 'string', default: '1' },
      'run-dir': { type: 'string' },
      keep: { type: 'boolean', default: false },
    },
  });
  let compose;

  const steps = {
    prepare: async () => {
      const prepared = await prepareLoadStack({
        profileName: values.profile,
        seed: Number.parseInt(values.seed, 10),
        runDirectory: values['run-dir'] ?? getDefaultRunDirectory(),
      });
      compose = prepared.compose;
      return prepared.run;
    },
    start: () => compose.up(),
    report: ({ settings }) => reportActiveSettings({ settings, compose }),
    snapshot: ({ files }) => {
      takeSnapshot({ compose, file: files.snapshot, now: () => new Date() });
    },
    workload: ({ runDirectory }) => runWorkload(getWorkloadCommand(runDirectory), runCommand),
    stop: () => compose.down(),
  };
  process.exitCode = await runLoad({ steps, keep: values.keep });
};

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main().catch((error) => {
    process.stderr.write(`${error.message}\n`);
    process.exitCode = 1;
  });
}
