import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, it } from 'node:test';
import { checkRun, createRunningProject, runCli } from './check-run.mjs';

const scripted = (answers) => {
  const calls = [];
  const run = (command, args) => {
    calls.push([command, ...args]);
    return answers.shift();
  };
  return { run, calls };
};

describe('createRunningProject', () => {
  it('runs the command in the one container of the service in the project', () => {
    const { run, calls } = scripted([
      { status: 0, stdout: 'abc123\n' },
      { status: 0, stdout: 'output' },
    ]);

    const output = createRunningProject({ project: 'sagapay-load-x', run }).exec('postgres-ledger', ['psql', '-c', 'select 1']);

    assert.equal(output, 'output');
    assert.deepEqual(calls, [
      ['docker', 'ps', '--quiet', '--filter', 'label=com.docker.compose.project=sagapay-load-x', '--filter', 'label=com.docker.compose.service=postgres-ledger'],
      ['docker', 'exec', 'abc123', 'psql', '-c', 'select 1'],
    ]);
  });

  it('refuses a service with no running container, naming the project', () => {
    const { run } = scripted([{ status: 0, stdout: '' }]);

    assert.throws(
      () => createRunningProject({ project: 'sagapay-load-x', run }).exec('postgres-ledger', ['true']),
      new Error('expected one running container of postgres-ledger in project sagapay-load-x, found 0'),
    );
  });

  it('refuses a service with several running containers', () => {
    const { run } = scripted([{ status: 0, stdout: 'a\nb\n' }]);

    assert.throws(
      () => createRunningProject({ project: 'p', run }).exec('postgres-ledger', ['true']),
      new Error('expected one running container of postgres-ledger in project p, found 2'),
    );
  });

  it('fails when the command fails, with its status and its error', () => {
    const { run } = scripted([
      { status: 0, stdout: 'abc\n' },
      { status: 2, stdout: '', stderr: 'boom' },
    ]);

    assert.throws(
      () => createRunningProject({ project: 'p', run }).exec('postgres-ledger', ['psql']),
      new Error('docker exec in postgres-ledger failed with status 2: boom'),
    );
  });
});

describe('createRunningProject when docker cannot list the containers', () => {
  it('fails with the status and the error of the listing, not with a missing container', () => {
    const { run } = scripted([{ status: 125, stdout: '', stderr: 'Cannot connect to the Docker daemon' }]);

    assert.throws(
      () => createRunningProject({ project: 'p', run }).exec('postgres-ledger', ['true']),
      new Error('docker ps failed with status 125: Cannot connect to the Docker daemon'),
    );
  });
});

describe('checkRun', () => {
  const runDirectory = mkdtempSync(join(tmpdir(), 'check-run-'));
  writeFileSync(
    join(runDirectory, 'snapshot.json'),
    JSON.stringify({ takenAt: '2026-12-18T10:00:00.000Z', balances: {}, balanceTotals: {}, postingTotals: {} }),
  );
  const ledgerFacts = { balances: {}, runPostings: {}, runEffects: {}, activeReservations: [] };
  const orchestratorFacts = { duplicates: [], completedTransferIds: [], completedByRecipient: {}, intermediate: [], releasesDue: [] };
  const compose = (ledger) => ({ exec: (service) => JSON.stringify(service === 'postgres-ledger' ? ledger : orchestratorFacts) });

  it('prints each check and exits 0 when all pass', () => {
    const lines = [];

    const status = checkRun({ runDirectory, compose: compose(ledgerFacts), write: (text) => lines.push(text) });

    assert.equal(status, 0);
    assert.deepEqual(lines.join('').split('\n').filter(Boolean), [
      'PASS balance-totals',
      'PASS posting-totals',
      'PASS account-reconciliation',
      'PASS half-done-transfers',
      'PASS repeated-keys',
      'PASS negative-balances',
      'PASS recipient-credits',
    ]);
  });

  it('exits 1 and names the culprits when a check fails', () => {
    const lines = [];
    const ledger = { ...ledgerFacts, balances: { a: { currency: 'EUR', balance: '-1.0000' } } };

    const status = checkRun({ runDirectory, compose: compose(ledger), write: (text) => lines.push(text) });

    assert.equal(status, 1);
    assert.deepEqual(lines.join('').split('\n').filter(Boolean), [
      'FAIL balance-totals: 1 violation(s)',
      '  {"currency":"EUR","opening":"0.0000","closing":"-1.0000"}',
      'PASS posting-totals',
      'FAIL account-reconciliation: 1 violation(s)',
      '  {"accountId":"a","opening":null,"credit":"0.0000","debit":"0.0000","expected":"0.0000","closing":"-1.0000"}',
      'PASS half-done-transfers',
      'PASS repeated-keys',
      'FAIL negative-balances: 1 violation(s)',
      '  {"accountId":"a","balance":"-1.0000"}',
      'PASS recipient-credits',
    ]);
  });
});

describe('runCli', () => {
  const USAGE = 'usage: node infra/scripts/accounting/check-run.mjs --run-dir <directory of the run> [--project <Compose project>]\n';
  const emptyLedger = { balances: {}, runPostings: {}, runEffects: {}, activeReservations: [] };
  const emptyOrchestrator = { duplicates: [], completedTransferIds: [], completedByRecipient: {}, intermediate: [], releasesDue: [] };

  const runDirectoryWith = (name, snapshot) => {
    const directory = join(mkdtempSync(join(tmpdir(), 'check-cli-')), name);
    mkdirSync(directory);
    if (snapshot !== undefined) {
      writeFileSync(join(directory, 'snapshot.json'), typeof snapshot === 'string' ? snapshot : JSON.stringify(snapshot));
    }
    return directory;
  };
  const validSnapshot = { takenAt: '2026-12-18T10:00:00.000Z', balances: {}, balanceTotals: {} };

  const cli = (argv, run) => {
    const out = [];
    const err = [];
    const status = runCli({ argv, run, stdout: (text) => out.push(text), stderr: (text) => err.push(text) });
    return { status, out: out.join(''), err: err.join('') };
  };

  const healthyDocker = () => {
    const calls = [];
    const run = (command, args) => {
      calls.push([command, ...args]);
      if (args[0] === 'ps') {
        return { status: 0, stdout: `${args[args.length - 1].split('=')[2]}-container\n` };
      }
      return { status: 0, stdout: JSON.stringify(args[1] === 'postgres-ledger-container' ? emptyLedger : emptyOrchestrator) };
    };
    return { run, calls };
  };

  const listedProjects = (calls) => calls.filter(([, subcommand]) => subcommand === 'ps').map((call) => call[4]);

  it('prints the usage on the error output and exits 1 without a run directory', () => {
    const { run, calls } = healthyDocker();

    assert.deepEqual(cli([], run), { status: 1, out: '', err: USAGE });
    assert.deepEqual(calls, []);
  });

  it('exits 1 and names the snapshot when the run directory has none', () => {
    const directory = runDirectoryWith('empty');

    assert.deepEqual(cli(['--run-dir', directory], healthyDocker().run), {
      status: 1,
      out: '',
      err: `cannot read ${join(directory, 'snapshot.json')}: ENOENT\n`,
    });
  });

  it('exits 1 and names the snapshot when it is not JSON', () => {
    const directory = runDirectoryWith('garbled', '{"takenAt":');

    assert.deepEqual(cli(['--run-dir', directory], healthyDocker().run), {
      status: 1,
      out: '',
      err: `${join(directory, 'snapshot.json')} is not valid JSON\n`,
    });
  });

  for (const field of ['takenAt', 'balances', 'balanceTotals']) {
    it(`exits 1 and names the missing ${field} of the snapshot`, () => {
      const { [field]: _missing, ...partial } = validSnapshot;
      const directory = runDirectoryWith('partial', partial);

      assert.deepEqual(cli(['--run-dir', directory], healthyDocker().run), {
        status: 1,
        out: '',
        err: `${join(directory, 'snapshot.json')} lacks ${field}\n`,
      });
    });
  }

  it('finds the Compose project from the name of the run directory', () => {
    const directory = runDirectoryWith('Run 7', validSnapshot);
    const { run, calls } = healthyDocker();

    const result = cli(['--run-dir', directory], run);

    assert.equal(result.status, 0);
    assert.deepEqual(listedProjects(calls), ['label=com.docker.compose.project=sagapay-load-run-7', 'label=com.docker.compose.project=sagapay-load-run-7']);
  });

  it('takes the Compose project of --project over the one of the directory', () => {
    const directory = runDirectoryWith('run-7', validSnapshot);
    const { run, calls } = healthyDocker();

    cli(['--run-dir', directory, '--project', 'chosen'], run);

    assert.deepEqual(listedProjects(calls), ['label=com.docker.compose.project=chosen', 'label=com.docker.compose.project=chosen']);
  });

  it('prints the report on the output and exits 0 when every check passes', () => {
    const directory = runDirectoryWith('run-8', validSnapshot);

    assert.deepEqual(cli(['--run-dir', directory], healthyDocker().run), {
      status: 0,
      out: [
        'PASS balance-totals',
        'PASS posting-totals',
        'PASS account-reconciliation',
        'PASS half-done-transfers',
        'PASS repeated-keys',
        'PASS negative-balances',
        'PASS recipient-credits',
        '',
      ].join('\n'),
      err: '',
    });
  });

  it('turns a docker failure into the error output and exit status 1', () => {
    const directory = runDirectoryWith('run-9', validSnapshot);
    const run = () => ({ status: 1, stdout: '', stderr: 'daemon down' });

    assert.deepEqual(cli(['--run-dir', directory], run), {
      status: 1,
      out: '',
      err: 'docker ps failed with status 1: daemon down\n',
    });
  });
});
