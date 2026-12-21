import { readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { parseArgs } from 'node:util';
import { fileURLToPath } from 'node:url';
import { formatAccountingReport, runAccountingChecks } from './run.mjs';
import { runCommand } from '../run/compose.mjs';
import { getProjectName } from '../run/files.mjs';

const COMPOSE_PROJECT_LABEL = 'com.docker.compose.project';
const COMPOSE_SERVICE_LABEL = 'com.docker.compose.service';

// Finds the container by the labels Compose puts on it, so the run's Compose files and
// environment are not needed once its stack is up.
export const createRunningProject = ({ project, run }) => ({
  exec: (service, command) => {
    const listing = run(
      'docker',
      ['ps', '--quiet', '--filter', `label=${COMPOSE_PROJECT_LABEL}=${project}`, '--filter', `label=${COMPOSE_SERVICE_LABEL}=${service}`],
      {},
    );
    if (listing.status !== 0) {
      throw new Error(`docker ps failed with status ${listing.status}: ${listing.stderr}`);
    }
    const containers = listing.stdout.split('\n').filter((line) => line !== '');
    if (containers.length !== 1) {
      throw new Error(`expected one running container of ${service} in project ${project}, found ${containers.length}`);
    }
    const result = run('docker', ['exec', containers[0], ...command], {});
    if (result.status !== 0) {
      throw new Error(`docker exec in ${service} failed with status ${result.status}: ${result.stderr}`);
    }
    return result.stdout;
  },
});

const USAGE = 'usage: node infra/scripts/accounting/check-run.mjs --run-dir <directory of the run> [--project <Compose project>]';

const SNAPSHOT_FIELDS = [
  ['takenAt', (value) => typeof value === 'string'],
  ['balances', (value) => typeof value === 'object' && value !== null],
  ['balanceTotals', (value) => typeof value === 'object' && value !== null],
];

const readSnapshot = (runDirectory) => {
  const file = join(runDirectory, 'snapshot.json');
  let text;
  try {
    text = readFileSync(file, 'utf8');
  } catch (error) {
    throw new Error(`cannot read ${file}: ${error.code}`);
  }
  let snapshot;
  try {
    snapshot = JSON.parse(text);
  } catch {
    throw new Error(`${file} is not valid JSON`);
  }
  for (const [field, isValid] of SNAPSHOT_FIELDS) {
    if (!isValid(snapshot?.[field])) {
      throw new Error(`${file} lacks ${field}`);
    }
  }
  return snapshot;
};

export const checkRun = ({ runDirectory, compose, write }) => {
  const results = runAccountingChecks({ compose, snapshot: readSnapshot(runDirectory) });
  write(`${formatAccountingReport(results)}\n`);
  return results.every(({ violations }) => violations.length === 0) ? 0 : 1;
};

// Returns the exit status; every failure goes to the error output, none escapes as an exception.
export const runCli = ({ argv, run, stdout, stderr }) => {
  try {
    const { values } = parseArgs({
      args: argv,
      options: { 'run-dir': { type: 'string' }, project: { type: 'string' } },
    });
    if (values['run-dir'] === undefined) {
      throw new Error(USAGE);
    }
    const runDirectory = resolve(values['run-dir']);
    const project = values.project ?? getProjectName(runDirectory);
    return checkRun({ runDirectory, compose: createRunningProject({ project, run }), write: stdout });
  } catch (error) {
    stderr(`${error.message}\n`);
    return 1;
  }
};

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  process.exitCode = runCli({
    argv: process.argv.slice(2),
    run: runCommand,
    stdout: (text) => process.stdout.write(text),
    stderr: (text) => process.stderr.write(text),
  });
}
