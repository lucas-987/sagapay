import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { parseChaosSettings } from './chaos-settings.mjs';

const DEFAULTS = {
  profile: 'functional',
  seed: 1,
  runDirectory: undefined,
  keep: false,
  startupTimeoutSeconds: 600,
  recoveryTimeoutSeconds: 300,
  observeTimeoutSeconds: 120,
  outageAfterCompleted: 10,
  outageSeconds: 40,
  workloadTimeoutSeconds: 900,
};

describe('parseChaosSettings', () => {
  it('takes the defaults when no option is given', () => {
    assert.deepEqual(parseChaosSettings([]), DEFAULTS);
  });

  it('takes every option given', () => {
    const argv = [
      '--profile', 'reference', '--seed', '7', '--run-dir', '/tmp/run', '--keep',
      '--startup-timeout-seconds', '30', '--recovery-timeout-seconds', '40', '--observe-timeout-seconds', '50',
      '--outage-after-completed', '60', '--outage-seconds', '45', '--workload-timeout-seconds', '70',
    ];

    assert.deepEqual(parseChaosSettings(argv), {
      profile: 'reference',
      seed: 7,
      runDirectory: '/tmp/run',
      keep: true,
      startupTimeoutSeconds: 30,
      recoveryTimeoutSeconds: 40,
      observeTimeoutSeconds: 50,
      outageAfterCompleted: 60,
      outageSeconds: 45,
      workloadTimeoutSeconds: 70,
    });
  });

  for (const [option, value] of [
    ['--startup-timeout-seconds', '0'],
    ['--recovery-timeout-seconds', '-3'],
    ['--observe-timeout-seconds', '1.5'],
    ['--outage-after-completed', 'many'],
    ['--workload-timeout-seconds', '0'],
  ]) {
    it(`refuses ${option} ${JSON.stringify(value)}, naming the option`, () => {
      assert.throws(() => parseChaosSettings([`${option}=${value}`]), {
        message: `${option} must be a positive whole number, got ${JSON.stringify(value)}`,
      });
    });
  }

  it('refuses an outage seconds that is not a positive whole number', () => {
    assert.throws(() => parseChaosSettings(['--outage-seconds=']), {
      message: '--outage-seconds must be a positive whole number, got ""',
    });
  });

  it('refuses an outage shorter than 40 seconds, saying why', () => {
    assert.throws(() => parseChaosSettings(['--outage-seconds', '39']), {
      message:
        '--outage-seconds must be at least 40, got 39: Prometheus scrapes every 15 seconds, and a shorter outage may leave the ledger no failed scrape, so no gap in its up series',
    });
  });

  it('accepts an outage of exactly 40 seconds', () => {
    assert.equal(parseChaosSettings(['--outage-seconds', '40']).outageSeconds, 40);
  });

  it('refuses a seed that is not a whole number', () => {
    assert.throws(() => parseChaosSettings(['--seed', 'x']), { message: '--seed must be a whole number, got "x"' });
  });

  it('accepts the seed 0', () => {
    assert.equal(parseChaosSettings(['--seed', '0']).seed, 0);
  });

  it('refuses an option it does not know', () => {
    assert.throws(() => parseChaosSettings(['--outage-after', '3']), { code: 'ERR_PARSE_ARGS_UNKNOWN_OPTION' });
  });
});
