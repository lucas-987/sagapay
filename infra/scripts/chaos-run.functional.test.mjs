import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, it } from 'node:test';

// These tests run the command on a real stack: they build the five services, start the whole stack
// and take minutes. They run only when SAGAPAY_CHAOS_RUN_DIR names a directory the Docker daemon can
// see (the run directories are created under it, outside the repository).
const RUNS_DIRECTORY = process.env.SAGAPAY_CHAOS_RUN_DIR;
const COMMAND = new URL('./chaos-run.mjs', import.meta.url).pathname;
const SKIP = RUNS_DIRECTORY === undefined || RUNS_DIRECTORY === '' ? 'SAGAPAY_CHAOS_RUN_DIR is not set' : false;

const runCommand = (name, options) => {
  const runDirectory = join(RUNS_DIRECTORY, `${name}-${Date.now()}`);
  const result = spawnSync(process.execPath, [COMMAND, '--run-dir', runDirectory, ...options], { encoding: 'utf8' });
  return { runDirectory, result, readEvidence: (file) => JSON.parse(readFileSync(join(runDirectory, file), 'utf8')) };
};

describe('the chaos run on a real stack', { skip: SKIP }, () => {
  it('passes a functional run and leaves its evidence', () => {
    const { runDirectory, result, readEvidence } = runCommand('functional', []);

    assert.equal(result.status, 0, result.stderr);
    assert.deepEqual(
      readdirSync(runDirectory).filter((file) => file.endsWith('.json')).sort(),
      [
        'chaos-settings.json', 'checks.json', 'machine.json', 'manifest.json', 'outage.json', 'performance.json',
        'result.json', 'settings.json', 'snapshot.json', 'summary.json',
      ],
    );
    assert.deepEqual(readEvidence('result.json'), { passed: true, reason: null });
    assert.equal(readEvidence('checks.json').every(({ passed }) => passed), true);
    assert.equal(readEvidence('outage.json').affected.count > 0, true);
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
