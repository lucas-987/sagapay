import { parseArgs } from 'node:util';

const PROMETHEUS_SCRAPE_INTERVAL_SECONDS = 15;
// The `up` series of the ledger shows 0 only if a scrape falls inside the outage: two intervals of
// Prometheus's scraping, with a margin for a scrape that is late.
const MINIMUM_OUTAGE_SECONDS = 40;

const DEFAULTS = {
  startupTimeoutSeconds: 600,
  recoveryTimeoutSeconds: 300,
  observeTimeoutSeconds: 120,
  outageAfterCompleted: 10,
  outageSeconds: MINIMUM_OUTAGE_SECONDS,
  workloadTimeoutSeconds: 900,
};

const WHOLE_NUMBER = /^\d+$/;

const parseWholeNumber = (option, text, minimum) => {
  if (!WHOLE_NUMBER.test(text) || Number.parseInt(text, 10) < minimum) {
    throw new RangeError(
      `--${option} must be a ${minimum === 0 ? 'whole number' : 'positive whole number'}, got ${JSON.stringify(text)}`,
    );
  }
  return Number.parseInt(text, 10);
};

const parseOutageSeconds = (text) => {
  const seconds = parseWholeNumber('outage-seconds', text, 1);
  if (seconds < MINIMUM_OUTAGE_SECONDS) {
    throw new RangeError(
      `--outage-seconds must be at least ${MINIMUM_OUTAGE_SECONDS}, got ${seconds}: Prometheus scrapes every ${PROMETHEUS_SCRAPE_INTERVAL_SECONDS} seconds, and a shorter outage may leave the ledger no failed scrape, so no gap in its up series`,
    );
  }
  return seconds;
};

export const parseChaosSettings = (argv) => {
  const { values } = parseArgs({
    args: argv,
    options: {
      profile: { type: 'string', default: 'functional' },
      seed: { type: 'string', default: '1' },
      'run-dir': { type: 'string' },
      keep: { type: 'boolean', default: false },
      'startup-timeout-seconds': { type: 'string', default: String(DEFAULTS.startupTimeoutSeconds) },
      'recovery-timeout-seconds': { type: 'string', default: String(DEFAULTS.recoveryTimeoutSeconds) },
      'observe-timeout-seconds': { type: 'string', default: String(DEFAULTS.observeTimeoutSeconds) },
      'outage-after-completed': { type: 'string', default: String(DEFAULTS.outageAfterCompleted) },
      'outage-seconds': { type: 'string', default: String(DEFAULTS.outageSeconds) },
      'workload-timeout-seconds': { type: 'string', default: String(DEFAULTS.workloadTimeoutSeconds) },
    },
  });
  return {
    profile: values.profile,
    seed: parseWholeNumber('seed', values.seed, 0),
    runDirectory: values['run-dir'],
    keep: values.keep,
    startupTimeoutSeconds: parseWholeNumber('startup-timeout-seconds', values['startup-timeout-seconds'], 1),
    recoveryTimeoutSeconds: parseWholeNumber('recovery-timeout-seconds', values['recovery-timeout-seconds'], 1),
    observeTimeoutSeconds: parseWholeNumber('observe-timeout-seconds', values['observe-timeout-seconds'], 1),
    outageAfterCompleted: parseWholeNumber('outage-after-completed', values['outage-after-completed'], 1),
    outageSeconds: parseOutageSeconds(values['outage-seconds']),
    workloadTimeoutSeconds: parseWholeNumber('workload-timeout-seconds', values['workload-timeout-seconds'], 1),
  };
};
