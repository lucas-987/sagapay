import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readdirSync, readFileSync } from 'node:fs';

// Support of the tests that run the real queries: one PostgreSQL 17 container whose two databases are
// built by the services' own migrations, with the placeholders Flyway fills in replaced by fixed words.
const REPOSITORY_ROOT = new URL('../../../', import.meta.url);
const DATABASE_USER = 'sagapay';
const IMAGE = 'postgres:17';
const READY_ATTEMPTS = 60;
const READY_DELAY_MS = 500;

// Without Docker the tests are skipped on a developer machine, but a CI run (CI is set) must fail
// instead of staying green without proving anything.
const isDockerRequired = process.env.CI !== undefined && process.env.CI !== '';
export const hasDocker = isDockerRequired || spawnSync('docker', ['info'], { stdio: 'ignore' }).status === 0;

const docker = (args, input) => {
  const result = spawnSync('docker', args, { encoding: 'utf8', input });
  assert.equal(result.status, 0, `docker ${args.join(' ')} failed: ${result.stderr}`);
  return result.stdout;
};

const migrations = (service) => {
  const directory = new URL(`${service}/src/main/resources/db/migration/`, REPOSITORY_ROOT);
  return readdirSync(directory)
    .sort((left, right) => Number(left.slice(1).split('__')[0]) - Number(right.slice(1).split('__')[0]))
    .map((file) => readFileSync(new URL(file, directory), 'utf8').replace(/\$\{(\w+?)(Username|Password)\}/g, '$1_$2'))
    // Flyway runs each migration in a transaction, which a table lock needs.
    .map((migration) => `BEGIN;\n${migration}\nCOMMIT;`);
};

export const startDatabases = () => {
  const container = docker(['run', '-d', '--rm', '-e', `POSTGRES_USER=${DATABASE_USER}`, '-e', 'POSTGRES_PASSWORD=unused', IMAGE]).trim();
  const sql = (database, text) =>
    docker(['exec', '-i', container, 'psql', '-U', DATABASE_USER, '-d', database, '-q', '-v', 'ON_ERROR_STOP=1', '-f', '-'], text);
  for (let attempt = 0; attempt < READY_ATTEMPTS; attempt += 1) {
    // Only the final server listens on TCP: the temporary one of the image's initialisation is socket-only.
    const ready = spawnSync('docker', ['exec', container, 'psql', '-h', '127.0.0.1', '-U', DATABASE_USER, '-d', 'postgres', '-c', 'select 1']);
    if (ready.status === 0) {
      break;
    }
    Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, READY_DELAY_MS);
  }
  sql('postgres', 'CREATE DATABASE ledger_template; CREATE DATABASE orchestrator_template;');
  sql('ledger_template', migrations('ledger-accounts-service').join('\n'));
  sql('orchestrator_template', migrations('transfer-orchestrator').join('\n'));

  return {
    ledger: (text) => sql('ledger_svc', text),
    orchestrator: (text) => sql('orchestrator_svc', text),
    // Stands for the running stack: the service is ignored, the command runs in the one container.
    compose: { exec: (_service, command) => docker(['exec', container, ...command]) },
    recreate: () => {
      for (const [database, template] of [['ledger_svc', 'ledger_template'], ['orchestrator_svc', 'orchestrator_template']]) {
        sql('postgres', `DROP DATABASE IF EXISTS ${database} WITH (FORCE); CREATE DATABASE ${database} TEMPLATE ${template};`);
      }
    },
    stop: () => {
      spawnSync('docker', ['stop', '-t', '0', container]);
    },
  };
};
