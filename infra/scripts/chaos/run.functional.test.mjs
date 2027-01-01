import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { before, describe, it } from 'node:test';

// These tests run the command on a real stack: they build the five services, start the whole stack
// and take minutes. They run only when SAGAPAY_CHAOS_RUN_DIR names a directory the Docker daemon can
// see (the run directories are created under it, outside the repository).
const RUNS_DIRECTORY = process.env.SAGAPAY_CHAOS_RUN_DIR;
const COMMAND = new URL('./run.mjs', import.meta.url).pathname;
const SKIP = RUNS_DIRECTORY === undefined || RUNS_DIRECTORY === '' ? 'SAGAPAY_CHAOS_RUN_DIR is not set' : false;

const runCommand = (name, options) => {
  const runDirectory = join(RUNS_DIRECTORY, `${name}-${Date.now()}`);
  const result = spawnSync(process.execPath, [COMMAND, '--run-dir', runDirectory, ...options], { encoding: 'utf8' });
  return { runDirectory, result, readEvidence: (file) => JSON.parse(readFileSync(join(runDirectory, file), 'utf8')) };
};

const PASSED_ACCOUNTING_CHECKS = [
  'balance-totals',
  'posting-totals',
  'account-reconciliation',
  'half-done-transfers',
  'repeated-keys',
  'negative-balances',
  'recipient-credits',
].map((name) => ({ name, passed: true, violations: [] }));

describe('the chaos run on a real stack', { skip: SKIP }, () => {
  describe('a functional run', () => {
    let functional;

    before(() => {
      functional = runCommand('functional', []);
    });

    it('passes and leaves its evidence', () => {
      const { runDirectory, result, readEvidence } = functional;

      assert.equal(result.status, 0, result.stderr);
      assert.deepEqual(
        readdirSync(runDirectory).filter((file) => file.endsWith('.json')).sort(),
        [
          'chaos-settings.json', 'checks.json', 'diagnosis.json', 'machine.json', 'manifest.json', 'outage.json', 'performance.json',
          'result.json', 'settings.json', 'snapshot.json', 'summary.json',
        ],
      );
      assert.deepEqual(readEvidence('result.json'), { passed: true, reason: null });
      assert.deepEqual(readEvidence('checks.json'), PASSED_ACCOUNTING_CHECKS);
      assert.equal(readEvidence('outage.json').affected.count > 0, true);
    });

    it('shows in Grafana the outage, the trace of an affected transfer, its logs and the recovery of the run', () => {
      const { checks, transfer } = functional.readEvidence('diagnosis.json');

      assert.deepEqual(
        checks.map(({ name, passed, violations }) => ({ name, passed, violations })),
        [
          'the ledger outage is signalled with its start and its end',
          "the trace of an affected transfer's submission shows the ledger call that failed",
          'the logs of an affected transfer are found from its trace and by its transfer id',
          'the recovery of the run is visible after the outage',
        ].map((name) => ({ name, passed: true, violations: [] })),
      );
      assert.match(transfer.transferId, /^[0-9a-f-]{36}$/);
      assert.match(transfer.submissionTraceId, /^[0-9a-f]{32}$/);
      assert.match(transfer.recoveryTraceId, /^[0-9a-f]{32}$/);
      assert.match(transfer.stage, /^(reservation|posting)$/);
    });
  });

  describe('a run with an outage of Kafka', () => {
    let kafka;

    before(() => {
      kafka = runCommand('kafka-outage', ['--outage', 'kafka']);
    });

    it('passes, every transfer settled and the accounting checks holding', () => {
      const { result, readEvidence } = kafka;

      assert.equal(result.status, 0, result.stderr);
      assert.deepEqual(readEvidence('result.json'), { passed: true, reason: null });
      assert.deepEqual(readEvidence('checks.json'), PASSED_ACCOUNTING_CHECKS);
    });

    it('finds in Kafka every event of both outboxes, some of them stored while Kafka was down', () => {
      const { readEvidence } = kafka;

      assert.deepEqual(
        readEvidence('events.json').map(({ outbox, missing }) => ({ outbox, missing })),
        [
          { outbox: 'orchestrator outbox', missing: [] },
          { outbox: 'fraud outbox', missing: [] },
        ],
      );
      assert.equal(readEvidence('outage.json').affected.count > 0, true);
    });
  });

  it('fails a run whose startup bound is too short, naming the reason and keeping the evidence', () => {
    const { runDirectory, result, readEvidence } = runCommand('short-startup', ['--startup-timeout-seconds', '1']);

    assert.equal(result.status, 1);
    // Compose writes its progress on the same stream, before the two lines of the failure. The startup bound
    // counts the build: a build that outlasts it (the process is stopped half a minute after the bound) is
    // reported as a start that did not end, one that does not leaves the services still starting.
    const [reason, evidence] = result.stderr.trimEnd().split('\n').slice(-2);
    const services = '[a-z0-9-]+(?:, [a-z0-9-]+)*';
    assert.match(
      reason,
      new RegExp(
        `^the run failed: (?:the stack did not become ready within 1s: ${services} not ready|the stack did not start: docker compose up did not finish within 31s)$`,
      ),
    );
    assert.equal(evidence, `its evidence is in ${runDirectory}`);
    assert.deepEqual(readdirSync(runDirectory).filter((file) => file.endsWith('.json')).sort(), [
      'chaos-settings.json', 'machine.json', 'manifest.json', 'result.json', 'settings.json',
    ]);
    assert.equal(readEvidence('result.json').passed, false);
  });
});
