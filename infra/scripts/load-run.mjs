import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { parseArgs } from 'node:util';
import { fileURLToPath } from 'node:url';
import { createComposeProject, runCommand } from './compose.mjs';
import { takeSnapshot } from './snapshot.mjs';
import { prepareRunFiles } from './run-files.mjs';

const INFRA_DIRECTORY = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const REPOSITORY_ROOT = dirname(INFRA_DIRECTORY);
const K6_IMAGE = process.env.K6_IMAGE ?? 'grafana/k6:2.4.0';
const K6_RUN_DIRECTORY = '/run-data';
const PASSWORD_BYTES = 18;
const FRAUD_SERVICE = 'fraud-detection-service';

export const buildK6Command = ({ runDirectory, infraDirectory, image, user }) => ({
  command: 'docker',
  args: [
    'run', '--rm',
    '--network', 'host',
    '--user', user,
    '-v', `${runDirectory}:${K6_RUN_DIRECTORY}`,
    '-v', `${infraDirectory}:/infra:ro`,
    '-e', `RUN_DIRECTORY=${K6_RUN_DIRECTORY}`,
    image,
    'run', '/infra/load/workload.mjs',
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

const main = async () => {
  const { values } = parseArgs({
    options: {
      profile: { type: 'string', default: 'functional' },
      seed: { type: 'string', default: '1' },
      'run-dir': { type: 'string' },
      keep: { type: 'boolean', default: false },
    },
  });
  const runDirectory =
    values['run-dir'] ?? join(tmpdir(), 'sagapay-load', new Date().toISOString().replace(/[^0-9TZ]/g, ''));
  let compose;

  const steps = {
    prepare: async () => {
      const ports = { gateway: await findFreePort(), keycloak: await findFreePort() };
      const run = prepareRunFiles({
        profileName: values.profile,
        seed: Number.parseInt(values.seed, 10),
        runDirectory: resolve(runDirectory),
        repositoryRoot: REPOSITORY_ROOT,
        baseRealm: JSON.parse(readFileSync(join(INFRA_DIRECTORY, 'realm/sagapay-realm.base.json'), 'utf8')),
        ports,
        createPassword,
      });
      compose = createComposeProject({
        project: run.project,
        infraDirectory: INFRA_DIRECTORY,
        files: run.files,
        ports,
        run: runCommand,
      });
      return { ...run, runDirectory: resolve(runDirectory) };
    },
    start: () => compose.up(),
    report: ({ settings }) => {
      const fraud = getActiveFraudSettings(compose.readConfig());
      process.stdout.write(`${JSON.stringify({ settings, fraudRules: fraud }, null, 2)}\n`);
    },
    snapshot: ({ files }) => {
      takeSnapshot({ compose, file: files.snapshot, now: () => new Date() });
    },
    workload: ({ runDirectory: directory }) => {
      const k6Command = buildK6Command({
        runDirectory: directory,
        infraDirectory: INFRA_DIRECTORY,
        image: K6_IMAGE,
        user: `${process.getuid()}:${process.getgid()}`,
      });
      return runWorkload(k6Command, runCommand);
    },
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
