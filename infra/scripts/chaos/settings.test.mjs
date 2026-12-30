import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { computeMinimumOutageSeconds, parseChaosSettings, readLedgerScrapeIntervalSeconds } from './settings.mjs';

const SCRAPE_INTERVAL_SECONDS = 15;

const DEFAULTS = {
  profile: 'functional',
  seed: 1,
  runDirectory: undefined,
  keep: false,
  outage: 'ledger',
  startupTimeoutSeconds: 600,
  recoveryTimeoutSeconds: 300,
  observeTimeoutSeconds: 120,
  outageAfterCompleted: 10,
  outageSeconds: 40,
  workloadTimeoutSeconds: 900,
};

describe('parseChaosSettings', () => {
  it('takes the defaults when no option is given', () => {
    assert.deepEqual(parseChaosSettings([], SCRAPE_INTERVAL_SECONDS), DEFAULTS);
  });

  it('takes every option given', () => {
    const argv = [
      '--profile', 'reference', '--seed', '7', '--run-dir', '/tmp/run', '--keep',
      '--startup-timeout-seconds', '30', '--recovery-timeout-seconds', '40', '--observe-timeout-seconds', '50',
      '--outage-after-completed', '60', '--outage-seconds', '45', '--workload-timeout-seconds', '70', '--outage', 'kafka',
    ];

    assert.deepEqual(parseChaosSettings(argv, SCRAPE_INTERVAL_SECONDS), {
      profile: 'reference',
      seed: 7,
      runDirectory: '/tmp/run',
      keep: true,
      outage: 'kafka',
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
      assert.throws(() => parseChaosSettings([`${option}=${value}`], SCRAPE_INTERVAL_SECONDS), {
        message: `${option} must be a positive whole number, got ${JSON.stringify(value)}`,
      });
    });
  }

  it('refuses an outage seconds that is not a positive whole number', () => {
    assert.throws(() => parseChaosSettings(['--outage-seconds='], SCRAPE_INTERVAL_SECONDS), {
      message: '--outage-seconds must be a positive whole number, got ""',
    });
  });

  it('refuses an outage shorter than 40 seconds, saying why', () => {
    assert.throws(() => parseChaosSettings(['--outage-seconds', '39'], SCRAPE_INTERVAL_SECONDS), {
      message:
        '--outage-seconds must be at least 40, got 39: Prometheus scrapes the ledger every 15 seconds, and a shorter outage may leave the ledger no failed scrape, so no gap in its up series',
    });
  });

  it('accepts an outage of exactly 40 seconds', () => {
    assert.equal(parseChaosSettings(['--outage-seconds', '40'], SCRAPE_INTERVAL_SECONDS).outageSeconds, 40);
  });

  it('refuses a seed that is not a whole number', () => {
    assert.throws(() => parseChaosSettings(['--seed', 'x'], SCRAPE_INTERVAL_SECONDS), { message: '--seed must be a whole number, got "x"' });
  });

  it('accepts the seed 0', () => {
    assert.equal(parseChaosSettings(['--seed', '0'], SCRAPE_INTERVAL_SECONDS).seed, 0);
  });

  it('refuses an option it does not know', () => {
    assert.throws(() => parseChaosSettings(['--outage-after', '3'], SCRAPE_INTERVAL_SECONDS), { code: 'ERR_PARSE_ARGS_UNKNOWN_OPTION' });
  });
});

describe('parseChaosSettings, what the outage stops', () => {
  it('refuses another service than the ledger or Kafka', () => {
    assert.throws(() => parseChaosSettings(['--outage', 'redis'], SCRAPE_INTERVAL_SECONDS), {
      message: '--outage must be ledger or kafka, got "redis"',
    });
  });

  it('accepts an outage of Kafka shorter than the minimum of the ledger, whose scrapes do not show it', () => {
    assert.equal(parseChaosSettings(['--outage', 'kafka', '--outage-seconds', '1'], SCRAPE_INTERVAL_SECONDS).outageSeconds, 1);
  });

  it('gives an outage of Kafka the same default length as one of the ledger', () => {
    assert.equal(parseChaosSettings(['--outage', 'kafka'], SCRAPE_INTERVAL_SECONDS).outageSeconds, 40);
  });

  it('refuses an outage of Kafka that lasts no time', () => {
    assert.throws(() => parseChaosSettings(['--outage', 'kafka', '--outage-seconds', '0'], SCRAPE_INTERVAL_SECONDS), {
      message: '--outage-seconds must be a positive whole number, got "0"',
    });
  });
});

describe('computeMinimumOutageSeconds', () => {
  it('leaves room for two scrapes and a late one', () => {
    assert.equal(computeMinimumOutageSeconds(15), 40);
    assert.equal(computeMinimumOutageSeconds(30), 70);
  });

  it('rounds a fraction of a second up', () => {
    assert.equal(computeMinimumOutageSeconds(0.5), 11);
  });
});

describe('parseChaosSettings at another scrape interval', () => {
  it('defaults to the minimum the interval needs', () => {
    assert.equal(parseChaosSettings([], 30).outageSeconds, 70);
  });

  it('refuses an outage the interval cannot see, naming the interval', () => {
    assert.throws(() => parseChaosSettings(['--outage-seconds', '69'], 30), {
      message:
        '--outage-seconds must be at least 70, got 69: Prometheus scrapes the ledger every 30 seconds, and a shorter outage may leave the ledger no failed scrape, so no gap in its up series',
    });
  });
});

describe('readLedgerScrapeIntervalSeconds', () => {
  it('reads the global interval of the stack configuration', () => {
    const configuration = readFileSync(new URL('../../observability/prometheus/prometheus.yml', import.meta.url), 'utf8');
    assert.equal(readLedgerScrapeIntervalSeconds(configuration), 15);
  });

  it("prefers the ledger job's own interval", () => {
    const configuration = [
      'global:',
      '  scrape_interval: 15s',
      'scrape_configs:',
      '  - job_name: api-gateway',
      '    scrape_interval: 5s',
      '  - job_name: ledger-accounts-service',
      '    scrape_interval: 1m30s',
    ].join('\n');
    assert.equal(readLedgerScrapeIntervalSeconds(configuration), 90);
  });

  it("ignores another job's interval", () => {
    const configuration = ['global:', '  scrape_interval: 20s', 'scrape_configs:', '  - job_name: api-gateway', '    scrape_interval: 5s'].join('\n');
    assert.equal(readLedgerScrapeIntervalSeconds(configuration), 20);
  });

  it('reads milliseconds', () => {
    assert.equal(readLedgerScrapeIntervalSeconds('global:\n  scrape_interval: 500ms'), 0.5);
  });

  it('refuses a configuration with no interval', () => {
    assert.throws(() => readLedgerScrapeIntervalSeconds('global:\n  evaluation_interval: 15s'), {
      message: 'the Prometheus configuration sets no scrape_interval for the ledger',
    });
  });

  it('refuses a value that is not a duration', () => {
    assert.throws(() => readLedgerScrapeIntervalSeconds('global:\n  scrape_interval: fifteen'), {
      message: 'scrape_interval "fifteen" is not a Prometheus duration',
    });
  });

  it('refuses a duration with trailing text', () => {
    assert.throws(() => readLedgerScrapeIntervalSeconds('global:\n  scrape_interval: 15sx'), {
      message: 'scrape_interval "15sx" is not a Prometheus duration',
    });
  });
});
